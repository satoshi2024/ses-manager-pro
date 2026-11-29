package com.ses.config;

import com.ses.common.exception.BusinessException;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAlreadyCompletedException;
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
import org.springframework.web.util.WebUtils;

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
 *   <li>証拠を置いてから、第二要素の前の印を消す（この順なら、どの瞬間に読んでも「必須なのに証拠も期限も無い」状態にならない）。
 *       同じ session で後から別の login が行われていれば（印が、始めに読んだものでなければ）、証拠を置かず、後の login の印も消さない。</li>
 * </ol>
 * 途中で失敗したら session ごと破棄する（{@link LoginSuccessHandler} と同じ。確認済みの code は使われたままになり、login からやり直す）。
 * 並んだ別の確認が先に成立した時と、後の login に置き換わった時は、その要求だけを断り、session は壊さない（ENT-AUTH-D2 P3-2・P3-15）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecondFactorLoginService {

    /** 第二要素の完了の途中で失敗した session を取り消した理由（{@code t_user_session.revoke_reason}）。 */
    static final String SECOND_FACTOR_ABORTED = "SECOND_FACTOR_ABORTED";

    /** 確認の途中で、同じ session の後の login に置き換わった login の行を取り消した理由。 */
    static final String SECOND_FACTOR_SUPERSEDED = "SECOND_FACTOR_SUPERSEDED";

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
        Attempt attempt;
        try {
            attempt = Attempt.read(session, principal, () -> persistentSessionService.captureCurrent(request, authentication,
                    SECOND_FACTOR_SUPERSEDED));
        } catch (IllegalStateException invalidated) {
            throw loginExpired();
        }
        try {
            completeLogin(request, authentication, principal, session, method, attempt);
        } catch (SecondFactorAlreadyCompletedException e) {
            throw BusinessException.of(409, "error.mfa.alreadyCompleted");
        } catch (SupersededLoginException e) {
            abandon(attempt);
            throw loginExpired();
        } catch (StaleLoginCredentialException e) {
            if (attempt.isSuperseded(session, principal)) {
                abandon(attempt);
                throw loginExpired();
            }
            discard(request, response, authentication, session);
            throw loginExpired();
        } catch (RuntimeException | Error e) {
            discard(request, response, authentication, session);
            throw e;
        }
    }

    private void completeLogin(HttpServletRequest request, Authentication authentication, LoginUser principal,
                               HttpSession session, MfaEvidenceMethod method, Attempt attempt) {
        Long userId = principal.getSysUser().getId();
        SecondFactorPending pending = attempt.pending();
        MfaSessionEvidence existing = attempt.evidence();
        Instant now = Instant.now(clock);
        if (pending == null && existing == null && requirementPolicy.requirementFor(authentication).required()
                || pending != null && pending.isExpired(now)) {
            throw new StaleLoginCredentialException();
        }
        request.changeSessionId();
        if (pending != null) {
            persistentSessionService.completeSecondFactor(authentication, attempt.sessionHash());
            accountLockService.onLoginSuccess(authentication.getName());
            principal.getSysUser().setFailedCount(0);
            principal.getSysUser().setLockedUntil(null);
        }
        MfaSessionEvidence evidence = nextEvidence(existing, new MfaSessionEvidence(userId, principal.getTenantId(), method, now));
        synchronized (WebUtils.getSessionMutex(session)) {
            // 照合から印の消去までを1つにまとめる（照合の後に置かれた後の login の印を消さない）
            if (attempt.isSuperseded(session, principal)) {
                throw new SupersededLoginException();
            }
            session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence);
            session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE, Boolean.TRUE);
            session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE, userId);
            session.removeAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE);
            if (pending != null) {
                session.removeAttribute(SecondFactorPending.SESSION_ATTRIBUTE);
            }
        }
        // 緊急の口座と bootstrap は専用の必須監査（BREAK_GLASS_*・BOOTSTRAP_*）で残すため、一般の主体だけを login の成功として残す
        if (pending != null && auditLogService != null && !ProductionBootstrapMode.isBootstrapSession(session)
                && session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null) {
            auditLogService.record(authentication.getName(), "AUTH", "/login", 200, "LOGIN_SUCCESS", true);
        }
    }

    /**
     * 済んだ session の証拠。強さを下げず（回復コードでは置き換えない）、回復コードで入った session はその session の間ずっと「回復コードで
     * 入った」ままで、時刻も login の時のまま延ばさない（登録し直しの15分を、確認のやり直しで延ばさせない。ENT-AUTH-D2 P3-6）。
     */
    private static MfaSessionEvidence nextEvidence(MfaSessionEvidence existing, MfaSessionEvidence proved) {
        return existing != null && (existing.method() == MfaEvidenceMethod.RECOVERY_CODE
                || proved.method() == MfaEvidenceMethod.RECOVERY_CODE) ? existing : proved;
    }

    /** 後の login に置き換わった確認の後始末（login の行だけを取り消す。session は後の login のもの）。 */
    private void abandon(Attempt attempt) {
        SecurityContextHolder.clearContext();
        try {
            persistentSessionService.revokeCaptured(attempt.row());
        } catch (RuntimeException e) {
            log.warn("[login] 置き換わったloginの永続sessionを取り消せません", e);
        }
    }

    /** 確認を始めた時に読んだ、この login のもの（以後 session から読み直さない）。 */
    private record Attempt(PersistentSessionService.CapturedRevocation row, String sessionHash, SecondFactorPending pending,
                           MfaSessionEvidence evidence) {

        static Attempt read(HttpSession session, LoginUser principal,
                            java.util.function.Supplier<PersistentSessionService.CapturedRevocation> row) {
            Long userId = principal.getSysUser().getId();
            // 行の handle を印より先に読む。login は「印を消す → 印を置く → handle を替える」の順なので、読んだ印と handle は同じ login のもの
            PersistentSessionService.CapturedRevocation captured = row.get();
            String hash = (String) session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE);
            return new Attempt(captured, hash, SecondFactorPending.of(session, userId),
                    MfaSessionEvidence.of(session, userId, principal.getTenantId()));
        }

        /** 同じ session で、この確認の後に別の login が行われた（印が、読んだものでない）か。 */
        boolean isSuperseded(HttpSession session, LoginUser principal) {
            try {
                Object mark = session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE);
                if (pending != null) {
                    return !pending.equals(mark);
                }
                return mark != null || evidence != null && MfaSessionEvidence.of(session, principal.getSysUser().getId(),
                        principal.getTenantId()) == null;
            } catch (IllegalStateException invalidated) {
                return true;
            }
        }
    }

    /** 確認の途中で、同じ session の後の login に置き換わった。 */
    private static final class SupersededLoginException extends RuntimeException {
        private static final long serialVersionUID = 1L;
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
