package com.ses.config;

import com.ses.service.security.AccountLockService;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;

/**
 * ログイン失敗ハンドラー。
 * 認証情報誤りの場合は失敗回数を加算し、ロック中の場合はロックメッセージへ遷移する。
 */
@Component
@RequiredArgsConstructor
public class LoginFailureHandler extends SimpleUrlAuthenticationFailureHandler {

    private final AccountLockService accountLockService;

    /** 認証失敗イベント監査。失敗したusername以外の認証情報は記録しない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    /** loginの失敗の計数（利用者名・IDを持たない）。sliceで未配線の場合は数えない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.AuthenticationMetrics authenticationMetrics;

    /** 本番初回の期限付きbootstrap mode。bootstrap loginの失敗・期限切れ拒否を区別して監査する。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProductionBootstrapMode productionBootstrapMode;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException, ServletException {
        String username = authenticatedUsername(request.getParameter("username"));
        boolean locked = exception instanceof LockedException;
        if (auditLogService != null) {
            String applicationCode = locked ? "LOGIN_LOCKED" : "LOGIN_FAILURE";
            if (productionBootstrapMode != null && productionBootstrapMode.isRequested()
                    && productionBootstrapMode.isBootstrapUsername(username)) {
                applicationCode = !productionBootstrapMode.isActive() ? "BOOTSTRAP_LOGIN_EXPIRED"
                        : locked ? "BOOTSTRAP_LOGIN_LOCKED" : "BOOTSTRAP_LOGIN_FAILURE";
            }
            auditLogService.record(username, "AUTH", "/login", locked ? 423 : 401, applicationCode, false);
        }
        boolean refused = LocalLoginDisabledException.isCauseOf(exception);
        if (authenticationMetrics != null) {
            // local login を許していない利用者への拒否も、パスワードの誤りと同じ種類で数える。分けると、計数を読める人に利用者名の有無が
            // 分かる（応答の時間を合わせている A2 の対策を、計数の差で素通りさせない。ENT-AUTH-D2 P3-9）
            authenticationMetrics.loginFailed(locked ? com.ses.service.security.AuthenticationMetrics.LoginFailure.LOCKED
                    : com.ses.service.security.AuthenticationMetrics.LoginFailure.BAD_CREDENTIALS);
        }
        String target;
        if (exception instanceof LockedException) {
            target = "/login?locked";
        } else {
            // local login が許されていない利用者への拒否はパスワード照合前なので数えない（D-P3-1）。
            // 遷移先は他の失敗と同じにし、利用者の種別を外から区別させない。
            if (StringUtils.hasText(username) && !refused) {
                accountLockService.onLoginFailure(username);
            }
            target = "/login?error";
        }
        // 遷移先は要求ごとに決める。setDefaultFailureUrl はこの handler（singleton）の field を書き換えるため、同時に失敗した
        // 別の利用者の遷移先（ロックの表示）と混ざる。
        saveException(request, exception);
        getRedirectStrategy().sendRedirect(request, response, target);
    }

    /**
     * 認証に使われた username。Spring Security の {@code UsernamePasswordAuthenticationFilter} は入力値を
     * {@link String#trim()} してから認証するため、失敗の計数・bootstrap の判定・監査も同じ値で行う
     * （DOC-FINAL delta review N-1）。入力値のままだと、先頭に空白やタブを付けた {@code " admin"} で認証は
     * {@code admin} のパスワードを照合する一方、計数は別の名前を探して空振りし（MySQL では先頭の空白に意味がある）、
     * lock されずに推測を続けられた。bootstrap の失敗も {@code LOGIN_FAILURE} に分類され、bootstrap の警報から漏れた。
     */
    private static String authenticatedUsername(String rawUsername) {
        return rawUsername == null ? null : rawUsername.trim();
    }
}
