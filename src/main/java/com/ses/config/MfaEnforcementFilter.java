package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.common.util.SecurityInfrastructureUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** break-glassのMFA検証完了まで通常画面/APIへの到達を止める。 */
@Component
public class MfaEnforcementFilter extends OncePerRequestFilter {

    public static final String MFA_PENDING_ATTRIBUTE = "SES_MFA_PENDING";
    public static final String MFA_VERIFIED_ATTRIBUTE = "SES_MFA_VERIFIED";

    /**
     * MFAを検証した本人（{@code sys_user.id}）。検証済みの印を認証主体へ結び付け、同じブラウザで別の主体が
     * loginした場合に引き継がせない（review P3-a）。TOTPの再登録・本人のMFA resetの許可・bootstrap session・修理権限
     * （{@code RepairAuthorityResolverImpl}）は {@link #isVerifiedFor(HttpSession, Long)} で判定する。
     */
    public static final String MFA_VERIFIED_USER_ATTRIBUTE = "SES_MFA_VERIFIED_USER_ID";

    /** sessionのMFA検証済みの印が、指定の {@code sys_user.id} について立てられたものか。 */
    public static boolean isVerifiedFor(HttpSession session, Long userId) {
        return session != null && userId != null
                && Boolean.TRUE.equals(session.getAttribute(MFA_VERIFIED_ATTRIBUTE))
                && userId.equals(session.getAttribute(MFA_VERIFIED_USER_ATTRIBUTE));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        HttpSession session = request.getSession(false);
        boolean pending = session != null && Boolean.TRUE.equals(session.getAttribute(MFA_PENDING_ATTRIBUTE));
        boolean verified = session != null && Boolean.TRUE.equals(session.getAttribute(MFA_VERIFIED_ATTRIBUTE));
        if (authentication != null && authentication.isAuthenticated() && pending && !verified
                && !isMfaEndpoint(request)) {
            if (RequestPaths.isApiPath(request)) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":403,\"message\":\"MFA認証が必要です\",\"data\":null}");
            } else {
                response.sendRedirect(request.getContextPath() + "/mfa/challenge");
            }
            return;
        }
        filterChain.doFilter(request, response);
    }

    /**
     * MFA未完了でも通す入口（allow-list）。{@code X-Forwarded-Prefix: /mfa} 等の前置で {@code /mfa/api/...} と
     * 誤一致させないよう、アプリ内pathで判定する（FWD-SANITIZE PRE-P1-1）。
     */
    private boolean isMfaEndpoint(HttpServletRequest request) {
        String uri = RequestPaths.pathWithinApplication(request);
        boolean mfaFlowEndpoint = uri.equals("/api/security/mfa/status")
                || uri.equals("/api/security/mfa/setup")
                || uri.equals("/api/security/mfa/enable")
                || uri.equals("/api/security/mfa/verify");
        return uri.equals("/logout") || uri.startsWith("/mfa/") || mfaFlowEndpoint
                || SecurityInfrastructureUtils.isStaticResource(request)
                || SecurityInfrastructureUtils.isErrorDispatch(request);
    }
}
