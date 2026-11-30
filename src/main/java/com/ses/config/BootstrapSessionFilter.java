package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.common.util.SecurityInfrastructureUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.service.AuditLogService;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.AuthenticationAssuranceResolver;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaService;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

/**
 * bootstrap session（{@link ProductionBootstrapMode}）の順序と到達範囲を強制する。
 *
 * <ol>
 *   <li>パスワード変更が済むまでは {@link PasswordChangeEnforcementFilter} が変更画面・変更APIだけを通す（本filterは介入しない）。</li>
 *   <li>変更後、MFA（TOTP）の登録または検証が済むまでは、MFA画面・MFA APIだけを通す
 *       （画面は {@code /mfa/setup}（未登録）または {@code /mfa/challenge}（登録済み）へredirect、APIは403）。</li>
 *   <li>MFA完了後も、bootstrapに必要な入口だけを通し、それ以外は403にする（APIはApiResult JSON、画面は統一エラー画面）。
 *       {@code GET /} だけはユーザー管理画面へredirectする。</li>
 * </ol>
 *
 * <p>入口の判定は既存の {@link ActionPermissionResolver} のaction keyとURI判定をそのまま使う。
 * ここでの制限はbootstrap sessionだけに掛かる意図的な一時制限であり、業務権限（baseline + deny）の
 * allow-list化ではない。通常のsession・OIDCのsessionには一切作用しない。
 *
 * <p>期限切れのbootstrap sessionは {@link PersistentSessionFilter} が先に失効させる。本filterも念のため
 * 期限を再確認し、期限外なら401で拒否する（fail-closed）。印が現在の認証主体（bootstrap loginの本人）に
 * 結び付いていない場合も、別の主体へ引き継がれた印として401で失効させる（review P3-a）。
 *
 * <p>依存beanは {@link ObjectProvider} で取得する（{@code @WebMvcTest} 等のsliceでは不在のため）。
 * bootstrap sessionの印が無い要求は、初期管理者のlocal loginの主体（prodでbootstrapが有効化されている間）なら401、それ以外は何もせず
 * 通す。認証があるのにsessionが無い要求は401（ENT-AUTH-D A2・A3 review N2）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BootstrapSessionFilter extends OncePerRequestFilter {

    /** MFA完了後に {@code GET /} を誘導する先（bootstrapの作業画面）。 */
    static final String LANDING_PAGE = "/user/list";

    /**
     * bootstrap sessionで到達してよい業務action keyのresource（action keyの {@code .} より前）。
     * <ul>
     *   <li>{@code user}: 2人目以降の管理者の作成（ユーザーCRUD・状態変更）</li>
     *   <li>{@code identity-provider}: IdPの登録と外部identity linkの登録・承認</li>
     * </ul>
     */
    static final Set<String> BOOTSTRAP_RESOURCES = Set.of("user", "identity-provider");

    /**
     * bootstrap sessionでは参照（GET）だけを許すresource（review P3-b）。
     * {@code permission}（{@code /api/permission-groups/**}・{@code /api/role-menus/**}）はユーザー管理画面の権限タブが
     * 読むため参照は残すが、role別menuの全置換（{@code PUT /api/role-menus}）と権限groupの割当替え
     * （{@code PUT /api/permission-groups/users/*}）は通さない。管理者の作成時はroleの既定権限groupがserver側で割り当たる
     * （{@code SysUserServiceImpl.createUser}）ため、bootstrapに権限の書込は要らない。
     */
    static final Set<String> BOOTSTRAP_READ_ONLY_RESOURCES = Set.of("permission");

    /** ユーザー一覧画面の検索候補（ユーザー管理画面が使う管理者専用の候補API）。 */
    private static final String USER_SUGGEST_API = "/api/autocomplete/users";

    private final AuthenticationAssuranceResolver assuranceResolver = new SessionAuthenticationAssuranceResolver();
    private final ObjectProvider<ProductionBootstrapMode> bootstrapModeProvider;
    private final ObjectProvider<MfaService> mfaServiceProvider;
    private final ObjectProvider<AuditLogService> auditLogServiceProvider;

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
            // 認証を読んだ後に破棄されたsessionの要求（A3 review N2）
            SessionRefusals.unauthorized(request, response);
            return;
        }
        ProductionBootstrapMode mode = bootstrapModeProvider.getIfAvailable();
        try {
            if (!ProductionBootstrapMode.isBootstrapSession(session)) {
                if (isUnboundBootstrapSubject(mode, authentication) && !SessionRefusals.isLoginPage(request)) {
                    // 印が無い初期管理者のlocal login（loginの完了の途中・破棄の途中）。印が無いことを「制限しない」と読まない
                    audit(request, HttpServletResponse.SC_UNAUTHORIZED, "BOOTSTRAP_SESSION_UNBOUND");
                    SessionRefusals.unauthorized(request, response);
                    return;
                }
                filterChain.doFilter(request, response);
                return;
            }
        } catch (IllegalStateException invalidated) {
            SessionRefusals.unauthorized(request, response);
            return;
        }

        if (mode == null || !mode.isActive()) {
            rejectSession(request, response, session, "BOOTSTRAP_SESSION_EXPIRED", "bootstrapの期限が過ぎています");
            return;
        }
        // 印がbootstrap loginの本人（local loginのadmin・同じsys_user.id）に結び付いていなければ、別の主体へ
        // 引き継がれた印として扱いsessionごと失効させる（review P3-a。通常はLoginSuccessHandlerがlogin時に消す）。
        if (!ProductionBootstrapMode.isBootstrapSessionOf(session, authentication)) {
            rejectSession(request, response, session, "BOOTSTRAP_SESSION_MISMATCH",
                    "bootstrap sessionの認証主体が一致しません");
            return;
        }

        String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
        // 到達範囲（allow-list）はX-Forwarded-Prefix・context pathを含まないアプリ内pathで判定する（FWD-SANITIZE）。
        String uri = RequestPaths.pathWithinApplication(request);
        boolean passwordChangeRequired = PasswordChangeEnforcementFilter.isChangeOutstanding(session, authentication);
        boolean mfaVerified = assuranceResolver.resolve(authentication, session).localSecondFactorCompleted();

        // パスワード変更 → MFAの順。パスワード変更前は PasswordChangeEnforcementFilter が既に変更経路以外を止めている。
        if (!passwordChangeRequired && !mfaVerified && !MfaEnforcementFilter.isSecondFactorEndpoint(request)) {
            requireMfa(request, response);
            return;
        }
        if (!passwordChangeRequired && mfaVerified && "GET".equals(method) && "/".equals(uri)) {
            response.sendRedirect(request.getContextPath() + LANDING_PAGE);
            return;
        }
        if (!isBootstrapEntry(request)) {
            deny(request, response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    /**
     * bootstrap sessionで到達してよい入口か。
     * 静的資源（{@code /js/i18n.js} を含む）・ERRORディスパッチ、認証継続の基盤endpoint（logout・MFA・本人session）、
     * 初回パスワード変更の入口、ユーザー管理画面の検索候補、および {@link #BOOTSTRAP_RESOURCES} のaction key。
     */
    static boolean isBootstrapEntry(HttpServletRequest request) {
        if (SecurityInfrastructureUtils.isStaticResource(request) || SecurityInfrastructureUtils.isErrorDispatch(request)) {
            return true;
        }
        String method = request.getMethod() == null ? "" : request.getMethod().toUpperCase(Locale.ROOT);
        String uri = RequestPaths.pathWithinApplication(request);
        if (ActionPermissionResolver.isAuthenticationInfrastructure(method, uri)
                || PasswordChangeEnforcementFilter.isChangeEndpoint(method, uri)
                || ("GET".equals(method) && USER_SUGGEST_API.equals(uri))) {
            return true;
        }
        String action = ActionPermissionResolver.resolve(method, uri);
        if (action == null) {
            return false;
        }
        int separator = action.indexOf('.');
        String resource = separator > 0 ? action.substring(0, separator) : action;
        if (BOOTSTRAP_READ_ONLY_RESOURCES.contains(resource)) {
            return "GET".equals(method);
        }
        return BOOTSTRAP_RESOURCES.contains(resource);
    }

    /**
     * 本番でbootstrapが有効化されている間の、初期管理者のlocal loginの主体か（印の無いsessionでは使わせない）。OIDCで入った主体は対象外。
     */
    private static boolean isUnboundBootstrapSubject(ProductionBootstrapMode mode, Authentication authentication) {
        return mode != null && mode.isRequested() && !AuthenticationSubjects.isFederated(authentication)
                && mode.isBootstrapReservedAccount(authentication.getName(),
                authentication.getPrincipal() instanceof LoginUser principal ? principal.getSysUser() : null);
    }

    private void requireMfa(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (RequestPaths.isApiPath(request)) {
            writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                    "{\"code\":403,\"message\":\"MFA認証が必要です\",\"data\":null}");
            return;
        }
        response.sendRedirect(request.getContextPath() + (isMfaConfigured() ? "/mfa/challenge" : "/mfa/setup"));
    }

    private boolean isMfaConfigured() {
        MfaService mfaService = mfaServiceProvider.getIfAvailable();
        Long userId = SecurityUtils.currentUserId();
        if (mfaService == null || userId == null) {
            return false;
        }
        try {
            return mfaService.isConfigured(userId);
        } catch (RuntimeException e) {
            log.warn("[bootstrap] MFA登録状態を確認できないためMFA登録画面へ誘導します", e);
            return false;
        }
    }

    private void deny(HttpServletRequest request, HttpServletResponse response) throws IOException {
        audit(request, HttpServletResponse.SC_FORBIDDEN, "BOOTSTRAP_SCOPE_DENIED");
        response.setHeader("X-SES-Error-Code", "BOOTSTRAP_SCOPE_VIOLATION");
        if (RequestPaths.isApiPath(request)) {
            writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                    "{\"code\":403,\"message\":\"bootstrap中はこの操作を利用できません\",\"data\":\"BOOTSTRAP_SCOPE_VIOLATION\"}");
        } else {
            // 画面遷移はエラーディスパッチ経由で統一エラーページ(CustomErrorController)を描画する
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    /** bootstrap sessionを失効させる（期限切れ・認証主体の不一致）。永続sessionの失効は既存の仕組みに任せる。 */
    private void rejectSession(HttpServletRequest request, HttpServletResponse response, HttpSession session,
                               String applicationCode, String message) throws IOException {
        audit(request, HttpServletResponse.SC_UNAUTHORIZED, applicationCode);
        session.invalidate();
        SecurityContextHolder.clearContext();
        if (RequestPaths.isApiPath(request)) {
            writeJson(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "{\"code\":401,\"message\":\"" + message + "\",\"data\":null}");
        } else {
            response.sendRedirect(request.getContextPath() + "/login?sessionExpired");
        }
    }

    private void audit(HttpServletRequest request, int status, String applicationCode) {
        AuditLogService auditLogService = auditLogServiceProvider.getIfAvailable();
        if (auditLogService == null) {
            return;
        }
        try {
            auditLogService.record(SecurityUtils.currentUsername(), request.getMethod(), RequestPaths.auditPath(request),
                    status, applicationCode, false);
        } catch (RuntimeException e) {
            log.warn("[bootstrap] 監査ログを記録できませんでした: code={}", applicationCode, e);
        }
    }

    private static void writeJson(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(body);
    }
}
