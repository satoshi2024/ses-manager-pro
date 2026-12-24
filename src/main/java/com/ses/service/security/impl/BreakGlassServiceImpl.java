package com.ses.service.security.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.RequestPaths;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PasswordChangeEnforcementFilter;
import com.ses.dto.security.BreakGlassIncidentView;
import com.ses.entity.AuditLog;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.entity.UserActivation;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserActivationMapper;
import com.ses.common.util.SecurityInfrastructureUtils;
import com.ses.service.security.BreakGlassIncidentKind;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SensitiveActorPolicy;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;
import java.util.TreeSet;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.springframework.security.core.Authentication;

@Service
@RequiredArgsConstructor
@Slf4j
public class BreakGlassServiceImpl implements BreakGlassService {

    private static final String ADMIN_ROLE = "管理者";
    /** NF07 privacy action の接頭辞。break-glass の許可対象にしない。 */
    private static final String PRIVACY_ACTION_PREFIX = "privacy.";

    /** 健康情報の action（#1260）。緊急accessの対象にしない。 */
    private static boolean isHealthAction(String action) {
        return action != null && (action.startsWith("health-worker.") || action.startsWith("health-check.")
                || action.startsWith("doctor-interview.") || action.startsWith("stress-check."));
    }
    /**
     * 登録し直しの申請の承認の時刻と、同じ transaction で出したコードの発行の時刻の差の許容（承認の時刻は発行の直後に取り、DATETIME の
     * 列はどちらも秒に丸める）。
     */
    private static final java.time.Duration ISSUED_CODE_MATCH_WINDOW = java.time.Duration.ofSeconds(2);

    private final BreakGlassIncidentMapper incidentMapper;
    private final SysUserMapper sysUserMapper;
    private final AuditLogMapper auditLogMapper;
    private final PersistentSessionService persistentSessionService;
    private final NotificationService notificationService;
    private final UserActivationMapper activationMapper;
    private final OidcSecurityProperties properties;
    private final Clock clock;

    /** 二人の確認の冷却。単体の生成（試験等）では未配線で、判定しない。 */
    private SensitiveActorPolicy sensitiveActorPolicy;
    private final com.ses.config.ThinnedWarnings incidentWarnings = new com.ses.config.ThinnedWarnings();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSensitiveActorPolicy(SensitiveActorPolicy sensitiveActorPolicy) {
        this.sensitiveActorPolicy = sensitiveActorPolicy;
    }

    @Override
    public boolean hasActiveIncident() {
        try {
            // 匿名の login 画面には利用者の tenant の文脈が無い。配備の tenant（prod では必須）で判定する（ENT-AUTH-E4）
            String tenantId = StringUtils.hasText(properties.getTenantId()) ? properties.getTenantId().trim() : tenantId();
            return incidentMapper.selectActive(tenantId, LocalDateTime.now(clock)) != null;
        } catch (RuntimeException e) {
            // 匿名の login 画面ごとに呼ばれるため、DB の障害の間に log を溢れさせない（種類ごとに1分に1行。E4 review P3-4）
            incidentWarnings.warn(log, "hasActiveIncident:" + e.getClass().getSimpleName(),
                    "break-glass incidentを確認できないため無効として扱います: exceptionClass=" + e.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    public boolean isLoginAllowed(String username) {
        if (!properties.isBreakGlassLoginEnabled() || !properties.isBreakGlassUsername(username)) {
            return false;
        }
        try {
            SysUser user = resolveBreakGlassUser(username);
            String tenantId = authenticatedTenant(user);
            return tenantId != null && oidcTenantMatches(tenantId)
                    && incidentMapper.selectActive(tenantId, LocalDateTime.now(clock)) != null;
        } catch (RuntimeException e) {
            log.warn("break-glass loginのtenant/incidentを確認できないため無効として扱います", e);
            return false;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BreakGlassIncident create(Long actorId, String reason, boolean idpOutageConfirmed,
                                     int durationMinutes, String correlationId, Set<String> allowedActions) {
        requireAdmin(actorId);
        if (!idpOutageConfirmed) {
            throw BusinessException.of(409, "error.breakGlass.idpOutageRequired");
        }
        if (!StringUtils.hasText(reason) || !StringUtils.hasText(correlationId)
                || durationMinutes < 1 || durationMinutes > 120) {
            throw BusinessException.of(400, "error.breakGlass.invalidRequest");
        }
        if (sensitiveActorPolicy != null) {
            sensitiveActorPolicy.requireSettled(actorId);
        }
        String serializedActions = validateAndSerializeActions(allowedActions);
        LocalDateTime now = LocalDateTime.now(clock);
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setTenantId(tenantId());
        incident.setIncidentKey(UUID.randomUUID().toString());
        incident.setStatus("PENDING");
        incident.setReason(reason.trim());
        incident.setIdpOutageConfirmed(1);
        incident.setCorrelationId(correlationId.trim());
        incident.setAllowedActions(serializedActions);
        incident.setRequestedBy(actorId);
        incident.setEnabledUntil(now.plusMinutes(durationMinutes));
        if (incidentMapper.insert(incident) != 1) {
            throw BusinessException.of("error.breakGlass.saveFailed");
        }
        auditRequired(actorId, incident, "BREAK_GLASS_INCIDENT_CREATED", 201);
        return incident;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BreakGlassIncident approve(Long actorId, Long incidentId) {
        requireAdmin(actorId);
        BreakGlassIncident incident = incidentMapper.selectByIdForUpdate(tenantId(), incidentId);
        LocalDateTime now = LocalDateTime.now(clock);
        // 緊急の口座の登録し直しの申請は、ここでは承認しない（login を許す行にしない。承認は BreakGlassAccountResetService が
        // 設定コードの発行と一緒に行う。idp_outage_confirmed = 0 の行は元から拒むが、種類でも拒む）
        if (incident == null || BreakGlassIncidentKind.of(incident.getIncidentKey()) != BreakGlassIncidentKind.NORMAL
                || !"PENDING".equals(incident.getStatus())
                || !Integer.valueOf(1).equals(incident.getIdpOutageConfirmed())
                || !incident.getEnabledUntil().isAfter(now)) {
            throw BusinessException.of(409, "error.breakGlass.notApprovable");
        }
        if (actorId.equals(incident.getRequestedBy()) || incident.getApprovedBy1() != null) {
            throw BusinessException.of(409, "error.breakGlass.distinctApproverRequired");
        }
        // 資格情報・権限を別の管理者に変えられてから24時間の管理者は、申請にも承認にも加われない（ENT-AUTH-E D2・E2 P2-5）。両者を見る
        if (sensitiveActorPolicy != null) {
            sensitiveActorPolicy.requireSettled(actorId, incident.getRequestedBy());
        }
        // 起票者と別の日常の管理者1名の承認で有効になる（2026-11-29 の利用者の決定。日常の管理者は2名）
        incident.setApprovedBy1(actorId);
        incident.setApprovedAt1(now);
        incident.setEnabledFrom(now);
        incident.setStatus("ACTIVE");
        if (incidentMapper.updateById(incident) != 1) {
            throw BusinessException.of("error.breakGlass.saveFailed");
        }
        auditRequired(actorId, incident, "BREAK_GLASS_ACTIVATED", 200);
        notifyActivation(incident);
        return incident;
    }

    @Override
    public boolean bindSession(HttpServletRequest request, String username) {
        if (!properties.isBreakGlassUsername(username)) {
            return true;
        }
        SysUser user = resolveBreakGlassUser(username);
        String tenantId = authenticatedTenant(user);
        if (tenantId == null || !oidcTenantMatches(tenantId)) {
            return false;
        }
        BreakGlassIncident incident;
        try {
            incident = incidentMapper.selectActive(tenantId, LocalDateTime.now(clock));
        } catch (RuntimeException e) {
            log.warn("break-glass incidentを取得出来ないためsessionを発行しません", e);
            return false;
        }
        if (incident == null || !tenantId.equals(incident.getTenantId())
                || !"ACTIVE".equals(incident.getStatus())) {
            return false;
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(INCIDENT_ID_ATTRIBUTE, incident.getId());
        session.setAttribute(EXPIRES_AT_ATTRIBUTE, incident.getEnabledUntil());
        session.setAttribute(TICKET_ATTRIBUTE, incident.getCorrelationId());
        return true;
    }

    @Override
    public BreakGlassDecision validateBoundSession(HttpServletRequest request, Authentication authentication) {
        if (authentication == null || !properties.isBreakGlassUsername(authentication.getName())) {
            return BreakGlassDecision.ALLOW;
        }
        String tenantId = authenticatedTenant(authentication);
        if (tenantId == null || !oidcTenantMatches(tenantId)) {
            // InternalTenantContextFilterより前に実行されるため、ここでtenant欠落・不一致を止める。
            return BreakGlassDecision.DENY_SCOPE;
        }
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(INCIDENT_ID_ATTRIBUTE) instanceof Long incidentId)) {
            return revokeAndReject(request, authentication, "BREAK_GLASS_INCIDENT_UNBOUND");
        }
        BreakGlassIncident incident;
        try {
            incident = incidentMapper.selectByIdAndTenant(tenantId, incidentId);
        } catch (RuntimeException e) {
            log.warn("break-glass incidentの再検証に失敗しました", e);
            return revokeAndReject(request, authentication, "BREAK_GLASS_INCIDENT_UNAVAILABLE");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (incident != null && !tenantId.equals(incident.getTenantId())) {
            return BreakGlassDecision.DENY_SCOPE;
        }
        if (!isActiveBoundIncident(incident, tenantId, now)) {
            return revokeAndReject(request, authentication, "BREAK_GLASS_INCIDENT_EXPIRED");
        }
        if (isAuthenticationInfrastructure(request) || isPassiveInfrastructure(request)) {
            return BreakGlassDecision.ALLOW;
        }
        // #1209: ログイン直後・第二要素の後の着地（GET /）は、使える画面への振り分け
        // （LoginPageController）だけを行うため通す。/ 自体は dashboard.view に解決され、
        // ここで断ると「入れたのに403」になる。
        if ("GET".equals(request.getMethod())
                && "/".equals(RequestPaths.pathWithinApplication(request))) {
            return BreakGlassDecision.ALLOW;
        }
        // 初回パスワード変更が必要なsessionだけ、変更画面のGETと変更APIのPUTをincident scope外でも許す。
        // 変更画面はaction keyを持たずscopeへ入れられないため、ここで許さないと変更を完了できない（review P2-1）。
        // 要求の無いsessionでは、この2つも通常どおりscopeで判定する。
        if (PasswordChangeEnforcementFilter.isChangeEndpoint(request.getMethod(), RequestPaths.pathWithinApplication(request))
                && isPasswordChangeRequired(session, authentication)) {
            return BreakGlassDecision.ALLOW;
        }
        String action = (String) request.getAttribute(ActionPermissionResolver.REQUEST_ACTION_ATTRIBUTE);
        if (!StringUtils.hasText(action)) {
            action = ActionPermissionResolver.resolve(request.getMethod(), RequestPaths.pathWithinApplication(request));
        }
        // 起票時に privacy を拒否していても、DBへ直接書かれたincidentで privacy を開かない（多重防御）。
        if (!StringUtils.hasText(action) || action.startsWith(PRIVACY_ACTION_PREFIX)
                || isHealthAction(action)
                || !allowedActions(incident).contains(action)) {
            return BreakGlassDecision.DENY_SCOPE;
        }
        return BreakGlassDecision.ALLOW;
    }

    @Override
    public boolean allowsInBoundSession(HttpServletRequest request, Authentication authentication, String action) {
        if (authentication == null || !properties.isBreakGlassUsername(authentication.getName())) {
            return true;
        }
        String tenantId = authenticatedTenant(authentication);
        if (tenantId == null || !oidcTenantMatches(tenantId) || !StringUtils.hasText(action)
                || action.startsWith(PRIVACY_ACTION_PREFIX) || isHealthAction(action)) {
            return false;
        }
        HttpSession session = request == null ? null : request.getSession(false);
        if (session == null || !(session.getAttribute(INCIDENT_ID_ATTRIBUTE) instanceof Long incidentId)) {
            return false;
        }
        try {
            BreakGlassIncident incident = incidentMapper.selectByIdAndTenant(tenantId, incidentId);
            return isActiveBoundIncident(incident, tenantId, LocalDateTime.now(clock)) && allowedActions(incident).contains(action);
        } catch (RuntimeException e) {
            log.warn("break-glass incidentを確認できないため導線を出しません: exceptionClass={}", e.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void close(Long actorId, Long incidentId) {
        requireAdmin(actorId);
        BreakGlassIncident incident = incidentMapper.selectByIdForUpdate(tenantId(), incidentId);
        if (incident == null || "CLOSED".equals(incident.getStatus())) {
            throw BusinessException.of(409, "error.breakGlass.notClosable");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        incident.setStatus("CLOSED");
        incident.setClosedBy(actorId);
        incident.setClosedAt(now);
        if (incidentMapper.updateById(incident) != 1) {
            throw BusinessException.of("error.breakGlass.saveFailed");
        }
        // 緊急の口座の登録し直しの申請の終了は取消し。login を許していない行のため、緊急の口座の session は切らない
        // （緊急の手続で入っている最中の session を、別の申請の取消しで終えない）
        if (BreakGlassIncidentKind.of(incident.getIncidentKey()) == BreakGlassIncidentKind.ACCOUNT_RESET) {
            auditRequired(actorId, incident, "BREAK_GLASS_ACCOUNT_RESET_CANCELLED", 200);
            return;
        }
        // 監査が確定しない場合はtransaction全体をrollbackし、incidentを曖昧に終了させない。
        auditRequired(actorId, incident, "BREAK_GLASS_CLOSED", 200);
        // login を許す別の有効な手続が残る時は、緊急の口座の全ての session をここで失効させない（利用者の決定 2026-12-09。
        // ENT-BREAKGLASS-UI の独立 review P3-2）。session と手続の束ねは HttpSession にだけあり、ここでは引けない。終えた手続に
        // 束ねた session と束ねの無い session は、次の要求で validateBoundSession が拒み、その session を失効させる。残る手続に
        // 束ねた session は続く。他に無い時・確かめられない時は、今までどおり全てをここで失効させる。
        if (otherLoginIncidentRemains(incident.getId(), now)) {
            log.info("[緊急の手続] 別の有効な手続が残るため、緊急の口座の session は次の要求で判定します: closedIncidentId={}",
                    incident.getId());
            return;
        }
        if (properties.getBreakGlassUsernames() != null) {
            for (String username : properties.getBreakGlassUsernames()) {
                SysUser user = sysUserMapper.selectByUsernameAndTenant(username, tenantId());
                if (user != null) {
                    persistentSessionService.revokeAllForUser(user.getId(), "BREAK_GLASS_INCIDENT_CLOSED");
                }
            }
        }
    }

    @Override
    public Page<BreakGlassIncidentView> list(Long actorId, long current, long size) {
        requireAdmin(actorId);
        Page<BreakGlassIncident> page = incidentMapper.selectPage(PageUtils.safePage(current, size),
                new LambdaQueryWrapper<BreakGlassIncident>().eq(BreakGlassIncident::getTenantId, tenantId())
                        .orderByDesc(BreakGlassIncident::getId));
        Set<Long> userIds = new HashSet<>();
        for (BreakGlassIncident incident : page.getRecords()) {
            userIds.add(incident.getRequestedBy());
            userIds.add(incident.getApprovedBy1());
            userIds.add(incident.getClosedBy());
            userIds.add(BreakGlassIncidentKind.accountResetTarget(incident.getIncidentKey()));
        }
        userIds.remove(null);
        Map<Long, String> names = new HashMap<>();
        if (!userIds.isEmpty()) {
            for (SysUser user : sysUserMapper.selectByIdsIncludingDeleted(userIds)) {
                names.put(user.getId(), displayName(user));
            }
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Page<BreakGlassIncidentView> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(incident -> view(incident, actorId, names, now)).toList());
        return result;
    }

    private BreakGlassIncidentView view(BreakGlassIncident incident, Long actorId, Map<Long, String> names, LocalDateTime now) {
        BreakGlassIncidentKind kind = BreakGlassIncidentKind.of(incident.getIncidentKey());
        Long target = BreakGlassIncidentKind.accountResetTarget(incident.getIncidentKey());
        boolean closed = "CLOSED".equals(incident.getStatus());
        List<String> actions = kind == BreakGlassIncidentKind.ACCOUNT_RESET ? List.of()
                : List.copyOf(new TreeSet<>(allowedActions(incident)));
        String status = displayStatus(incident, kind, now);
        // 発行した設定コードの期限は、承認（発行）の時刻からコードの有効期間（申請の行の期限は承認の期限で、コードの期限ではない）
        LocalDateTime codeExpiresAt = "ISSUED".equals(status) && incident.getApprovedAt1() != null
                ? incident.getApprovedAt1().plus(UserActivationPurpose.BREAK_GLASS_RESET.lifetime()) : null;
        String codeState = "ISSUED".equals(status) ? codeState(incident, target, now) : null;
        return new BreakGlassIncidentView(incident.getId(), kind, status, !closed,
                actorId != null && actorId.equals(incident.getRequestedBy()), incident.getReason(), incident.getCorrelationId(),
                actions, incident.getRequestedBy(), names.get(incident.getRequestedBy()),
                incident.getApprovedBy1(), names.get(incident.getApprovedBy1()),
                incident.getClosedBy(), names.get(incident.getClosedBy()), target, names.get(target),
                incident.getCreatedAt(), incident.getApprovedAt1(), incident.getEnabledFrom(), incident.getEnabledUntil(),
                incident.getClosedAt(), codeExpiresAt, codeState);
    }

    /**
     * 登録し直しで出した設定コードの今の状態（ENT-BREAKGLASS-UI の独立 review（6f7cab34）P3-3）: {@code UNUSED}（使える）・
     * {@code USED}（設定を終えた）・{@code REVOKED}（取り消した。他のコードでの設定の完了・認証アプリの解除などでの取消しを含む）・
     * {@code REPLACED}（新しい登録し直しのコードで置き換えた）・{@code EXPIRED}（期限切れ）。発行の行を1つに決められない・引けない時は
     * null（画面は「口座の安全」で確かめるよう案内する）。
     */
    private String codeState(BreakGlassIncident incident, Long target, LocalDateTime now) {
        LocalDateTime approvedAt = incident.getApprovedAt1();
        if (target == null || incident.getApprovedBy1() == null || approvedAt == null) {
            return null;
        }
        try {
            List<UserActivation> rows = activationMapper.selectBreakGlassResetIssued(tenantId(), target, incident.getApprovedBy1(),
                    approvedAt.minus(ISSUED_CODE_MATCH_WINDOW), approvedAt.plus(ISSUED_CODE_MATCH_WINDOW));
            if (rows == null || rows.size() != 1) {
                return null;
            }
            UserActivation row = rows.get(0);
            if (row.getActivePurpose() != null) {
                return row.getExpiresAt() != null && row.getExpiresAt().isAfter(now) ? "UNUSED" : "EXPIRED";
            }
            return switch (String.valueOf(row.getClosedReason())) {
                case "CONSUMED" -> "USED";
                case "REVOKED" -> "REVOKED";
                case "REISSUED" -> "REPLACED";
                case "EXPIRED" -> "EXPIRED";
                default -> null;
            };
        } catch (RuntimeException e) {
            log.warn("[緊急の手続] 登録し直しのコードの状態を引けないため、一覧に出しません: incidentId={}, exceptionClass={}",
                    incident.getId(), e.getClass().getSimpleName());
            return null;
        }
    }

    /** 表示の状態。期限を過ぎた承認待ち・有効の行は、DB の状態を変えずに期限切れと出す。 */
    private static String displayStatus(BreakGlassIncident incident, BreakGlassIncidentKind kind, LocalDateTime now) {
        if ("CLOSED".equals(incident.getStatus())) {
            return kind == BreakGlassIncidentKind.ACCOUNT_RESET && incident.getApprovedBy1() != null ? "ISSUED" : "CLOSED";
        }
        if (incident.getEnabledUntil() == null || !incident.getEnabledUntil().isAfter(now)) {
            return "EXPIRED";
        }
        return "ACTIVE".equals(incident.getStatus()) ? "ACTIVE" : "PENDING".equals(incident.getStatus()) ? "PENDING" : "EXPIRED";
    }

    private static String displayName(SysUser user) {
        return StringUtils.hasText(user.getRealName()) ? user.getRealName() + " (" + user.getUsername() + ")" : user.getUsername();
    }

    private void requireAdmin(Long actorId) {
        SysUser user = actorId == null ? null : sysUserMapper.selectByIdAndTenant(actorId, tenantId());
        if (user == null || !ADMIN_ROLE.equals(user.getRole()) || !Integer.valueOf(1).equals(user.getStatus())) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    private BreakGlassIncident activeIncident() {
        try {
            return incidentMapper.selectActive(tenantId(), LocalDateTime.now(clock));
        } catch (RuntimeException e) {
            log.warn("break-glass incidentを取得出来ないためsessionを発行しません", e);
            return null;
        }
    }

    /** 終えた手続の他に、緊急の口座の login を許す有効な手続があるか（確かめられない時は無いとして扱い、全て失効させる側に倒す）。 */
    private boolean otherLoginIncidentRemains(Long closedIncidentId, LocalDateTime now) {
        try {
            BreakGlassIncident other = incidentMapper.selectActive(tenantId(), now);
            return other != null && !closedIncidentId.equals(other.getId());
        } catch (RuntimeException e) {
            log.warn("[緊急の手続] 別の有効な手続を確かめられないため、緊急の口座の session を全て失効させます: exceptionClass={}",
                    e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean isActiveBoundIncident(BreakGlassIncident incident, String tenantId, LocalDateTime now) {
        return incident != null && tenantId.equals(incident.getTenantId())
                && "ACTIVE".equals(incident.getStatus())
                && Integer.valueOf(1).equals(incident.getIdpOutageConfirmed())
                && (incident.getApprovedBy1() != null && !incident.getApprovedBy1().equals(incident.getRequestedBy())
                || incident.getIncidentKey() != null && incident.getIncidentKey().startsWith("EMERGENCY:"))
                && incident.getEnabledFrom() != null && !incident.getEnabledFrom().isAfter(now)
                && incident.getEnabledUntil() != null && incident.getEnabledUntil().isAfter(now);
    }

    private boolean isAuthenticationInfrastructure(HttpServletRequest request) {
        return ActionPermissionResolver.isAuthenticationInfrastructure(
                request.getMethod(), RequestPaths.pathWithinApplication(request));
    }

    /**
     * sessionの初回パスワード変更要求（{@code PasswordChangeEnforcementFilter}）、または認証主体の
     * {@code sys_user.password_change_required = 1}（login時点の値。変更成功時に {@code ProfileApiController} が消す）。
     */
    private static boolean isPasswordChangeRequired(HttpSession session, Authentication authentication) {
        if (PasswordChangeEnforcementFilter.isChangeRequired(session)) {
            return true;
        }
        return authentication != null && authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                && loginUser.getSysUser() != null
                && Integer.valueOf(1).equals(loginUser.getSysUser().getPasswordChangeRequired());
    }

    /** incidentを再検証した上で、画面描画に不可欠な静的リソースとERRORディスパッチだけscope対象外とする。 */
    private boolean isPassiveInfrastructure(HttpServletRequest request) {
        return SecurityInfrastructureUtils.isStaticResource(request)
                || SecurityInfrastructureUtils.isErrorDispatch(request);
    }

    private Set<String> allowedActions(BreakGlassIncident incident) {
        if (!StringUtils.hasText(incident.getAllowedActions())) {
            return Set.of();
        }
        return Arrays.stream(incident.getAllowedActions().split(","))
                .map(String::trim).filter(StringUtils::hasText).collect(Collectors.toUnmodifiableSet());
    }

    private BreakGlassDecision revokeAndReject(HttpServletRequest request, Authentication authentication, String reason) {
        try {
            persistentSessionService.revokeCurrent(request, authentication, reason);
        } catch (RuntimeException e) {
            log.error("break-glass sessionの失効記録に失敗しました: {}", reason, e);
        }
        return BreakGlassDecision.REVOKE;
    }

    private String validateAndSerializeActions(Set<String> actions) {
        if (actions == null || actions.isEmpty() || actions.size() > 20) {
            throw BusinessException.of(400, "error.breakGlass.invalidRequest");
        }
        TreeSet<String> normalized = actions.stream().filter(StringUtils::hasText)
                .map(String::trim).collect(Collectors.toCollection(TreeSet::new));
        if (normalized.size() != actions.size() || normalized.stream().anyMatch(action ->
                !ActionPermissionResolver.isKnownAction(action) || action.contains("*")
                        || "permission.manage".equals(action)
                        || action.startsWith("user.")
                        // NF07: privacy は既知resource（isKnownAction=true）だが、緊急accessの対象にしない（W-5 §6.8）。
                        || action.startsWith(PRIVACY_ACTION_PREFIX)
                        || isHealthAction(action))) {
            throw BusinessException.of(400, "error.breakGlass.invalidRequest");
        }
        return String.join(",", normalized);
    }

    private void notifyActivation(BreakGlassIncident incident) {
        Set<Long> recipients = new java.util.LinkedHashSet<>();
        recipients.add(incident.getRequestedBy());
        recipients.add(incident.getApprovedBy1());
        recipients.remove(null);
        AccountingTenantContextHolder.runWithTenant(incident.getTenantId(), () -> {
            for (Long userId : recipients) {
                notificationService.publishToUser(userId, "BREAK_GLASS_ACTIVE", "緊急アクセスが有効になりました",
                        "監査ログで対象操作と期限を確認してください", com.ses.common.constant.NotificationLinks.breakGlassAudit(incident.getId()),
                        "break-glass-active:" + incident.getId() + ":" + userId, "audit-log");
            }
        });
    }

    private void auditRequired(Long actorId, BreakGlassIncident incident, String code, int status) {
        AuditLog audit = new AuditLog();
        audit.setUsername("user:" + actorId);
        audit.setMethod("SECURITY");
        audit.setUri("/api/security/break-glass/incidents/" + incident.getId());
        audit.setStatus(status);
        audit.setApplicationCode(code);
        audit.setSuccessFlag(true);
        audit.setCreatedAt(LocalDateTime.now(clock));
        if (auditLogMapper.insert(audit) != 1) {
            throw BusinessException.of("error.breakGlass.auditFailed");
        }
    }

    private String tenantId() {
        String contextTenant = AccountingTenantContextHolder.requireTenantContext();
        if (!oidcTenantMatches(contextTenant)) {
            throw BusinessException.of(403, "error.tenant.contextMismatch");
        }
        return contextTenant;
    }

    /** 認証主体のSysUserだけからtenantを解決する。設定値・request入力をtenantの代替にしない。 */
    private String authenticatedTenant(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof com.ses.config.LoginUser loginUser)) {
            return null;
        }
        return authenticatedTenant(loginUser.getSysUser());
    }

    /**
     * 入力名が解決した {@code sys_user} の行。行の username も設定の break-glass 名と同じ規則で一致する場合だけ返し、
     * それ以外は {@code null}（DOC-FINAL review P2-1）。照合順序が入力名を設定とは別の口座へ解決した場合に、その口座を
     * break-glass として扱わないため（{@code OidcSecurityProperties#isBreakGlassUsername} の比較は照合順序と等価ではない）。
     * 行の username は前後空白を除かずに比べる（先頭の空白に意味がある別の行を設定の口座とみなさない。delta review P3-a）。
     */
    private SysUser resolveBreakGlassUser(String username) {
        SysUser user = sysUserMapper.selectByUsername(username);
        if (user == null || !properties.isBreakGlassStoredUsername(user.getUsername())) {
            return null;
        }
        return user;
    }

    private String authenticatedTenant(SysUser user) {
        if (user == null || !StringUtils.hasText(user.getTenantId())) {
            return null;
        }
        return user.getTenantId().trim();
    }

    private boolean oidcTenantMatches(String tenantId) {
        return StringUtils.hasText(tenantId)
                && (!StringUtils.hasText(properties.getTenantId())
                || tenantId.equals(properties.getTenantId().trim()));
    }
}
