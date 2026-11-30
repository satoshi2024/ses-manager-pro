package com.ses.service.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 管理者が利用者の口座を変える操作の共通の規則（ENT-AUTH-E D1）。
 *
 * <ul>
 *   <li>対象が管理者（または管理者になる）の操作: 15分以内の認証アプリの確認（OIDC の session は IdP の保証）と理由を求め、本人と有効な
 *       管理者全員へ通知する。</li>
 *   <li>全ての操作: 誰が・いつ・何を・なぜを、変更と同じ transaction で記録し（{@code t_account_security_event}）、必須の監査を残す。</li>
 *   <li>対象が管理者でない操作も、操作の間に対象が管理者になったら成立させない（{@link #runOrdinary}）。</li>
 *   <li>本番初回の bootstrap の session（完了の前だけ。完了の後の再開は免除しない）は、確認と理由を免除する（期限付き・送信元の制限の下で、短い間に全ての管理者を作る手順を止めない
 *       ため。記録には bootstrap の印を付け、冷却の対象にしない）。パスワードだけで入る構成（dev・試験の既定）の local の session も、
 *       確かめる第二要素が無いため免除する（本番には無い）。</li>
 * </ul>
 */
@Service
public class AdministratorOperationService {

    private static final int REASON_MAX = 200;

    private final SysUserMapper sysUserMapper;
    private final AccountSecurityEventMapper eventMapper;
    private final StepUpService stepUpService;
    private final SecondFactorAccess secondFactorAccess;
    private final AuditLogService auditLogService;
    private final SecurityNotifier securityNotifier;
    private final OidcSecurityProperties oidcProperties;
    private final ObjectMapper objectMapper;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    public AdministratorOperationService(SysUserMapper sysUserMapper, AccountSecurityEventMapper eventMapper,
                                         StepUpService stepUpService, SecondFactorAccess secondFactorAccess,
                                         AuditLogService auditLogService, SecurityNotifier securityNotifier,
                                         OidcSecurityProperties oidcProperties, ObjectMapper objectMapper,
                                         PlatformTransactionManager transactionManager, Clock clock) {
        this.sysUserMapper = sysUserMapper;
        this.eventMapper = eventMapper;
        this.stepUpService = stepUpService;
        this.secondFactorAccess = secondFactorAccess;
        this.auditLogService = auditLogService;
        this.securityNotifier = securityNotifier;
        this.oidcProperties = oidcProperties;
        this.objectMapper = objectMapper;
        this.transactionManager = transactionManager;
        this.clock = clock;
    }

    /** 本番初回の bootstrap。未配線（単体の生成）なら、初回として扱う session は無い。 */
    private ProductionBootstrapMode bootstrapMode;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBootstrapMode(ProductionBootstrapMode bootstrapMode) {
        this.bootstrapMode = bootstrapMode;
    }

    /** 対象の利用者が管理者か（別 tenant・削除済みは管理者でない）。 */
    public boolean isAdministrator(Long userId) {
        SysUser user = userId == null ? null : sysUserMapper.selectByIdAndTenant(userId, tenantId());
        return user != null && StatusConstants.ROLE_ADMIN.equals(user.getRole());
    }

    /**
     * 記録する操作。対象が管理者なら、確認と理由を求める。
     *
     * @param change 変更（同じ transaction で記録・監査・通知の予約を行う）
     */
    public <T> T run(AccountSecurityEventType event, Long targetUserId, boolean administratorTarget, String reason,
                     Authentication authentication, HttpServletRequest request, Supplier<T> change) {
        return run(event, targetUserId, administratorTarget, reason, authentication, request, change,
                result -> !Boolean.FALSE.equals(result));
    }

    /**
     * 記録する操作。
     *
     * @param changed 変更があったか（無ければ、記録・監査・通知を残さない）
     */
    public <T> T run(AccountSecurityEventType event, Long targetUserId, boolean administratorTarget, String reason,
                     Authentication authentication, HttpServletRequest request, Supplier<T> change, Predicate<T> changed) {
        boolean bootstrap = isInitialBootstrap(authentication, request);
        String trimmed = requireAllowed(administratorTarget, reason, bootstrap, authentication, request);
        Long operatorId = AuthenticationSubjects.userId(authentication);
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template.execute(status -> {
            T result = change.get();
            // 操作の間に対象が管理者になったら、確認と理由を求めていない変更を成立させない（変更が利用者行を lock している）
            if (!administratorTarget && event != AccountSecurityEventType.ACTIVATION_REVOKED && isAdministrator(targetUserId)) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            if (!changed.test(result)) {
                // 変えるものが無かった（取り消すコードが無い・既に承認済みの外部 ID 等）。記録と通知を残さない
                return result;
            }
            record(event, targetUserId, operatorId, authentication.getName(), trimmed, bootstrap, administratorTarget);
            return result;
        });
    }

    /** 記録しない操作（対象が管理者でない作成・更新・有効化・権限 group）。操作の間に対象が管理者になったら成立させない。 */
    public <T> T runOrdinary(Long targetUserId, Supplier<T> change) {
        return runOrdinary(targetUserId, false, change);
    }

    /**
     * 記録しない操作。対象が管理者でも、資格情報・role に触れない更新（氏名等）はここを通す。
     *
     * @param administrator 操作の前に対象が管理者だったか。操作の間に変わったら（昇格・降格と並んだら）成立させない
     */
    public <T> T runOrdinary(Long targetUserId, boolean administrator, Supplier<T> change) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template.execute(status -> {
            T result = change.get();
            if (isAdministrator(targetUserId) != administrator) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            return result;
        });
    }

    /** 特定の利用者に結び付かない操作（送信元の合計の停止の解除）。確認と理由を求め、変更と同じ transaction の必須監査に残す。 */
    public <T> T runUnbound(String auditCode, String reason, Authentication authentication, HttpServletRequest request,
                            Supplier<T> change) {
        String trimmed = requireAllowed(true, reason, isInitialBootstrap(authentication, request), authentication, request);
        return new TransactionTemplate(transactionManager).execute(status -> {
            T result = change.get();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", trimmed);
            auditLogService.recordDomainEventRequired(AccountSecurityAudit.entry(auditCode, null,
                    AuthenticationSubjects.userId(authentication), authentication.getName(), json(detail), clock));
            return result;
        });
    }

    /** 本番初回の bootstrap の本人の session か（完了した bootstrap の再開は含まない）。 */
    public boolean isInitialBootstrap(Authentication authentication, HttpServletRequest request) {
        return bootstrapMode != null && bootstrapMode.getReopenTicket() == null
                && ProductionBootstrapMode.isBootstrapSessionOf(request.getSession(false), authentication);
    }

    /** 管理者の作成（role の付与）。対象の id は変更の後に決まる。 */
    public Long runForNewAdministrator(String reason, Authentication authentication, HttpServletRequest request,
                                       Supplier<Long> creation) {
        boolean bootstrap = isInitialBootstrap(authentication, request);
        String trimmed = requireAllowed(true, reason, bootstrap, authentication, request);
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template.execute(status -> {
            Long created = creation.get();
            record(AccountSecurityEventType.ROLE_CHANGED, created, AuthenticationSubjects.userId(authentication),
                    authentication.getName(), trimmed, bootstrap, true);
            return created;
        });
    }

    /** @return 前後の空白を除いた理由 */
    private String requireAllowed(boolean administratorTarget, String reason, boolean bootstrap, Authentication authentication,
                                  HttpServletRequest request) {
        String trimmed = reason == null ? null : reason.trim();
        if (trimmed != null && trimmed.length() > REASON_MAX) {
            throw BusinessException.of(400, "securitySettings.reset.reasonTooLong");
        }
        if (administratorTarget && !bootstrap && canBeConfirmed(authentication)) {
            stepUpService.requireRecentTotp(authentication, request);
            if (!StringUtils.hasText(trimmed)) {
                throw new OperationReasonRequiredException();
            }
        }
        return trimmed;
    }

    private void record(AccountSecurityEventType event, Long targetUserId, Long operatorId, String operatorName, String reason,
                        boolean bootstrap, boolean administratorTarget) {
        LocalDateTime now = LocalDateTime.now(clock);
        eventMapper.insert(tenantId(), targetUserId, event.name(), operatorId, StringUtils.hasText(reason) ? reason : null,
                bootstrap ? 1 : 0, now);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("event", event.name());
        detail.put("administrator", administratorTarget);
        detail.put("reason", reason);
        auditLogService.recordDomainEventRequired(AccountSecurityAudit.entry("ACCOUNT_" + event.name(), targetUserId, operatorId,
                operatorName, json(detail), clock));
        if (administratorTarget) {
            securityNotifier.administratorAccountChanged(targetUserId, event, now);
        } else if (event == AccountSecurityEventType.LOGIN_STOP_RELEASED) {
            securityNotifier.loginStopReleased(targetUserId, now);
        }
    }

    private String json(Map<String, Object> detail) {
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("監査の内容を作れません", e);
        }
    }

    /** 直前の確認を求められる主体か（OIDC か、第二要素が必須の local の session）。 */
    private boolean canBeConfirmed(Authentication authentication) {
        return AuthenticationSubjects.isFederated(authentication)
                || secondFactorAccess.requirementFor(authentication).required();
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
