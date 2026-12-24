package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.common.util.SecurityInfrastructureUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.service.AuditLogService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.BreakGlassService.BreakGlassDecision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 永続sessionが失効・期限切れなら、同じJSESSIONIDでの継続利用を拒否する。 */
@Component
@RequiredArgsConstructor
public class PersistentSessionFilter extends OncePerRequestFilter {

    private final ObjectProvider<PersistentSessionService> persistentSessionServiceProvider;
    private final ObjectProvider<BreakGlassService> breakGlassServiceProvider;
    private final ObjectProvider<AuditLogService> auditLogServiceProvider;

    /** 403の文言の表示言語解決（#1209）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // 静的リソース（/css/ /js/ /lib/ /img/ /favicon.ico）はDBアクセス・タッチおよびBreakGlass検証をスキップする
        if (SecurityInfrastructureUtils.isStaticResource(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (SessionRefusals.isActivation(request)) {
            // 設定コードの入口は session の主体を使わない。残っている session が失効していても（解除は本人の session を全て失効させる）、
            // 未認証の要求として通す。login の画面へ戻すと、browser が URL の fragment（コード）を引き継ぐ（ENT-AUTH-E2 P2-8）
            SecurityContext anonymous = SecurityContextHolder.createEmptyContext();
            anonymous.setAuthentication(new AnonymousAuthenticationToken("activation", "anonymousUser",
                    AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
            SecurityContextHolder.setContext(anonymous);
            filterChain.doFilter(request, response);
            return;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            filterChain.doFilter(request, response);
            return;
        }

        PersistentSessionService persistentSessionService = persistentSessionServiceProvider.getIfAvailable();
        // 本番初回bootstrap sessionは期限を過ぎたら再起動を待たずに失効させる（mode不在もfail-closedで失効）。
        if (ProductionBootstrapMode.isBootstrapRequest(request)
                && (productionBootstrapMode == null || !productionBootstrapMode.isActive())) {
            rejectExpiredBootstrapSession(request, response, authentication, persistentSessionService);
            return;
        }

        if (persistentSessionService != null && !persistentSessionService.validateAndTouch(request, authentication)) {
            revokeSessionAndRespond401(request, response);
            return;
        }

        BreakGlassService breakGlassService = breakGlassServiceProvider.getIfAvailable();
        if (breakGlassService != null) {
            BreakGlassDecision decision = breakGlassService.validateBoundSession(request, authentication);
            if (decision == BreakGlassDecision.REVOKE) {
                revokeSessionAndRespond401(request, response);
                return;
            }
            if (decision == BreakGlassDecision.DENY_SCOPE) {
                AuditLogService auditLogService = auditLogServiceProvider.getIfAvailable();
                if (auditLogService == null) {
                    response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                    return;
                }
                try {
                    auditLogService.recordRequired(SecurityUtils.currentUsername(), request.getMethod(),
                            RequestPaths.auditPath(request), HttpServletResponse.SC_FORBIDDEN,
                            "BREAK_GLASS_SCOPE_VIOLATION", false);
                } catch (RuntimeException e) {
                    response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                    return;
                }
                response.setHeader("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION");
                if (RequestPaths.isApiPath(request)) {
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType("application/json;charset=UTF-8");
                    // #1209: message は表示言語の文言で返す（キーそのまま出さない）。
                    // 機械可読の判定は data と X-SES-Error-Code ヘッダーが担う。
                    String message = messageSource == null
                            ? "緊急の口座では、この操作はできません"
                            : messageSource.getMessage("error.breakGlass.scopeViolation", null,
                                    "緊急の口座では、この操作はできません",
                                    org.springframework.context.i18n.LocaleContextHolder.getLocale());
                    response.getWriter().write("{\"code\":403,\"message\":\""
                            + message.replace("\\", "\\\\").replace("\"", "\\\"")
                            + "\",\"data\":\"BREAK_GLASS_SCOPE_VIOLATION\"}");
                } else {
                    response.sendError(HttpServletResponse.SC_FORBIDDEN);
                }
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    /** 本番初回の期限付きbootstrap mode。slice等で不在ならbootstrap sessionは全て期限切れとして扱う。 */
    private ProductionBootstrapMode productionBootstrapMode;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setProductionBootstrapMode(ProductionBootstrapMode productionBootstrapMode) {
        this.productionBootstrapMode = productionBootstrapMode;
    }

    private void rejectExpiredBootstrapSession(HttpServletRequest request, HttpServletResponse response,
                                               Authentication authentication,
                                               PersistentSessionService persistentSessionService) throws IOException {
        AuditLogService auditLogService = auditLogServiceProvider.getIfAvailable();
        if (auditLogService != null) {
            try {
                auditLogService.record(authentication.getName(), request.getMethod(), RequestPaths.auditPath(request),
                        HttpServletResponse.SC_UNAUTHORIZED, "BOOTSTRAP_SESSION_EXPIRED", false);
            } catch (RuntimeException ignored) {
                // 失効は監査の成否に依存させない（fail-closed）
            }
        }
        if (persistentSessionService != null) {
            try {
                persistentSessionService.revokeCurrent(request, authentication, "BOOTSTRAP_EXPIRED");
            } catch (RuntimeException ignored) {
                // DB上の失効記録に失敗してもin-memory sessionは下で破棄する
            }
        }
        revokeSessionAndRespond401(request, response);
    }

    private void revokeSessionAndRespond401(HttpServletRequest request, HttpServletResponse response) throws IOException {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (session == null) {
            SessionRefusals.unauthorized(request, response);
        } else {
            SessionRefusals.invalidateAndRefuse(request, response, session);
        }
    }
}
