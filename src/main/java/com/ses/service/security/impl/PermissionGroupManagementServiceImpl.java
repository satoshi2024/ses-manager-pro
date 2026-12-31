package com.ses.service.security.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.MessageUtils;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.user.PermissionAssignmentDto;
import com.ses.dto.user.PrivacyAdministratorCountDto;
import com.ses.entity.AuditLog;
import com.ses.entity.PermissionGroup;
import com.ses.entity.PermissionGroupAction;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.PermissionGroupActionMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.service.NotificationService;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.PrivacyAdministratorCounter;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.PermissionGroupManagementService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.epoch.ActorEpochAnchors;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 権限変更・監査・session失効を同一transactionで確定する。
 *
 * <p>NF01 F1（計画 §4.1）: 割当の置換は対象利用者行（actor epochのanchor、lock rank 3）をX lockしてから旧割当を読み、
 * 割当group集合が変わった時だけactor epochを同じtransactionで1進める。tenantはlockした行の値を使う。
 * {@code SysUserServiceImpl} の作成・role変更から入れ子で呼ばれても、同じ利用者の増分は1回になる（E-4）。</p>
 */
@Service
@RequiredArgsConstructor
public class PermissionGroupManagementServiceImpl implements PermissionGroupManagementService {

    private static final String ADMIN_ROLE = "管理者";
    /** NF07 W-5 の管理者専用 group（V191）。privacy.* の唯一の許可根拠。 */
    static final String PRIVACY_ADMIN_GROUP_KEY = "privacy-admin";
    private static final String PRIVACY_WILDCARD = "privacy.*";
    static final String PRIVACY_ADMIN_AUDIT_CODE = "PRIVACY_ADMIN_GROUP_CHANGED";
    static final String PRIVACY_ADMIN_NOTIFICATION_TYPE = "PRIVACY_ADMIN_CHANGED";
    /** 健康管理の指名group（#1260）。標準groupに足して割り当てる。 */
    static final Set<String> HEALTH_GROUP_KEYS = Set.of("health-officer", "stress-check-operator");
    static final String STRESS_OPERATOR_GROUP_KEY = "stress-check-operator";
    /** 会計帳簿の閲覧専用group（V283、#1566）。メニューは管理者・マネージャーだけに付く（GL-06）。 */
    static final String GL_VIEWER_GROUP_KEY = "gl-viewer";
    private static final String MANAGER_ROLE = "マネージャー";
    /** t_audit_log.before_state / after_state の列長（V136）。 */
    private static final int AUDIT_STATE_MAX_LENGTH = 255;
    /** 割当の一覧の1頁の上限。 */
    private static final long MAX_PAGE_SIZE = 100L;

    private final PermissionGroupMapper permissionGroupMapper;
    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final SysUserMapper sysUserMapper;
    private final AuditLogMapper auditLogMapper;
    private final PersistentSessionService persistentSessionService;
    private final OidcSecurityProperties oidcProperties;
    private final PermissionGroupActionMapper permissionGroupActionMapper;
    private final NotificationService notificationService;
    private final AuthorizationEpochFence authorizationEpochFence;

    @Override
    public List<PermissionGroup> listGroups() {
        return permissionGroupMapper.selectList(new LambdaQueryWrapper<PermissionGroup>()
                .eq(PermissionGroup::getTenantId, tenantId())
                .eq(PermissionGroup::getEnabled, 1)
                .orderByAsc(PermissionGroup::getId));
    }

    @Override
    public Set<Long> assignedGroupIds(Long userId) {
        Set<Long> result = new LinkedHashSet<>();
        userPermissionGroupMapper.selectList(new LambdaQueryWrapper<UserPermissionGroup>()
                        .eq(UserPermissionGroup::getTenantId, tenantId())
                        .eq(UserPermissionGroup::getUserId, userId)
                        .orderByAsc(UserPermissionGroup::getId))
                .stream().map(UserPermissionGroup::getGroupId).forEach(result::add);
        return result;
    }

    /**
     * 管理者の継続性guard（RB-ADMIN-GUARD。本番だけ判定する）。手動構築のテストでは未配線で、判定しない。
     * privacy-admin の解除で本番の起動時検査（privacy-admin 1名以上。最後の1名の解除）を満たさなくなる割当替えを拒否する。
     */
    private AdministratorContinuityGuard administratorContinuityGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdministratorContinuityGuard(AdministratorContinuityGuard administratorContinuityGuard) {
        this.administratorContinuityGuard = administratorContinuityGuard;
    }

    /**
     * 割当の置換。管理者の継続性guardのlock（全管理者と対象の行の昇順）を最初に取るため、lock待ちの間にcommitされた変更を
     * lock後の判定で見るよう READ_COMMITTED にする（E-3。利用者の作成・role変更から入れ子で呼ばれた場合は外側に参加し、
     * guardの判定も外側に任せる）。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void replaceAssignments(Long userId, Set<Long> groupIds, Set<Long> expectedGroupIds,
                                   Authentication authentication) {
        replaceAssignments(userId, groupIds, expectedGroupIds, authentication, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void replaceAssignments(Long userId, Set<Long> groupIds, Set<Long> expectedGroupIds,
                                   Authentication authentication,
                                   HealthAssignmentConfirmation confirmation) {
        Long actorId = SecurityUtils.currentUserId();
        if (actorId == null || authentication == null || !authentication.isAuthenticated()) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        if (containsNull(groupIds) || containsNull(expectedGroupIds)) {
            throw BusinessException.of(400, "error.permission.invalidGroup");
        }

        // RB-ADMIN-GUARD: 本番では全管理者と対象利用者の行を（tenant, id）昇順でX lockしてから変更前の起動時条件を取る。
        AdministratorContinuityGuard.Snapshot continuity = administratorContinuityGuard == null
                ? AdministratorContinuityGuard.Snapshot.inactive()
                : administratorContinuityGuard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(userId));
        // target user行をmutexにし（guardのlockを兼ねる）、並行するrole/group/session変更を直列化する。
        SysUser target = sysUserMapper.selectByIdForUpdate(userId);
        if (target == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Set<Long> requested = groupIds == null ? new LinkedHashSet<>() : new LinkedHashSet<>(groupIds);
        if (requested.isEmpty()) {
            requested.add(defaultGroupId(target.getRole()));
        }
        List<PermissionGroup> groups = permissionGroupMapper.selectList(new LambdaQueryWrapper<PermissionGroup>()
                .eq(PermissionGroup::getTenantId, tenantId())
                .eq(PermissionGroup::getEnabled, 1)
                .in(PermissionGroup::getId, requested));
        if (groups.size() != requested.size()) {
            throw BusinessException.of(400, "error.permission.invalidGroup");
        }
        Set<String> requestedKeys = groupKeys(groups);
        if (requestedKeys.contains(PRIVACY_ADMIN_GROUP_KEY)) {
            guardPrivacyAdminAssignment(target, groups);
        }
        // privacy-admin の割当・解除（role変更による既定groupへの再割当を含む）は、変更前の所属と
        // 既存の privacy-admin を書込み前に確定してから、同一transactionで監査・通知する（G-ID 署名までの暫定規則）。
        // 旧割当は対象利用者行のX lock保持下で読む（actor epochの増分判定にも使う）。
        Set<Long> beforeGroupIds = currentGroupIds(userId);
        if (expectedGroupIds != null && !new TreeSet<>(expectedGroupIds).equals(new TreeSet<>(beforeGroupIds))) {
            throw BusinessException.of(409, "error.permission.stale");
        }
        guardAdministratorGrants(target, requested, beforeGroupIds);
        Set<String> beforeKeys = groupKeysOf(beforeGroupIds);
        guardHealthAssignment(target, actorId, userId, beforeKeys, requestedKeys, confirmation);
        guardGlViewerAssignment(target, beforeKeys, requestedKeys);
        boolean privacyAdminChanged = beforeKeys.contains(PRIVACY_ADMIN_GROUP_KEY)
                != requestedKeys.contains(PRIVACY_ADMIN_GROUP_KEY);
        List<Long> existingPrivacyAdmins = privacyAdminChanged
                ? userPermissionGroupMapper.selectActiveUserIdsByGroupKey(tenantId(), PRIVACY_ADMIN_GROUP_KEY)
                : List.of();

        userPermissionGroupMapper.deleteAllForUser(tenantId(), userId);
        LocalDateTime now = LocalDateTime.now();
        for (Long groupId : requested) {
            UserPermissionGroup assignment = new UserPermissionGroup();
            assignment.setTenantId(tenantId());
            assignment.setUserId(userId);
            assignment.setGroupId(groupId);
            assignment.setAssignedBy(actorId);
            assignment.setAssignedAt(now);
            if (userPermissionGroupMapper.insert(assignment) != 1) {
                throw BusinessException.of("error.permission.saveFailed");
            }
        }
        // 割当group集合が変わった時だけactor epochを1進める（同じ集合の再保存では進めない。E-4）。
        authorizationEpochFence.advanceIfChanged(ActorEpochAnchors.of(target),
                new TreeSet<>(beforeGroupIds), new TreeSet<>(requested));
        // privacy-admin の解除で起動時条件を割るなら、session失効・監査・通知の前に拒否する（transactionごとrollback）。
        if (administratorContinuityGuard != null) {
            administratorContinuityGuard.verify(continuity);
        }
        persistentSessionService.revokeAllForUser(userId, "PERMISSION_CHANGED");
        insertAudit(authentication.getName(), userId, beforeKeys, requestedKeys, now);
        if (privacyAdminChanged) {
            boolean granted = requestedKeys.contains(PRIVACY_ADMIN_GROUP_KEY);
            insertPrivacyAdminAudit(authentication.getName(), userId, beforeKeys, requestedKeys, now);
            notifyPrivacyAdmins(existingPrivacyAdmins, userId, granted, now);
        }
        boolean healthChanged = HEALTH_GROUP_KEYS.stream()
                .anyMatch(key -> beforeKeys.contains(key) != requestedKeys.contains(key));
        if (healthChanged) {
            insertHealthAssignmentAudit(authentication.getName(), userId, beforeKeys, requestedKeys,
                    confirmation, now);
            notifyHealthAssignmentChanged(actorId, userId, now);
        }
    }

    /**
     * 健康管理の指名（#1260）の guard。
     * <ul>
     *   <li>標準groupを外して健康groupだけにしない（ほかの操作が全部403になる）。</li>
     *   <li>stress-check-operator の新規割当は、人事権限が無いことの確認と理由が必須。</li>
     *   <li>管理者が自分を割り当てることはできるが、健康groupの増減だけに限る（監査と通知に残す）。</li>
     *   <li>緊急の口座には割り当てない。</li>
     * </ul>
     */
    private void guardHealthAssignment(SysUser target, Long actorId, Long userId,
                                       Set<String> beforeKeys, Set<String> requestedKeys,
                                       HealthAssignmentConfirmation confirmation) {
        boolean healthRequested = requestedKeys.stream().anyMatch(HEALTH_GROUP_KEYS::contains);
        if (actorId.equals(userId)) {
            Set<String> beforeNonHealth = new LinkedHashSet<>(beforeKeys);
            beforeNonHealth.removeAll(HEALTH_GROUP_KEYS);
            Set<String> requestedNonHealth = new LinkedHashSet<>(requestedKeys);
            requestedNonHealth.removeAll(HEALTH_GROUP_KEYS);
            if (!beforeNonHealth.equals(requestedNonHealth)) {
                throw BusinessException.of(403, "error.permission.selfChange");
            }
        }
        if (!healthRequested) {
            return;
        }
        // 要員（本人）は健康情報の担当にしない。担当は社内の指名者だけ（#1260）。
        if ("要員".equals(target.getRole())) {
            throw BusinessException.of(400, "error.permission.healthStandardGroupRequired");
        }
        if (isBreakGlassUsername(target.getUsername())) {
            throw BusinessException.of(400, "error.permission.breakGlassHealth");
        }
        String standardKey = switch (target.getRole() == null ? "" : target.getRole()) {
            case "管理者" -> "role-admin";
            case "営業" -> "role-sales";
            case "HR" -> "role-hr";
            case "マネージャー" -> "role-manager";
            case "要員" -> "role-member";
            default -> null;
        };
        boolean standardKept = standardKey != null && requestedKeys.contains(standardKey)
                || ADMIN_ROLE.equals(target.getRole()) && requestedKeys.contains(PRIVACY_ADMIN_GROUP_KEY);
        if (!standardKept) {
            throw BusinessException.of(400, "error.permission.healthStandardGroupRequired");
        }
        boolean addingStressOperator = requestedKeys.contains(STRESS_OPERATOR_GROUP_KEY)
                && !beforeKeys.contains(STRESS_OPERATOR_GROUP_KEY);
        if (addingStressOperator && (confirmation == null
                || !confirmation.noPersonnelAuthorityConfirmed()
                || !StringUtils.hasText(confirmation.reason()))) {
            throw BusinessException.of(400, "error.permission.stressOperatorConfirmationRequired");
        }
    }

    /**
     * 会計閲覧（gl-viewer）の guard（#1683）。会計帳簿のメニューは管理者・マネージャーだけに付くため
     * （.kiro/specs/general-ledger GL-06「営業・HR・要員は画面・API とも 403」）、他の役割へ新しく
     * 割り当てても効かず、開けない権限だけが残る。効かない組合せを作らないよう新規割当を拒む。
     * 既に割り当てられているものは、外す変更も含め拒まない（割当画面が警告を出す）。
     */
    private void guardGlViewerAssignment(SysUser target, Set<String> beforeKeys, Set<String> requestedKeys) {
        if (!requestedKeys.contains(GL_VIEWER_GROUP_KEY) || beforeKeys.contains(GL_VIEWER_GROUP_KEY)) {
            return;
        }
        if (!ADMIN_ROLE.equals(target.getRole()) && !MANAGER_ROLE.equals(target.getRole())) {
            throw BusinessException.of(400, "error.permission.glViewerRoleRestriction");
        }
    }

    private void insertHealthAssignmentAudit(String username, Long userId, Set<String> beforeKeys,
                                             Set<String> afterKeys,
                                             HealthAssignmentConfirmation confirmation,
                                             LocalDateTime now) {
        AuditLog entry = new AuditLog();
        entry.setUsername(username);
        entry.setMethod("SECURITY");
        entry.setUri("/api/permission-groups/users/" + userId);
        entry.setStatus(200);
        entry.setApplicationCode("HEALTH_GROUP_CHANGED");
        entry.setSuccessFlag(true);
        entry.setReferenceType("SYS_USER");
        entry.setReferenceId(userId);
        entry.setBeforeState(auditState(beforeKeys));
        String after = auditState(afterKeys);
        if (confirmation != null && StringUtils.hasText(confirmation.reason())) {
            after = after + ";stressOperatorConfirmed=true;reason=" + confirmation.reason().trim();
            if (after.length() > AUDIT_STATE_MAX_LENGTH) {
                after = after.substring(0, AUDIT_STATE_MAX_LENGTH);
            }
        }
        entry.setAfterState(after);
        com.ses.common.audit.ActorAttribution actor =
                com.ses.common.audit.ExecutionActorContext.resolve();
        entry.setActorType(actor.actorType().name());
        entry.setConfirmationSource(actor.confirmationSource().name());
        entry.setHumanUserId(actor.humanUserId());
        entry.setCreatedAt(now);
        if (auditLogMapper.insert(entry) != 1) {
            throw BusinessException.of("error.permission.auditFailed");
        }
    }

    /**
     * 健康groupの割当・解除（役割変更で外れる場合を含む）を、対象者とほかの管理者へ知らせる。中身は書かない。
     *
     * <p>宛先で遷移先を分ける。対象者本人は利用者管理（{@code /user/list}）も menu {@code user} も
     * 開けない（HR・営業・要員では通知自体が一覧に出なかった）ため、認証済み全員が開ける本人の健康
     * （{@link NotificationLinks#PROFILE_HEALTH}）へ送り、種別 {@code HEALTH_GROUP_CHANGED} は
     * {@code NotificationMapper} の本人宛の個人種別に入れて menu の有無で隠さない。ほかの管理者は
     * 利用者管理で割当を確かめられるよう {@link NotificationLinks#USER_LIST}・menu {@code user} のまま。</p>
     */
    private void notifyHealthAssignmentChanged(Long actorId, Long targetUserId, LocalDateTime now) {
        Set<Long> recipients = new LinkedHashSet<>();
        recipients.add(targetUserId);
        List<SysUser> administrators = sysUserMapper.selectActiveByRoleAndTenant(ADMIN_ROLE, tenantId());
        if (administrators != null) {
            administrators.stream().filter(java.util.Objects::nonNull).map(SysUser::getId)
                    .filter(java.util.Objects::nonNull).forEach(recipients::add);
        }
        recipients.remove(actorId);
        String title = MessageUtils.getMessage("health.notification.title");
        for (Long recipient : recipients) {
            boolean self = recipient.equals(targetUserId);
            notificationService.publishToUser(recipient, "HEALTH_GROUP_CHANGED", title,
                    "[\"health.notification.body\"]",
                    self ? NotificationLinks.PROFILE_HEALTH : NotificationLinks.USER_LIST,
                    "health-group-changed:" + targetUserId + ":" + now + ":" + recipient,
                    self ? "health-worker" : "user");
        }
    }

    /** 編集の元の割当を照合しない置換（利用者の作成・role 変更に伴う既定の group への割当など）。 */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void replaceAssignments(Long userId, Set<Long> groupIds, Authentication authentication) {
        replaceAssignments(userId, groupIds, null, authentication);
    }

    @Override
    public IPage<PermissionAssignmentDto> pageAssignments(long current, long size, String keyword, String role) {
        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId())
                .eq(StringUtils.hasText(role), SysUser::getRole, role);
        if (StringUtils.hasText(keyword)) {
            String value = keyword.trim();
            query.and(w -> w.like(SysUser::getUsername, LikeEscape.escape(value)).or().like(SysUser::getRealName, LikeEscape.escape(value)));
        }
        query.orderByAsc(SysUser::getRole).orderByAsc(SysUser::getId);
        Page<SysUser> users = sysUserMapper.selectPage(PageUtils.safePage(current, size, 20L, MAX_PAGE_SIZE), query);
        Map<Long, List<Long>> assigned = new HashMap<>();
        List<Long> userIds = users.getRecords().stream().map(SysUser::getId).toList();
        if (!userIds.isEmpty()) {
            userPermissionGroupMapper.selectList(new LambdaQueryWrapper<UserPermissionGroup>()
                            .eq(UserPermissionGroup::getTenantId, tenantId())
                            .in(UserPermissionGroup::getUserId, userIds)
                            .orderByAsc(UserPermissionGroup::getId))
                    .forEach(row -> assigned.computeIfAbsent(row.getUserId(), id -> new ArrayList<>())
                            .add(row.getGroupId()));
        }
        Long actorId = SecurityUtils.currentUserId();
        Page<PermissionAssignmentDto> result = new Page<>(users.getCurrent(), users.getSize(), users.getTotal());
        result.setRecords(users.getRecords().stream().map(user -> {
            PermissionAssignmentDto dto = new PermissionAssignmentDto();
            dto.setUserId(user.getId());
            dto.setUsername(user.getUsername());
            dto.setRealName(user.getRealName());
            dto.setRole(user.getRole());
            dto.setStatus(user.getStatus());
            dto.setGroupIds(assigned.getOrDefault(user.getId(), List.of()));
            dto.setSelf(user.getId().equals(actorId));
            return dto;
        }).toList());
        return result;
    }

    /** 数え方は本番の開放の条件と同じ部品に任せる。部品の無い環境（本番以外）では数えない。 */
    @Override
    public PrivacyAdministratorCountDto privacyAdministratorCount() {
        PrivacyAdministratorCounter counter = privacyAdministratorCounterProvider == null ? null
                : privacyAdministratorCounterProvider.getIfAvailable();
        if (counter == null) {
            return new PrivacyAdministratorCountDto(false, false, 0, 0, false, null);
        }
        AdministratorConditionCheck check = counter.currentPrivacyAdministrators();
        return new PrivacyAdministratorCountDto(true, check.verifiable(), check.count(), check.required(),
                check.verifiable() && check.satisfied(),
                check.evaluated() ? null : PrivacyAdministratorCountDto.IDP_UNREGISTERED);
    }

    /** privacy-admin の人数を数える部品（本番だけ）。手動構築のテストと本番以外の環境では無い。 */
    private ObjectProvider<PrivacyAdministratorCounter> privacyAdministratorCounterProvider;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPrivacyAdministratorCounterProvider(
            ObjectProvider<PrivacyAdministratorCounter> privacyAdministratorCounterProvider) {
        this.privacyAdministratorCounterProvider = privacyAdministratorCounterProvider;
    }

    /**
     * privacy-admin の割当 guard（production-bridge-phased-plan.md §6.7）。
     * <ul>
     *   <li>対象ユーザーの role が管理者でなければ400。privacy-admin は '*' を持つので、誤割当を data の deny だけに任せない。</li>
     *   <li>privacy.* の拒否行を持つ他の group との同時割当は409（deny 優先で privacy が使えなくなるため）。
     *       判定は group key の固定値ではなく拒否行の有無で行う。role-admin は拒否行を持たなくなった（#1017）ため、
     *       同時に割り当てても拒まない。</li>
     * </ul>
     */
    private void guardPrivacyAdminAssignment(SysUser target, List<PermissionGroup> groups) {
        if (!ADMIN_ROLE.equals(target.getRole())) {
            throw BusinessException.of(400, "error.permission.adminOnlyGroup");
        }
        // break-glass username は incident 外の OIDC session が失効させられ、break-glass session では privacy が
        // DENY_SCOPE になる。privacy 管理者として使えない口座を割り当てさせない（W3-14 review P3-11）。
        if (isBreakGlassUsername(target.getUsername())) {
            throw BusinessException.of(400, "error.permission.breakGlassPrivacyAdmin");
        }
        Set<Long> otherGroupIds = new LinkedHashSet<>();
        for (PermissionGroup group : groups) {
            if (group.getId() != null && !PRIVACY_ADMIN_GROUP_KEY.equals(group.getGroupKey())) {
                otherGroupIds.add(group.getId());
            }
        }
        if (otherGroupIds.isEmpty()) {
            return;
        }
        Long denying = permissionGroupActionMapper.selectCount(new LambdaQueryWrapper<PermissionGroupAction>()
                .eq(PermissionGroupAction::getTenantId, tenantId())
                .in(PermissionGroupAction::getGroupId, otherGroupIds)
                .eq(PermissionGroupAction::getDenyFlag, 1)
                .in(PermissionGroupAction::getActionKey, List.of(PRIVACY_WILDCARD, "*")));
        if (denying == null || denying > 0) {
            throw BusinessException.of(409, "error.permission.privacyGroupConflict");
        }
    }

    /**
     * role が管理者でない利用者へ、管理者専用の権限の行（許可の {@code '*'}・{@code user.*}・{@code permission.manage} など）を持つ group を
     * 新しく割り当てない（400）。group の key ではなく行の action で判定するため、自分で作った group も対象になる。標準の group を外して
     * {@code '*'} の group に替えると、標準の group の拒否の行（{@code contract.cost.view} など）も一緒に消えるため。
     *
     * <p>判定するのは今回足す group だけにする。既に誤って割り当てられた group を外す変更（片方ずつ外す変更を含む）は拒まない。</p>
     */
    private void guardAdministratorGrants(SysUser target, Set<Long> requested, Set<Long> before) {
        if (ADMIN_ROLE.equals(target.getRole())) {
            return;
        }
        Set<Long> added = new LinkedHashSet<>(requested);
        added.removeAll(before);
        if (added.isEmpty()) {
            return;
        }
        boolean administrator = permissionGroupActionMapper.selectList(new LambdaQueryWrapper<PermissionGroupAction>()
                        .eq(PermissionGroupAction::getTenantId, tenantId())
                        .in(PermissionGroupAction::getGroupId, added)
                        .eq(PermissionGroupAction::getDenyFlag, 0))
                .stream().anyMatch(row -> AuthorizationServiceImpl.isAdministratorGrant(row.getActionKey()));
        if (administrator) {
            throw BusinessException.of(400, "error.permission.administratorOnlyActions");
        }
    }

    /** 対象ユーザーの現在の割当group ID（有効・無効を問わない）。 */
    private Set<Long> currentGroupIds(Long userId) {
        Set<Long> groupIds = new LinkedHashSet<>();
        for (UserPermissionGroup assignment : userPermissionGroupMapper.selectList(
                new LambdaQueryWrapper<UserPermissionGroup>()
                        .eq(UserPermissionGroup::getTenantId, tenantId())
                        .eq(UserPermissionGroup::getUserId, userId))) {
            if (assignment.getGroupId() != null) {
                groupIds.add(assignment.getGroupId());
            }
        }
        return groupIds;
    }

    /** 割当group IDの group key（有効・無効を問わない）。 */
    private Set<String> groupKeysOf(Set<Long> groupIds) {
        if (groupIds.isEmpty()) {
            return new java.util.TreeSet<>();
        }
        return groupKeys(permissionGroupMapper.selectList(new LambdaQueryWrapper<PermissionGroup>()
                .eq(PermissionGroup::getTenantId, tenantId())
                .in(PermissionGroup::getId, groupIds)));
    }

    private static Set<String> groupKeys(List<PermissionGroup> groups) {
        Set<String> keys = new java.util.TreeSet<>();
        if (groups != null) {
            for (PermissionGroup group : groups) {
                if (group != null && StringUtils.hasText(group.getGroupKey())) {
                    keys.add(group.getGroupKey());
                }
            }
        }
        return keys;
    }

    /**
     * privacy-admin の割当・解除の required 監査。変更前後の group key を残す（全ての変更に書く監査とは別の行）。
     * 書けなければ例外で割当ごと rollback する。本文に data subject の識別子は入れない。
     */
    private void insertPrivacyAdminAudit(String username, Long userId, Set<String> beforeKeys,
                                         Set<String> afterKeys, LocalDateTime now) {
        AuditLog entry = new AuditLog();
        entry.setUsername(username);
        entry.setMethod("SECURITY");
        entry.setUri("/api/permission-groups/users/" + userId);
        entry.setStatus(200);
        entry.setApplicationCode(PRIVACY_ADMIN_AUDIT_CODE);
        entry.setSuccessFlag(true);
        entry.setReferenceType("SYS_USER");
        entry.setReferenceId(userId);
        entry.setBeforeState(auditState(beforeKeys));
        entry.setAfterState(auditState(afterKeys));
        entry.setCreatedAt(now);
        if (auditLogMapper.insert(entry) != 1) {
            throw BusinessException.of("error.permission.auditFailed");
        }
    }

    private static String auditState(Set<String> keys) {
        String joined = "groups=" + String.join(",", new java.util.TreeSet<>(keys));
        return joined.length() <= AUDIT_STATE_MAX_LENGTH ? joined : joined.substring(0, AUDIT_STATE_MAX_LENGTH);
    }

    /**
     * 変更前から privacy-admin に所属していた有効なユーザーへ通知する（本文に対象者・subject の識別子は入れない）。
     * 対象者本人以外に既存の privacy-admin がいない場合（最初の割当・最後の解除）は、対象者以外の有効な管理者全員へ
     * 通知する（W3-14 review P3-4。通知先が無いまま監査だけが残る状態を作らない）。
     */
    private void notifyPrivacyAdmins(List<Long> existingPrivacyAdmins, Long targetUserId, boolean granted,
                                     LocalDateTime now) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (existingPrivacyAdmins != null) {
            existingPrivacyAdmins.stream().filter(java.util.Objects::nonNull).forEach(recipients::add);
        }
        boolean othersExist = recipients.stream().anyMatch(recipient -> !recipient.equals(targetUserId));
        if (!othersExist) {
            List<SysUser> administrators = sysUserMapper.selectActiveByRoleAndTenant(ADMIN_ROLE, tenantId());
            if (administrators != null) {
                administrators.stream()
                        .filter(java.util.Objects::nonNull)
                        .map(SysUser::getId)
                        .filter(id -> id != null && !id.equals(targetUserId))
                        .forEach(recipients::add);
            }
        }
        if (recipients.isEmpty()) {
            return;
        }
        // 題名は保存する時に決まる（受け手の言語は持たない）。本文は key で保存し、見る人の言語で出す（既存の通知と同じ作り方）。
        String title = MessageUtils.getMessage(granted ? "notification.msg.PRIVACY_ADMIN_GRANTED_TITLE"
                : "notification.msg.PRIVACY_ADMIN_REVOKED_TITLE");
        String message = "[\"notification.msg.PRIVACY_ADMIN_CHANGED\"]";
        String change = granted ? "grant" : "revoke";
        for (Long recipient : recipients) {
            notificationService.publishToUser(recipient, PRIVACY_ADMIN_NOTIFICATION_TYPE, title, message,
                    com.ses.common.constant.NotificationLinks.permissionGroupAudit(targetUserId), "privacy-admin-changed:" + targetUserId + ":" + change + ":" + now + ":" + recipient,
                    "audit-log");
        }
    }

    private Long defaultGroupId(String role) {
        if (!StringUtils.hasText(role)) {
            throw BusinessException.of(400, "error.permission.invalidGroup");
        }
        String groupKey = switch (role) {
            case "管理者" -> "role-admin";
            case "営業" -> "role-sales";
            case "HR" -> "role-hr";
            case "マネージャー" -> "role-manager";
            case "要員" -> "role-member";
            default -> null;
        };
        if (groupKey == null) {
            throw BusinessException.of(400, "error.permission.invalidGroup");
        }
        PermissionGroup group = permissionGroupMapper.selectOne(new LambdaQueryWrapper<PermissionGroup>()
                .eq(PermissionGroup::getTenantId, tenantId())
                .eq(PermissionGroup::getGroupKey, groupKey)
                .eq(PermissionGroup::getEnabled, 1));
        if (group == null) {
            throw BusinessException.of(409, "error.permission.defaultGroupMissing");
        }
        return group.getId();
    }

    private static boolean containsNull(Set<Long> ids) {
        return ids != null && ids.stream().anyMatch(java.util.Objects::isNull);
    }

    private void insertAudit(String username, Long userId, Set<String> beforeKeys, Set<String> afterKeys,
                             LocalDateTime now) {
        AuditLog entry = new AuditLog();
        entry.setUsername(username);
        entry.setMethod("SECURITY");
        entry.setUri("/api/permission-groups/users/" + userId);
        entry.setStatus(200);
        entry.setApplicationCode("PERMISSION_GROUP_CHANGED");
        entry.setSuccessFlag(true);
        entry.setReferenceType("SYS_USER");
        entry.setReferenceId(userId);
        entry.setBeforeState(auditState(beforeKeys));
        entry.setAfterState(auditState(afterKeys));
        entry.setCreatedAt(now);
        if (auditLogMapper.insert(entry) != 1) {
            throw BusinessException.of("error.permission.auditFailed");
        }
    }

    /**
     * break-glass username か。DB の照合順序（大文字小文字を区別しない）で break-glass 行へ解決される表記揺れも
     * 同じ口座とみなす（{@code SecurityConfig} の HTTP Basic 防護と同じ比較。W3-14b review P3-2）。
     */
    private boolean isBreakGlassUsername(String username) {
        if (!StringUtils.hasText(username) || oidcProperties.getBreakGlassUsernames() == null) {
            return false;
        }
        String normalized = username.trim();
        return oidcProperties.getBreakGlassUsernames().stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .anyMatch(normalized::equalsIgnoreCase);
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}

