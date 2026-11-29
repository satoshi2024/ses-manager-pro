package com.ses.config;

import com.ses.common.util.RequestPaths;
import com.ses.service.security.AuthenticationAssuranceResolver;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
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

/**
 * 初回ログイン時のパスワード変更が済むまで、変更画面・変更API以外の画面とAPIを遮断する（配備決定-3）。
 *
 * <p>対象は {@code sys_user.password_change_required = 1} のユーザーがlocal password loginしたsessionで、
 * {@link LoginSuccessHandler} がsessionへ {@link #PASSWORD_CHANGE_REQUIRED_ATTRIBUTE} を立てる。
 * 本人が {@code PUT /api/profile/password} で変更すると {@code ProfileApiController} が列とsession属性を消す。
 *
 * <ul>
 *   <li>判定は印だけでなく、認証主体がlogin時に読んだ {@code password_change_required} でも行う（印を立てる前のloginの完了の途中や、
 *       印の消えたsessionでも止める。ENT-AUTH-D A2・A3 review N2）。認証があるのにsessionが無い要求は401。</li>
 *   <li>画面: {@value #CHANGE_PAGE} へredirectする。</li>
 *   <li>API: 403のApiResult JSONを返す。</li>
 *   <li>通す: 変更画面のGET、変更APIのPUT、logout、静的リソース、ERRORディスパッチ。</li>
 *   <li>第二要素を先に済ませる主体（緊急の口座）は、済むまで第二要素の入口だけを通す（MFA → パスワード変更の順）。</li>
 *   <li>bootstrap session（{@link ProductionBootstrapMode}）は、本filterが先にパスワード変更を強制し、変更後に
 *       {@link MfaEnforcementFilter} と {@link BootstrapSessionFilter} がMFAを強制する（パスワード変更 → MFAの順）。</li>
 * </ul>
 * {@code @WebMvcTest} 等のslice（判定の部品が無い）では、session属性と認証主体だけで判定する。
 */
@Component
public class PasswordChangeEnforcementFilter extends OncePerRequestFilter {

    public static final String PASSWORD_CHANGE_REQUIRED_ATTRIBUTE = "SES_PASSWORD_CHANGE_REQUIRED";
    public static final String CHANGE_PAGE = "/password/change";
    static final String CHANGE_API = "/api/profile/password";

    private final AuthenticationAssuranceResolver assuranceResolver = new SessionAuthenticationAssuranceResolver();
    private ObjectProvider<MfaRequirementPolicy> requirementPolicy;

    @Autowired
    public void setRequirementPolicy(ObjectProvider<MfaRequirementPolicy> requirementPolicy) {
        this.requirementPolicy = requirementPolicy;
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
        boolean blocked;
        try {
            blocked = session == null || isChangeOutstanding(session, authentication) && !isChangeEntry(request)
                    // 印を立てる前の session だけは、login の画面を開ける（SessionRefusals#isLoginPage）
                    && !(!isChangeRequired(session) && SessionRefusals.isLoginPage(request))
                    && !(isSecondFactorFirst(session, authentication)
                    && MfaEnforcementFilter.isSecondFactorEndpoint(request));
        } catch (IllegalStateException invalidated) {
            session = null;
            blocked = true;
        }
        if (session == null) {
            SessionRefusals.unauthorized(request, response);
            return;
        }
        if (blocked) {
            refuse(request, response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** 変更が済むまで使えない要求の応答（APIは403、画面は変更画面へ）。 */
    static void refuse(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (RequestPaths.isApiPath(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":403,\"message\":\"パスワードの変更が必要です\",\"data\":null}");
        } else {
            response.sendRedirect(request.getContextPath() + CHANGE_PAGE);
        }
    }

    /** sessionに初回パスワード変更の要求があるか（break-glass・bootstrapの判定も同じ属性を参照する）。 */
    public static boolean isChangeRequired(HttpSession session) {
        return session != null && Boolean.TRUE.equals(session.getAttribute(PASSWORD_CHANGE_REQUIRED_ATTRIBUTE));
    }

    /**
     * 初回パスワード変更が済んでいないか。sessionの印か、local loginの認証主体がlogin時に読んだ値（変更の成功時に
     * {@code ProfileApiController} が消す）のどちらかがあれば済んでいない。OIDCの主体には要求しない。
     */
    static boolean isChangeOutstanding(HttpSession session, Authentication authentication) {
        return isChangeRequired(session)
                || !AuthenticationSubjects.isFederated(authentication)
                && authentication.getPrincipal() instanceof LoginUser principal && principal.getSysUser() != null
                && Integer.valueOf(1).equals(principal.getSysUser().getPasswordChangeRequired());
    }

    /** パスワードの変更より先に済ませる第二要素が、まだ済んでいないか（{@link MfaEnforcementFilter} が先に止めている）。 */
    private boolean isSecondFactorFirst(HttpSession session, Authentication authentication) {
        MfaRequirementPolicy policy = requirementPolicy == null ? null : requirementPolicy.getIfAvailable();
        boolean first = Boolean.TRUE.equals(session.getAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE))
                || policy != null && policy.requirementFor(authentication) == Requirement.BEFORE_PASSWORD_CHANGE;
        return first && !assuranceResolver.resolve(authentication, session).localSecondFactorCompleted();
    }

    /** 変更前でも通す入口（allow-list）。前置したprefixで誤一致させないようアプリ内pathで判定する（FWD-SANITIZE）。 */
    static boolean isChangeEntry(HttpServletRequest request) {
        String uri = RequestPaths.pathWithinApplication(request);
        String method = request.getMethod();
        return isChangeEndpoint(method, uri)
                // HEADの変更画面を自分自身へredirectし続けない（review P3-8）
                || ("HEAD".equalsIgnoreCase(method) && CHANGE_PAGE.equals(uri))
                || "/logout".equals(uri);
    }

    /**
     * 初回パスワード変更の入口（変更画面のGETと変更APIのPUT）か。
     * break-glass session（{@code BreakGlassServiceImpl}）とbootstrap session（{@link BootstrapSessionFilter}）も
     * 同じ定義で変更経路を判定する。
     */
    public static boolean isChangeEndpoint(String method, String uri) {
        return ("GET".equalsIgnoreCase(method) && CHANGE_PAGE.equals(uri))
                || ("PUT".equalsIgnoreCase(method) && CHANGE_API.equals(uri));
    }
}
