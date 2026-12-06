package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.LoginThrottle;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * パスワードの照合の前の節流（ENT-AUTH-E C1）。{@code POST /login} と、metrics の Basic（{@code metricsSecurityFilterChain} に置く
 * {@link #forMetrics} の filter）で、照合の前に1回分を払い、上限なら照合せずに断る。
 *
 * <p>login の拒否は、他の失敗と同じ応答（{@code /login?error}）にする。成功した試行は {@code LoginSuccessHandler} が戻す。</p>
 */
@Slf4j
@Component
public class LoginThrottleFilter extends OncePerRequestFilter {

    private final ObjectProvider<LoginThrottle> throttle;
    private final ObjectProvider<AuthenticationMetrics> metrics;
    private final ThinnedWarnings warnings = new ThinnedWarnings();

    public LoginThrottleFilter(ObjectProvider<LoginThrottle> throttle, ObjectProvider<AuthenticationMetrics> metrics) {
        this.throttle = throttle;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        LoginThrottle available = isLogin(request) ? throttle.getIfAvailable() : null;
        if (available == null || available.tryAcquire(LoginThrottle.Kind.LOGIN, request.getParameter("username"), request)) {
            chain.doFilter(request, response);
            return;
        }
        warnings.warn(log, "login-throttled", "[login] 上限に達したため、照合の前に断りました");
        AuthenticationMetrics counter = metrics.getIfAvailable();
        if (counter != null) {
            counter.loginFailed(AuthenticationMetrics.LoginFailure.THROTTLED);
        }
        response.sendRedirect(request.getContextPath() + "/login?error");
    }

    private static boolean isLogin(HttpServletRequest request) {
        return "POST".equals(request.getMethod()) && "/login".equals(RequestPaths.pathWithinApplication(request));
    }

    /** metrics の chain に置く filter（chain の中で作る。servlet container へ登録しない）。 */
    OncePerRequestFilter forMetrics() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                LoginThrottle available = throttle.getIfAvailable();
                if (available == null) {
                    chain.doFilter(request, response);
                    return;
                }
                if (!available.tryAcquire(LoginThrottle.Kind.METRICS, null, request)) {
                    warnings.warn(log, "metrics-throttled", "[metrics] 上限に達したため、照合の前に断りました");
                    response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                    return;
                }
                chain.doFilter(request, response);
                if (response.getStatus() != HttpStatus.UNAUTHORIZED.value()) {
                    available.succeed(LoginThrottle.Kind.METRICS, null, request);
                }
            }
        };
    }
}
