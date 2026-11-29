package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.common.util.SecurityInfrastructureUtils;
import com.ses.service.security.AuthenticationSubjects;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;

/**
 * 認証の後の filter（MFA・初回のパスワード変更・bootstrap）が共有する、session を使えない要求の拒否（ENT-AUTH-D A2）。
 *
 * <p>これらの filter は session の値で判定するため、認証があるのに session が無い要求（認証を読んだ後に logout・失効・再 login で
 * session が破棄された要求）は、判定できないものとして拒む（A3 review N2）。</p>
 */
final class SessionRefusals {

    private SessionRefusals() {
    }

    /** 認証済みで、静的資源でも ERROR dispatch でもない（＝session の値で判定する）要求か。 */
    static boolean isSubjectToSessionChecks(HttpServletRequest request, Authentication authentication) {
        return AuthenticationSubjects.isAuthenticated(authentication)
                && !SecurityInfrastructureUtils.isStaticResource(request)
                && !SecurityInfrastructureUtils.isErrorDispatch(request);
    }

    /**
     * login の画面を開く要求か。印の無い（login の完了の途中の）session の要求は login の画面へ戻すため、その画面自体は開けるようにする
     * （誰でも見られる画面。開けないと redirect を繰り返し、やり直すこともできない）。
     */
    static boolean isLoginPage(HttpServletRequest request) {
        return "GET".equals(request.getMethod()) && "/login".equals(RequestPaths.pathWithinApplication(request));
    }

    /** 401（API）または login 画面への redirect（画面）。session は破棄しない（並行する login の session を壊さない）。 */
    static void unauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        if (RequestPaths.isApiPath(request)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":401,\"message\":\"sessionが失効しています\",\"data\":null}");
        } else {
            response.sendRedirect(request.getContextPath() + "/login?sessionExpired");
        }
    }

    /** session を破棄してから {@link #unauthorized}。 */
    static void invalidateAndRefuse(HttpServletRequest request, HttpServletResponse response, HttpSession session)
            throws IOException {
        try {
            session.invalidate();
        } catch (IllegalStateException alreadyInvalidated) {
            // 並行する logout・失効が先に破棄した
        }
        unauthorized(request, response);
    }
}
