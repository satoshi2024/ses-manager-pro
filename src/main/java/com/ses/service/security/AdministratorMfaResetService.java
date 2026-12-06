package com.ses.service.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorConditionCheck.Condition;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.MfaResetImpactResponse;
import com.ses.entity.AuditLog;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 管理者による、利用者の認証アプリの登録の解除（ENT-AUTH-D D4）。理由を必須監査に残し、本人と有効な管理者全員へ通知する。
 *
 * <p>解除してよいかの条件は従来の API のまま（管理者だけ・自分の解除はこの session での確認が要る）。対象が管理者の時の確認・理由・記録・冷却は
 * 呼出元の {@link AdministratorOperationService} が行う。解除で緊急の口座の登録が起動の条件を割る時は、残る件数の再入力を求め、最後の1つは
 * 通さない（ENT-AUTH-E D3）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdministratorMfaResetService {

    /** 永続 session の失効の理由と、監査の application_code。 */
    public static final String RESET_BY_ADMINISTRATOR = "MFA_RESET_BY_ADMIN";
    private static final String AUDIT_METHOD = "SECURITY";
    private static final String AUDIT_URI = "/api/security/mfa/reset";

    private final MfaService mfaService;
    private final SysUserMapper sysUserMapper;
    private final OidcSecurityProperties oidcProperties;
    private final AuditLogService auditLogService;
    private final SecurityNotifier securityNotifier;
    private final ObjectProvider<AdministratorStartupConditions> startupConditions;
    private final ObjectMapper objectMapper;
    private final UserActivationService userActivationService;
    private final LoginThrottle loginThrottle;
    private final Clock clock;

    /** 解除した時の影響（何も変えない）。 */
    public MfaResetImpactResponse impact(Long targetUserId) {
        SysUser target = requireTarget(targetUserId);
        boolean configured = mfaService.isConfigured(targetUserId);
        boolean administrator = StatusConstants.ROLE_ADMIN.equals(target.getRole());
        boolean breakGlass = oidcProperties.isBreakGlassUsername(target.getUsername());
        AdministratorConditionCheck check;
        try {
            check = startupConditions.orderedStream().map(AdministratorStartupConditions::checkAdministratorConditions)
                    .filter(Objects::nonNull).flatMap(List::stream)
                    .filter(candidate -> candidate != null && candidate.condition() == Condition.BREAK_GLASS_ADMINISTRATORS)
                    .findFirst().orElse(null);
        } catch (RuntimeException e) {
            log.warn("[MFA] 起動時検査の条件を照会できません: exceptionClass={}", e.getClass().getName());
            return new MfaResetImpactResponse(targetUserId, configured, administrator, breakGlass, false, 0, 0, 0, false, true);
        }
        if (check == null || !check.evaluated()) {
            return new MfaResetImpactResponse(targetUserId, configured, administrator, breakGlass, false, 0, 0, 0, false, false);
        }
        if (!check.verifiable()) {
            return new MfaResetImpactResponse(targetUserId, configured, administrator, breakGlass, false, 0, 0, 0, false, true);
        }
        boolean counted = configured && administrator && breakGlass && Integer.valueOf(1).equals(target.getStatus());
        int after = counted ? Math.max(0, check.count() - 1) : check.count();
        return new MfaResetImpactResponse(targetUserId, configured, administrator, breakGlass, true, check.count(), after,
                check.required(), after != check.required(), false);
    }

    /** 解除する（監査を書けなければ解除しない）。対象の session は全て失効する。 */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void reset(Long operatorUserId, String operatorUsername, Long targetUserId, String reason) {
        reset(operatorUserId, operatorUsername, targetUserId, reason, null);
    }

    /**
     * 解除する。解除すると緊急の口座の起動条件を割る時は、確かめた「解除した後の数」が一致した時だけ通す。緊急の口座の最後の1つと、条件を
     * 確かめられない時は、確認でも通さない（再起動できなくなり、緊急の入口も無くなる。ENT-AUTH-E D3・B7）。
     *
     * @param confirmedRemaining 管理者が画面で確かめて再入力した「解除した後の数」
     */
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    public void reset(Long operatorUserId, String operatorUsername, Long targetUserId, String reason,
                      Integer confirmedRemaining) {
        if (!StringUtils.hasText(reason)) {
            throw BusinessException.of(400, "securitySettings.reset.reasonRequired");
        }
        SysUser target = requireTarget(targetUserId);
        if (oidcProperties.isBreakGlassUsername(target.getUsername())) {
            lockBreakGlassAccounts();
        } else {
            // 設定コードの使用と直列にする（lock の順は「利用者行 → コードの行」）
            sysUserMapper.selectByIdForUpdate(targetUserId);
        }
        MfaResetImpactResponse impact = impact(targetUserId);
        if (impact.unverifiable()) {
            throw BusinessException.of(409, "error.mfaReset.unverifiable");
        }
        if (impact.evaluated() && impact.after() < impact.before() && impact.blocksStartup()) {
            if (impact.after() == 0) {
                throw BusinessException.of(409, "error.mfaReset.lastBreakGlass");
            }
            if (confirmedRemaining == null || confirmedRemaining != impact.after()) {
                throw BusinessException.of(409, "error.mfaReset.confirmationRequired", impact.after());
            }
        }
        LocalDateTime now = LocalDateTime.now(clock);
        mfaService.reset(targetUserId, RESET_BY_ADMINISTRATOR);
        // 発行済みの設定コードは、登録が無くなると1つで両方の要素を設定できるものに変わる。解除と一緒に全て終える（ENT-AUTH-E2 P2-6）
        userActivationService.revokeAll(operatorUserId, operatorUsername, targetUserId, RESET_BY_ADMINISTRATOR);
        loginThrottle.forgetTrust(targetUserId);
        auditLogService.recordDomainEventRequired(audit(operatorUserId, operatorUsername, target, reason.trim(), now));
        securityNotifier.authenticatorResetByAdministrator(targetUserId, now);
    }

    /**
     * 緊急の口座の行を id の昇順で lock する（管理者の継続性の guard と同じ順）。2つの口座の解除が並んでも、後の解除は先の commit の後の
     * 数で判定する（両方が「あと1つ残る」と見て、緊急の口座が1つも無くならないようにする）。
     */
    private void lockBreakGlassAccounts() {
        oidcProperties.getBreakGlassUsernames().stream().map(sysUserMapper::selectByUsername)
                .filter(user -> user != null && user.getId() != null).map(SysUser::getId).sorted()
                .forEach(sysUserMapper::selectByIdForUpdate);
    }

    private AuditLog audit(Long operatorUserId, String operatorUsername, SysUser target, String reason, LocalDateTime now) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("targetUserId", target.getId());
        detail.put("administrator", StatusConstants.ROLE_ADMIN.equals(target.getRole()));
        detail.put("reason", reason);
        AuditLog entry = new AuditLog();
        entry.setUsername(operatorUsername);
        entry.setMethod(AUDIT_METHOD);
        entry.setUri(AUDIT_URI);
        entry.setStatus(200);
        entry.setApplicationCode(RESET_BY_ADMINISTRATOR);
        entry.setSuccessFlag(true);
        entry.setReferenceType("SYS_USER");
        entry.setReferenceId(target.getId());
        entry.setActorType(ActorType.HUMAN.name());
        entry.setConfirmationSource(ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(operatorUserId);
        entry.setCorrelationId(UUID.randomUUID().toString());
        entry.setCreatedAt(now);
        try {
            entry.setAfterState(objectMapper.writeValueAsString(detail));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("監査の内容を作れません", e);
        }
        return entry;
    }

    private SysUser requireTarget(Long targetUserId) {
        SysUser target = targetUserId == null ? null : sysUserMapper.selectByIdAndTenant(targetUserId, tenantId());
        if (target == null) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        return target;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
