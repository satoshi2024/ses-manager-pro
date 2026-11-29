package com.ses.config;

import com.ses.common.exception.BusinessException;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.StaleLoginCredentialException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

/**
 * 第二要素の確認が済んだ後の処理（ENT-AUTH-D A4・A5）。第一要素だけの login を成立させ、本人の証拠を session に置く。
 *
 * <ol>
 *   <li>session ID を替える（第二要素の前の ID を知る者に、済んだ後の session を使わせない）。永続 session の行との対応
 *       （{@code SESSION_HASH_ATTRIBUTE}）は ID と独立の handle なので変えない。</li>
 *   <li>第一要素だけの login なら、永続 session の行を「第二要素まで済んだ」にし（失効・期限切れなら成立させない）、同時 session の上限に
 *       数え、失敗回数・lock を消す。</li>
 *   <li>証拠を置いてから、第二要素の前の印を消す（この順なら、どの瞬間に読んでも「必須なのに証拠も期限も無い」状態にならない）。</li>
 * </ol>
 * 途中で失敗したら session ごと破棄する（{@link LoginSuccessHandler} と同じ。確認済みの code は使われたままになり、login からやり直す）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecondFactorLoginService {

    /** 第二要素の完了の途中で失敗した session を取り消した理由（{@code t_user_session.revoke_reason}）。 */
    static final String SECOND_FACTOR_ABORTED = "SECOND_FACTOR_ABORTED";

    private static final SecurityContextRepository SECURITY_CONTEXT_REPOSITORY = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());

    private final PersistentSessionService persistentSessionService;
    private final AccountLockService accountLockService;
    private final MfaRequirementPolicy requirementPolicy;
    private final Clock clock;

    /** loginの成功の監査。未配線の場合もloginの処理は継続する（LoginSuccessHandlerと同じ）。 */
    private com.ses.service.AuditLogService auditLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditLogService(com.ses.service.AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * @throws BusinessException 401 第一要素の login が既に使えない（失効・期限切れ・本人でない）場合
     */
    public void complete(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                         MfaEvidenceMethod method) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        HttpSession session = request.getSession(false);
        if (principal == null || session == null) {
            throw loginExpired();
        }
        try {
            completeLogin(request, authentication, principal, session, method);
        } catch (StaleLoginCredentialException e) {
            discard(request, response, authentication, session);
            throw loginExpired();
        } catch (RuntimeException | Error e) {
            discard(request, response, authentication, session);
            throw e;
        }
    }

    private void completeLogin(HttpServletRequest request, Authentication authentication, LoginUser principal,
                               HttpSession session, MfaEvidenceMethod method) {
        Long userId = principal.getSysUser().getId();
        SecondFactorPending pending = SecondFactorPending.of(session, userId);
        MfaSessionEvidence existing = MfaSessionEvidence.of(session, userId, principal.getTenantId());
        Instant now = Instant.now(clock);
        if (pending == null && existing == null && requirementPolicy.requirementFor(authentication).required()
                || pending != null && pending.isExpired(now)) {
            throw new StaleLoginCredentialException();
        }
        request.changeSessionId();
        if (pending != null) {
            persistentSessionService.completeSecondFactor(request, authentication);
            accountLockService.onLoginSuccess(authentication.getName());
            principal.getSysUser().setFailedCount(0);
            principal.getSysUser().setLockedUntil(null);
        }
        // 回復コードで入った session は、その session の間ずっと「回復コードで入った」ままにする（権限の高い操作に使わせない）。
        MfaEvidenceMethod effective = existing != null && existing.method() == MfaEvidenceMethod.RECOVERY_CODE
                ? MfaEvidenceMethod.RECOVERY_CODE : method;
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(userId, principal.getTenantId(), effective, now));
        session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE, userId);
        session.removeAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE);
        session.removeAttribute(SecondFactorPending.SESSION_ATTRIBUTE);
        // 緊急の口座と bootstrap は専用の必須監査（BREAK_GLASS_*・BOOTSTRAP_*）で残すため、一般の主体だけを login の成功として残す
        if (pending != null && auditLogService != null && !ProductionBootstrapMode.isBootstrapSession(session)
                && session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null) {
            auditLogService.record(authentication.getName(), "AUTH", "/login", 200, "LOGIN_SUCCESS", true);
        }
    }

    private void discard(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                         HttpSession session) {
        SecurityContext empty = SecurityContextHolder.createEmptyContext();
        SecurityContextHolder.clearContext();
        try {
            SECURITY_CONTEXT_REPOSITORY.saveContext(empty, request, response);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させない第二要素の認証を消せません（sessionは破棄します）", e);
        }
        try {
            persistentSessionService.revokeCurrent(request, authentication, SECOND_FACTOR_ABORTED);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させない第二要素の永続sessionを取り消せません（cookieのsessionは破棄します）", e);
        } finally {
            try {
                session.invalidate();
            } catch (RuntimeException alreadyInvalidated) {
                log.debug("[login] sessionは既に破棄されています", alreadyInvalidated);
            }
        }
    }

    private static BusinessException loginExpired() {
        return BusinessException.of(401, "error.mfa.loginExpired");
    }
}
