package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.service.security.AuthenticationAssuranceResolver;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
import com.ses.service.security.MfaService;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;

/**
 * 第二要素（TOTP）が必須の主体を、本人の検証済みの証拠があるまで通常の画面・API へ通さない（ENT-AUTH-D A2）。
 *
 * <ul>
 *   <li>判定は「印があれば止める」ではなく「必須の主体（{@link MfaRequirementPolicy}）に、本人の証拠
 *       （{@link AuthenticationAssuranceResolver}）が無ければ止める」。login の完了の途中の瞬間や、印の消えた session でも止まる。</li>
 *   <li>認証があるのに session が無い・判定の途中で破棄された要求は 401（A3 review N2）。</li>
 *   <li>第二要素の前の session は10分で切れる（{@link SecondFactorPending}）。期限の印の無い必須の主体の session は、login の完了の
 *       途中とみなして通さない（session は壊さない）。</li>
 *   <li>初回のパスワードの変更を先に済ませる主体（bootstrap）は、済むまで変更の入口・logout・login の画面だけを通す。</li>
 * </ul>
 * 依存 bean の無い {@code @WebMvcTest} 等の slice では、{@value #MFA_PENDING_ATTRIBUTE} の印がある session だけを止める。
 */
@Component
public class MfaEnforcementFilter extends OncePerRequestFilter {

    /** login の時に立てる「第二要素の前」の印（bootstrap では立てない）。印が無くても必須の主体は止まる。 */
    public static final String MFA_PENDING_ATTRIBUTE = "SES_MFA_PENDING";

    /**
     * 第二要素を確かめた時に立てる互換の印。<b>判定には使わない</b>（判定は {@link com.ses.service.security.MfaSessionEvidence} だけ。
     * {@code MfaEvidenceMarkUsageGuardTest}）。
     */
    public static final String MFA_VERIFIED_ATTRIBUTE = "SES_MFA_VERIFIED";

    /** {@link #MFA_VERIFIED_ATTRIBUTE} を立てた本人（{@code sys_user.id}）。判定には使わない。 */
    public static final String MFA_VERIFIED_USER_ATTRIBUTE = "SES_MFA_VERIFIED_USER_ID";

    private static final String CHALLENGE_PAGE = "/mfa/challenge";
    private static final String SETUP_PAGE = "/mfa/setup";
    private static final String LOGIN_PAGE = "/login";

    private final AuthenticationAssuranceResolver assuranceResolver = new SessionAuthenticationAssuranceResolver();
    private ObjectProvider<MfaRequirementPolicy> requirementPolicy;
    private ObjectProvider<MfaService> mfaService;
    private ObjectProvider<Clock> clock;

    @Autowired
    public void setCollaborators(ObjectProvider<MfaRequirementPolicy> requirementPolicy,
                                 ObjectProvider<MfaService> mfaService, ObjectProvider<Clock> clock) {
        this.requirementPolicy = requirementPolicy;
        this.mfaService = mfaService;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!SessionRefusals.isSubjectToSessionChecks(request, authentication)) {
            filterChain.doFilter(request, response);
            return;
        }
        HttpSession session = request.getSession(false);
        if (session == null) {
            SessionRefusals.unauthorized(request, response);
            return;
        }
        Decision decision;
        try {
            decision = decide(request, authentication, session);
        } catch (IllegalStateException invalidated) {
            SessionRefusals.unauthorized(request, response);
            return;
        }
        switch (decision) {
            case PASS -> filterChain.doFilter(request, response);
            case CHALLENGE -> refuse(request, response, CHALLENGE_PAGE);
            case SETUP -> refuse(request, response, SETUP_PAGE);
            case PASSWORD_CHANGE -> PasswordChangeEnforcementFilter.refuse(request, response);
            case UNBOUND -> refuse(request, response, LOGIN_PAGE + "?sessionExpired");
            case EXPIRED -> SessionRefusals.invalidateAndRefuse(request, response, session);
        }
    }

    private enum Decision {
        PASS,
        /** 検証の画面へ案内する。 */
        CHALLENGE,
        /** 登録の画面へ案内する。 */
        SETUP,
        /** 先に済ませる初回のパスワードの変更へ案内する。 */
        PASSWORD_CHANGE,
        /** 必須の主体なのに、本人の「第二要素の前」の期限が無い（login の完了の途中・別の主体の印）。session は壊さない。 */
        UNBOUND,
        /** 第二要素の前の期限を過ぎた。 */
        EXPIRED
    }

    private Decision decide(HttpServletRequest request, Authentication authentication, HttpSession session) {
        Requirement requirement = requirementFor(authentication);
        boolean pendingMark = Boolean.TRUE.equals(session.getAttribute(MFA_PENDING_ATTRIBUTE));
        if (!requirement.required() && !pendingMark) {
            return Decision.PASS;
        }
        if (assuranceResolver.resolve(authentication, session).localSecondFactorCompleted()) {
            return Decision.PASS;
        }
        if (!requirement.required()) {
            return isSecondFactorEndpoint(request) ? Decision.PASS : Decision.CHALLENGE;
        }
        SecondFactorPending pending = SecondFactorPending.of(session, AuthenticationSubjects.userId(authentication));
        if (pending == null) {
            return SessionRefusals.isLoginPage(request) ? Decision.PASS : Decision.UNBOUND;
        }
        if (pending.isExpired(now())) {
            return Decision.EXPIRED;
        }
        if (requirement == Requirement.AFTER_PASSWORD_CHANGE
                && PasswordChangeEnforcementFilter.isChangeOutstanding(session, authentication)) {
            // パスワードの変更 → 第二要素の順。変更の入口だけを、この filter 自身が通す。次の PasswordChangeEnforcementFilter に任せると、
            // 2つの判定の間に同じ session の変更が済んだ要求が、どちらにも止められない（ENT-AUTH-D2 P3-1）
            return PasswordChangeEnforcementFilter.isChangeEntry(request) || SessionRefusals.isLoginPage(request)
                    ? Decision.PASS : Decision.PASSWORD_CHANGE;
        }
        return isSecondFactorEndpoint(request) ? Decision.PASS
                : isConfigured(authentication) ? Decision.CHALLENGE : Decision.SETUP;
    }

    private Requirement requirementFor(Authentication authentication) {
        MfaRequirementPolicy policy = requirementPolicy == null ? null : requirementPolicy.getIfAvailable();
        return policy == null ? Requirement.NONE : policy.requirementFor(authentication);
    }

    /** 登録済みか（案内する画面を選ぶだけで、通すかどうかには使わない）。 */
    private boolean isConfigured(Authentication authentication) {
        MfaService service = mfaService == null ? null : mfaService.getIfAvailable();
        Long userId = AuthenticationSubjects.userId(authentication);
        try {
            return service != null && userId != null && service.isConfigured(userId);
        } catch (RuntimeException e) {
            logger.warn("第二要素の登録の状態を確認できないため登録の画面へ案内します", e);
            return false;
        }
    }

    private Instant now() {
        Clock available = clock == null ? null : clock.getIfAvailable();
        return Instant.now(available == null ? Clock.systemUTC() : available);
    }

    private static void refuse(HttpServletRequest request, HttpServletResponse response, String page)
            throws IOException {
        if (RequestPaths.isApiPath(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":403,\"message\":\"MFA認証が必要です\",\"data\":null}");
        } else {
            response.sendRedirect(request.getContextPath() + page);
        }
    }

    /**
     * 第二要素の前でも通す入口（完全一致の allow-list。静的資源と ERROR dispatch は呼出元が先に通す）。{@code X-Forwarded-Prefix: /mfa}
     * 等の前置で {@code /mfa/api/...} と誤一致させないよう、アプリ内 path で判定する（FWD-SANITIZE PRE-P1-1）。言語の切替
     * （{@code ?lang=}）は画面の query なので、画面と同じ到達になる。
     */
    static boolean isSecondFactorEndpoint(HttpServletRequest request) {
        String uri = RequestPaths.pathWithinApplication(request);
        String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(java.util.Locale.ROOT);
        return switch (uri) {
            case "/mfa/setup", "/mfa/challenge" -> "GET".equals(method) || "HEAD".equals(method);
            case "/api/security/mfa/status" -> "GET".equals(method);
            case "/api/security/mfa/setup", "/api/security/mfa/enable", "/api/security/mfa/verify" -> "POST".equals(method);
            case "/logout" -> true;
            default -> false;
        };
    }
}
