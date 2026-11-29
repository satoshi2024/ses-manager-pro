package com.ses.config;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.ses.common.util.RequestPaths;
import com.ses.common.util.SecurityInfrastructureUtils;
import com.ses.service.security.AuthenticationSubjects;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;
import org.springframework.web.servlet.LocaleResolver;

import java.io.IOException;
import java.util.Locale;

/**
 * 認証の後の filter（MFA・初回のパスワード変更・bootstrap）が共有する、session を使えない要求の拒否（ENT-AUTH-D A2）。
 *
 * <p>これらの filter は session の値で判定するため、認証があるのに session が無い要求（認証を読んだ後に logout・失効・再 login で
 * session が破棄された要求）は、判定できないものとして拒む（A3 review N2）。</p>
 */
final class SessionRefusals {

    static final String ERROR_CODE_HEADER = "X-SES-Error-Code";

    /** login からやり直す 401 の code（確認コードの誤りの 401 には付かない）。 */
    static final String SESSION_EXPIRED = "SESSION_EXPIRED";

    private SessionRefusals() {
    }

    /** 認証済みで、静的資源でも ERROR dispatch でもない（＝session の値で判定する）要求か。 */
    static boolean isSubjectToSessionChecks(HttpServletRequest request, Authentication authentication) {
        return AuthenticationSubjects.isAuthenticated(authentication)
                && !SecurityInfrastructureUtils.isStaticResource(request)
                && !SecurityInfrastructureUtils.isErrorDispatch(request)
                && !isActivation(request);
    }

    /**
     * 設定コードでの本人の設定か。session の主体を使わず、コードだけで本人を決める（誰でも開ける）ため、この browser に残っている session の
     * 状態では止めない。
     */
    private static boolean isActivation(HttpServletRequest request) {
        String uri = RequestPaths.pathWithinApplication(request);
        return switch (request.getMethod() == null ? "" : request.getMethod()) {
            case "GET", "HEAD" -> "/activate".equals(uri);
            case "POST" -> "/api/auth/activation/inspect".equals(uri) || "/api/auth/activation/authenticator".equals(uri)
                    || "/api/auth/activation/complete".equals(uri);
            default -> false;
        };
    }

    /**
     * login の画面を開く要求か。印の無い（login の完了の途中の）session の要求は login の画面へ戻すため、その画面自体は開けるようにする
     * （誰でも見られる画面。開けないと redirect を繰り返し、やり直すこともできない）。
     */
    static boolean isLoginPage(HttpServletRequest request) {
        return "GET".equals(request.getMethod()) && "/login".equals(RequestPaths.pathWithinApplication(request));
    }

    /**
     * 401（API）または login 画面への redirect（画面）。session は破棄しない（並行する login の session を壊さない）。API の文言は画面と
     * 同じ言語で返し、{@value #ERROR_CODE_HEADER} を付ける（画面の JS が、確認コードの誤りの 401 と区別して login へ戻す）。
     */
    static void unauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        if (RequestPaths.isApiPath(request)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader(ERROR_CODE_HEADER, SESSION_EXPIRED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":401,\"message\":\""
                    + new String(JsonStringEncoder.getInstance().quoteAsString(sessionExpiredMessage(request)))
                    + "\",\"data\":null}");
        } else {
            response.sendRedirect(request.getContextPath() + "/login?sessionExpired");
        }
    }

    /** 画面と同じ locale の文言（filter は DispatcherServlet の前なので、locale を自分で決める）。決められなければ日本語。 */
    private static String sessionExpiredMessage(HttpServletRequest request) {
        try {
            WebApplicationContext context = request.getServletContext() == null ? null
                    : WebApplicationContextUtils.getWebApplicationContext(request.getServletContext());
            if (context != null) {
                LocaleResolver resolver = context.getBeanProvider(LocaleResolver.class).getIfUnique();
                Locale locale = resolver == null ? null : resolver.resolveLocale(request);
                return context.getMessage("login.sessionExpired", null, locale == null ? Locale.JAPANESE : locale);
            }
        } catch (RuntimeException unresolved) {
            // 文言を決められなくても、拒否の応答自体は失敗させない
        }
        return "セッションが失効しました。再度ログインしてください";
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
