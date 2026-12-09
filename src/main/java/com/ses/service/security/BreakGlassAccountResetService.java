package com.ses.service.security;

import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.AuditLog;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 緊急の口座の登録し直し（端末の紛失・保持者の交代。ENT-BREAKGLASS-UI B2）。新しい承認の仕組みは作らず、既存の部品を組み合わせる。
 *
 * <ol>
 *   <li>申請: 管理者1名が、緊急の手続の表（{@code t_break_glass_incident}）に申請の行を作る（{@link BreakGlassIncidentKind#ACCOUNT_RESET}。
 *       理由・管理番号が要る。状態は {@code PENDING}、承認の期限は24時間）。login を許す行にはならない（{@code idp_outage_confirmed = 0}・
 *       許可する操作は空・{@code ACTIVE} にしない）。</li>
 *   <li>承認: 起票者と別の管理者1名が承認すると（緊急の手続と同じ起票1＋承認1。{@code BreakGlassServiceImpl#approve} と同じ規則）、
 *       同じ transaction で、緊急の口座用の1回だけの設定コード（{@link UserActivationPurpose#BREAK_GLASS_RESET}。24時間）を発行し、
 *       申請の行を閉じる。コードは承認の応答にだけ載る。呼出元は {@link AdministratorOperationService#run} で包む（直前の確認・理由・
 *       口座の記録・本人と全ての管理者への通知）。</li>
 *   <li>使用: 保持者（新しい保持者でもよい）が {@code /activate} でパスワードと認証アプリを設定する。今の登録とパスワードは使い終えるまで残るため、
 *       緊急の口座の起動条件（登録済み1件）は途中で割れず、最後の1件の解除（{@code error.mfaReset.lastBreakGlass}）も要らない。使い終えると、
 *       前の保持者のパスワード・認証アプリ・回復コード・session・覚えた端末は使えなくなる（{@code UserActivationServiceImpl#complete}）。</li>
 * </ol>
 *
 * <p>規則: 起票者・承認者は有効な管理者で（起票者は承認の時にも有効な管理者であること）、対象の緊急の口座自身ではない。
 * 資格情報を別の管理者に変えられてから24時間の管理者は、起票にも承認にも加われない（{@link SensitiveActorPolicy}。承認では起票者も見る）。
 * 同じ口座の承認待ちの申請は1つだけ。ログインの方式に依らず
 * 受け付ける（{@link LocalAccountPolicy#isBreakGlassResetOpen}。シングルサインオンの方式では、{@code /activate} はこの目的のコードだけを
 * 受け付ける。利用者の決定 2026-12-08）。緊急の口座のログインの入口を閉じた構成（本番には無い）だけは受け付けない。</p>
 *
 * <p>lock の順は「対象の利用者行 → 申請の行 → 設定コードの行」（設定コードの使用・解除の「利用者行 → コードの行」と同じ向き）。</p>
 */
@Service
public class BreakGlassAccountResetService {

    /** 理由の長さの上限（口座の記録・承認の理由に使う。{@link AdministratorOperationService} と同じ）。 */
    static final int REASON_MAX = 200;
    /** 管理番号の長さの上限（{@code t_break_glass_incident.correlation_id}）。 */
    static final int CORRELATION_MAX = 100;
    static final String REQUESTED_AUDIT = "BREAK_GLASS_ACCOUNT_RESET_REQUESTED";
    static final String APPROVED_AUDIT = "BREAK_GLASS_ACCOUNT_RESET_APPROVED";

    private final BreakGlassIncidentMapper incidentMapper;
    private final SysUserMapper sysUserMapper;
    private final AuditLogMapper auditLogMapper;
    private final UserActivationService activationService;
    private final LocalAccountPolicy localAccountPolicy;
    private final MfaService mfaService;
    private final SensitiveActorPolicy sensitiveActorPolicy;
    private final OidcSecurityProperties properties;
    private final Clock clock;

    public BreakGlassAccountResetService(BreakGlassIncidentMapper incidentMapper, SysUserMapper sysUserMapper,
                                         AuditLogMapper auditLogMapper, UserActivationService activationService,
                                         LocalAccountPolicy localAccountPolicy, MfaService mfaService,
                                         SensitiveActorPolicy sensitiveActorPolicy, OidcSecurityProperties properties, Clock clock) {
        this.incidentMapper = incidentMapper;
        this.sysUserMapper = sysUserMapper;
        this.auditLogMapper = auditLogMapper;
        this.activationService = activationService;
        this.localAccountPolicy = localAccountPolicy;
        this.mfaService = mfaService;
        this.sensitiveActorPolicy = sensitiveActorPolicy;
        this.properties = properties;
        this.clock = clock;
    }

    /** 登録し直せる緊急の口座。 */
    public record Target(Long userId, String username, String name, boolean enrolled) {
    }

    /**
     * @param available この構成で登録し直しを受け付けるか（{@link LocalAccountPolicy#isBreakGlassResetOpen}）
     * @param accounts  対象にできる緊急の口座（有効な管理者で、設定の緊急の口座の名前の行）
     */
    public record Targets(boolean available, List<Target> accounts) {
    }

    /** 承認の前に読む申請（lock しない。承認の中で lock して読み直す）。 */
    public record Pending(Long incidentId, Long targetUserId, String reason) {
    }

    public Targets targets(Long actorId) {
        requireAdmin(actorId);
        boolean available = localAccountPolicy.isBreakGlassResetOpen();
        List<Target> accounts = new ArrayList<>();
        if (properties.getBreakGlassUsernames() != null) {
            for (String username : properties.getBreakGlassUsernames()) {
                if (!StringUtils.hasText(username)) {
                    continue;
                }
                SysUser user = sysUserMapper.selectByUsernameAndTenant(username.trim(), tenantId());
                if (user != null && isBreakGlassAdministrator(user)) {
                    accounts.add(new Target(user.getId(), user.getUsername(), user.getRealName(), mfaService.isConfigured(user.getId())));
                }
            }
        }
        return new Targets(available, accounts);
    }

    /** 申請する（承認の前は何も変えない。設定コードも出さない）。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public BreakGlassIncident request(Long actorId, Long targetUserId, String reason, String correlationId) {
        requireAdmin(actorId);
        requireAvailable();
        String trimmedReason = reason == null ? null : reason.trim();
        String trimmedCorrelation = correlationId == null ? null : correlationId.trim();
        if (targetUserId == null || !StringUtils.hasText(trimmedReason) || trimmedReason.length() > REASON_MAX
                || !StringUtils.hasText(trimmedCorrelation) || trimmedCorrelation.length() > CORRELATION_MAX) {
            throw BusinessException.of(400, "error.breakGlassReset.invalidRequest");
        }
        // 同じ口座の申請・承認・設定コードの使用と直列にする（承認待ちの申請を1つにする）
        requireTarget(lockTarget(targetUserId));
        if (actorId.equals(targetUserId)) {
            throw BusinessException.of(403, "error.breakGlassReset.selfNotAllowed");
        }
        sensitiveActorPolicy.requireSettled(actorId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (incidentMapper.selectOpenAccountResetForUpdate(tenantId(), accountResetKeyPrefix(targetUserId), now) != null) {
            throw BusinessException.of(409, "error.breakGlassReset.pending");
        }
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setTenantId(tenantId());
        incident.setIncidentKey(BreakGlassIncidentKind.accountResetKey(targetUserId));
        incident.setStatus("PENDING");
        incident.setReason(trimmedReason);
        // login を許す行にしない（有効な incident の照会・承認は、IdP の障害の確認と ACTIVE を条件にする）
        incident.setIdpOutageConfirmed(0);
        incident.setCorrelationId(trimmedCorrelation);
        incident.setAllowedActions("");
        incident.setRequestedBy(actorId);
        incident.setEnabledUntil(now.plus(UserActivationPurpose.BREAK_GLASS_RESET.lifetime()));
        if (incidentMapper.insert(incident) != 1) {
            throw BusinessException.of("error.breakGlass.saveFailed");
        }
        auditRequired(actorId, incident, REQUESTED_AUDIT, 201);
        return incident;
    }

    /** 承認の前に、申請の対象と理由を読む（承認の口座の記録と通知の対象を決めるため）。 */
    public Pending pending(Long incidentId) {
        BreakGlassIncident incident = incidentId == null ? null : incidentMapper.selectByIdAndTenant(tenantId(), incidentId);
        Long target = incident == null ? null : BreakGlassIncidentKind.accountResetTarget(incident.getIncidentKey());
        if (target == null) {
            throw BusinessException.of(409, "error.breakGlassReset.notApprovable");
        }
        return new Pending(incidentId, target, incident.getReason());
    }

    /**
     * 承認し、緊急の口座用の設定コードを発行する（申請の行は閉じる）。{@link AdministratorOperationService#run} の transaction の中で呼ぶ。
     *
     * @param expectedTargetUserId {@link #pending} で読んだ対象（lock の後に読み直した申請と違えば拒む）
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public UserActivationService.Issued approve(Long actorId, String actorName, Long incidentId, Long expectedTargetUserId) {
        requireAdmin(actorId);
        requireAvailable();
        lockTarget(expectedTargetUserId);
        BreakGlassIncident incident = incidentMapper.selectByIdForUpdate(tenantId(), incidentId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (incident == null || BreakGlassIncidentKind.of(incident.getIncidentKey()) != BreakGlassIncidentKind.ACCOUNT_RESET
                || expectedTargetUserId == null
                || !expectedTargetUserId.equals(BreakGlassIncidentKind.accountResetTarget(incident.getIncidentKey()))
                || !"PENDING".equals(incident.getStatus())
                || incident.getEnabledUntil() == null || !incident.getEnabledUntil().isAfter(now)) {
            throw BusinessException.of(409, "error.breakGlassReset.notApprovable");
        }
        // 起票者と別の管理者1名（緊急の手続の承認と同じ）
        if (actorId.equals(incident.getRequestedBy()) || incident.getApprovedBy1() != null) {
            throw BusinessException.of(409, "error.breakGlass.distinctApproverRequired");
        }
        if (actorId.equals(expectedTargetUserId)) {
            throw BusinessException.of(403, "error.breakGlassReset.selfNotAllowed");
        }
        // 申請した管理者が今も有効な管理者か（申請の後に無効化・ロールの変更・削除された管理者の申請を、承認者1名だけで通さない。
        // 独立 review P3-6）。申請は閉じない（この例外で transaction は戻る）。一覧の「取り下げる」か期限で終える
        if (!isActiveAdministrator(incident.getRequestedBy())) {
            throw BusinessException.of(409, "error.breakGlassReset.requesterInactive");
        }
        sensitiveActorPolicy.requireSettled(actorId, incident.getRequestedBy());
        // 対象が今も緊急の口座（有効な管理者）かは、発行が利用者行の lock の下で確かめる
        UserActivationService.Issued issued = activationService.issueBreakGlassReset(actorId, actorName, expectedTargetUserId);
        incident.setApprovedBy1(actorId);
        incident.setApprovedAt1(now);
        incident.setStatus("CLOSED");
        incident.setClosedBy(actorId);
        incident.setClosedAt(now);
        if (incidentMapper.updateById(incident) != 1) {
            throw BusinessException.of("error.breakGlass.saveFailed");
        }
        auditRequired(actorId, incident, APPROVED_AUDIT, 200);
        return issued;
    }

    private void requireAvailable() {
        if (!localAccountPolicy.isBreakGlassResetOpen()) {
            throw BusinessException.of(409, "error.breakGlassReset.unavailable");
        }
    }

    private SysUser lockTarget(Long targetUserId) {
        SysUser user = targetUserId == null ? null : sysUserMapper.selectByIdForUpdate(targetUserId);
        return user != null && tenantId().equals(user.getTenantId()) ? user : null;
    }

    private void requireTarget(SysUser user) {
        if (user == null) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        if (!isBreakGlassAdministrator(user)) {
            throw BusinessException.of(409, "error.breakGlassReset.notTarget");
        }
    }

    private boolean isBreakGlassAdministrator(SysUser user) {
        return tenantId().equals(user.getTenantId()) && localAccountPolicy.isBreakGlassResettable(user);
    }

    private void requireAdmin(Long actorId) {
        if (!isActiveAdministrator(actorId)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    /** この tenant の、有効な（削除されていない）管理者か。 */
    private boolean isActiveAdministrator(Long userId) {
        SysUser user = userId == null ? null : sysUserMapper.selectByIdAndTenant(userId, tenantId());
        return user != null && StatusConstants.ROLE_ADMIN.equals(user.getRole()) && Integer.valueOf(1).equals(user.getStatus());
    }

    private static String accountResetKeyPrefix(Long targetUserId) {
        return BreakGlassIncidentKind.ACCOUNT_RESET_PREFIX + targetUserId + ":";
    }

    private void auditRequired(Long actorId, BreakGlassIncident incident, String code, int status) {
        AuditLog audit = new AuditLog();
        audit.setUsername("user:" + actorId);
        audit.setMethod("SECURITY");
        audit.setUri("/api/security/break-glass/account-resets/" + incident.getId());
        audit.setStatus(status);
        audit.setApplicationCode(code);
        audit.setSuccessFlag(true);
        audit.setReferenceType("SYS_USER");
        audit.setReferenceId(BreakGlassIncidentKind.accountResetTarget(incident.getIncidentKey()));
        audit.setCreatedAt(LocalDateTime.now(clock));
        if (auditLogMapper.insert(audit) != 1) {
            throw BusinessException.of("error.breakGlass.auditFailed");
        }
    }

    /** 要求の tenant（{@code BreakGlassServiceImpl} と同じ。設定の tenant と違えば拒む）。 */
    private String tenantId() {
        String contextTenant = AccountingTenantContextHolder.requireTenantContext();
        if (!StringUtils.hasText(contextTenant) || StringUtils.hasText(properties.getTenantId())
                && !contextTenant.equals(properties.getTenantId().trim())) {
            throw BusinessException.of(403, "error.tenant.contextMismatch");
        }
        return contextTenant;
    }
}
