package com.ses.config;

import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.impl.DefaultMfaRequirementPolicy;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;

/**
 * ログイン成功ハンドラー。
 * 失敗回数・ロックをリセットし、ダッシュボードへ遷移する（第二要素が必須の主体では、第二要素が済んだ時に
 * {@code SecondFactorLoginService} がリセットする）。
 */
@Component
@RequiredArgsConstructor
public class LoginSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private static final Logger log = LoggerFactory.getLogger(LoginSuccessHandler.class);

    /** 成立させなかったloginの永続sessionを取り消した理由（{@code t_user_session.revoke_reason}）。 */
    static final String LOGIN_ABORTED = "LOGIN_ABORTED";

    /** 認証filterが認証を置く先（Spring Securityの既定と同じ）。成立させないloginの後始末に使う。 */
    private static final SecurityContextRepository SECURITY_CONTEXT_REPOSITORY = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());

    private final AccountLockService accountLockService;
    private final MfaService mfaService;
    private final PersistentSessionService persistentSessionService;
    private final OidcSecurityProperties oidcSecurityProperties;
    private final com.ses.service.security.BreakGlassService breakGlassService;

    /** 認証成功イベント監査。sliceで未配線の場合もログイン処理は継続する。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    /** 本番初回の期限付きbootstrap mode。slice等で不在ならbootstrap sessionを発行しない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProductionBootstrapMode productionBootstrapMode;

    /** loginのたびに消す、認証の主体に属する属性（一覧の正本は {@link AuthenticationSessionAttributes}）。 */
    static final java.util.List<String> AUTHENTICATION_SCOPED_ATTRIBUTES = AuthenticationSessionAttributes.CLEARED_AT_LOGIN;

    /** 第二要素が必須かの判定。単体で生成した場合（試験等）は、手元の協力者から同じ判定を作る。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SecondFactorAccess secondFactorAccess;

    /** 照合の前の節流。sliceで未配線の場合は何もしない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LoginThrottle loginThrottle;

    /** 第二要素の前のsessionの期限の時計。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private Clock clock;

    /** 操作しないで切れるまでの長さ（#1527）。sliceで未配線の場合は、全体の既定のまま。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.SessionIdlePolicy sessionIdlePolicy;

    /** 覚えた端末のlogin（確認コードを省略する。#1527）。sliceで未配線の場合は、今までどおり毎回求める。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SecondFactorLoginService secondFactorLoginService;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException, ServletException {
        String targetUrl;
        try {
            targetUrl = establishSession(request, authentication);
        } catch (com.ses.service.security.StaleLoginCredentialException e) {
            // 照合したパスワードが登録の前に変わっていたlogin（P2-4(a)）。パスワードの誤りと同じ応答にし、成立させない。
            // 照合は一致しているので失敗回数には数えない。
            discardSession(request, response, authentication);
            recordBestEffort(authentication.getName(), 401, "LOGIN_CREDENTIAL_CHANGED");
            targetUrl = "/login?error";
        } catch (ServletException | RuntimeException | Error e) {
            // 完了の途中で失敗したloginのsessionを残さない（fail-closed。A3 micro review N1）。認証filterはこの処理の前に認証を
            // sessionへ置いており、登録の後・印（bootstrap・初回変更・MFA）の前に失敗すると、応答は500でも、制限されない
            // 追跡済みのsessionが同じcookieで使えてしまう。
            discardSession(request, response, authentication);
            throw e;
        }
        // 照合の前に払った試行を戻す。第二要素が残っている login では戻さず、済んだ時に戻す（SecondFactorLoginService）。パスワードだけを
        // 知る者が login を繰り返して、本人の第二要素の前の行を押し出し続けられないようにする（ENT-AUTH-E B9）
        if (loginThrottle != null && !AuthenticationSubjects.isFederated(authentication) && !awaitsSecondFactor(request)) {
            loginThrottle.succeed(com.ses.service.security.LoginThrottle.Kind.LOGIN, request.getParameter("username"), request);
        }
        clearAuthenticationAttributes(request);
        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }

    /**
     * 前の主体の印を消し、監査・永続sessionの登録・lockの解除・印（bootstrap・break-glass・初回変更・MFA）までを行う。途中で例外に
     * なったsessionは、呼出元が使えない状態にする（全ての印を立て終えるまで、このsessionを成立させない）。
     *
     * @return 遷移先
     */
    private String establishSession(HttpServletRequest request, Authentication authentication) throws ServletException {
        AuthenticationSessionAttributes.clear(request.getSession(false));
        boolean breakGlass = authentication instanceof UsernamePasswordAuthenticationToken
                && oidcSecurityProperties.isBreakGlassUsername(authentication.getName());
        if (breakGlass) {
            if (!breakGlassService.isLoginAllowed(authentication.getName()) || auditLogService == null) {
                rejectBreakGlass(request, "break-glass incidentまたは監査が利用できません");
            }
            try {
                auditLogService.recordRequired(authentication.getName(), "AUTH", "/login", 200,
                        "BREAK_GLASS_LOGIN_SUCCESS", true);
            } catch (RuntimeException e) {
                rejectBreakGlass(request, "break-glass監査を永続化できません", e);
            }
        }
        // 本番初回の期限付きbootstrap（初期管理者adminのlocal login）。認証後に期限が過ぎた場合もここで止める。
        boolean bootstrap = !breakGlass && isBootstrapLogin(authentication);
        if (bootstrap) {
            if (!productionBootstrapMode.isActive() || auditLogService == null) {
                recordBestEffort(authentication.getName(), 401, "BOOTSTRAP_LOGIN_EXPIRED");
                rejectBreakGlass(request, "bootstrapの期限が過ぎているか監査が利用できません");
            }
            try {
                auditLogService.recordRequired(authentication.getName(), "AUTH", "/login", 200,
                        "BOOTSTRAP_LOGIN_SUCCESS", true);
            } catch (RuntimeException e) {
                rejectBreakGlass(request, "bootstrap loginの監査を永続化できません", e);
            }
        }
        // 第二要素が必須の主体は、ここでは第一要素しか済んでいない。期限（10分）の印を先に置き、永続sessionは「第二要素の前」として
        // 登録する。失敗回数の消去と、同時sessionの上限への計上は、第二要素が済んだ時に行う（SecondFactorLoginService。ENT-AUTH-D A4）。
        SecondFactorAccess access = secondFactorAccess();
        MfaRequirementPolicy.Requirement requirement = access.requirementFor(authentication);
        // 初回パスワード変更（配備時の初期admin）。local password loginだけが対象で、MFAがあればMFAを先に完了させる。
        boolean passwordChangeRequired = authentication instanceof UsernamePasswordAuthenticationToken
                && isPasswordChangeRequired(authentication);
        // 本人が覚えさせた端末なら、ここで第二要素まで済んだloginにする。パスワードの変更を求められている人は省略しない（変更を強制されて
        // いる間の変更には直前の確認が無く、省略すると6桁を一度も入れずに変えられる）。省略できない時は、下で今までどおり6桁を求める
        boolean rememberedDevice = requirement == MfaRequirementPolicy.Requirement.LOCAL_USER && !breakGlass && !bootstrap
                && !passwordChangeRequired && authentication instanceof UsernamePasswordAuthenticationToken
                && secondFactorLoginService != null && secondFactorLoginService.completeRememberedDevice(request, authentication);
        if (rememberedDevice) {
            return "/";
        }
        boolean secondFactorRequired = requirement.required();
        if (secondFactorRequired) {
            Long userId = principalUserId(authentication);
            if (userId == null) {
                throw new IllegalStateException("第二要素が必須の主体の利用者を解決できません");
            }
            // 行の種類は、ここで作った印を引数で渡して決める（sessionの印は、並んだ別のloginの確認の末尾が消しうる。D2 P3-2）
            SecondFactorPending pending = new SecondFactorPending(userId, now().plus(SecondFactorPending.LIFETIME));
            persistentSessionService.register(request, authentication, pending);
            // 登録した行のhandleを印に入れてから置く。確認は印だけを読み、同じsessionの後のloginのhandleと取り違えない（それまでの間は、
            // 印の無い必須の主体としてMfaEnforcementFilterが止める。ENT-AUTH-E N3）
            jakarta.servlet.http.HttpSession session = request.getSession(true);
            session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, pending.withSessionHash((String) session.getAttribute(
                    PersistentSessionService.SESSION_HASH_ATTRIBUTE)).withTrustedDevice(
                    com.ses.service.security.LoginThrottle.isTrustedDevice(userId, request)));
            if (sessionIdlePolicy != null) {
                sessionIdlePolicy.resetToDefault(session);
            }
        } else {
            persistentSessionService.register(request, authentication);
            if (sessionIdlePolicy != null) {
                sessionIdlePolicy.applyTo(request.getSession(true), authentication);
            }
            // sessionを登録できたloginだけがlockを解く（古いパスワードのloginの失敗回数・lockは戻さない）。OIDCのloginは、localの
            // パスワードの失敗回数・停止に触れない（OIDCで入れることは、推測が本人の誤りだった証拠にならない。ENT-AUTH-E B3）
            if (!AuthenticationSubjects.isFederated(authentication)) {
                accountLockService.onLoginSuccess(authentication.getName());
                syncUnlockedSnapshot(authentication);
            }
        }
        if (breakGlass && !breakGlassService.bindSession(request, authentication.getName())) {
            persistentSessionService.revokeCurrent(request, authentication, "BREAK_GLASS_INCIDENT_UNAVAILABLE");
            rejectBreakGlass(request, "break-glass incidentをsessionへ固定できません");
        }
        if (bootstrap) {
            // BootstrapSessionFilterがパスワード変更 → MFA → bootstrap入口だけの順に制限する。MFA pendingは立てない
            // （立てるとPasswordChangeEnforcementFilterがMFAを先に待つため、パスワード変更 → MFAの順にならない）。
            // 印はbootstrap loginの本人（sys_user.id）へ結び付け、別の主体のsessionでは効かせない（review P3-a）。
            jakarta.servlet.http.HttpSession session = request.getSession(true);
            session.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
            session.setAttribute(ProductionBootstrapMode.SESSION_USER_ATTRIBUTE, principalUserId(authentication));
        }
        // 遷移先はrequestごとのlocal変数で決める。setDefaultTargetUrl等はこのhandler
        // （singleton）のフィールドを書き換えるため、同時loginで遷移先が混ざる。
        String targetUrl = "/";
        if (passwordChangeRequired) {
            request.getSession(true).setAttribute(
                    PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
            targetUrl = PasswordChangeEnforcementFilter.CHANGE_PAGE;
        }
        if (secondFactorRequired && requirement != MfaRequirementPolicy.Requirement.BOOTSTRAP
                && (!passwordChangeRequired || access.isSecondFactorFirst(requirement, authentication))) {
            // 次に済ませるのが第二要素（変更を先に済ませる主体は、変更の後に MfaEnforcementFilter が登録の画面へ案内する）
            jakarta.servlet.http.HttpSession session = request.getSession(true);
            session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
            targetUrl = mfaService.isConfigured(com.ses.common.util.SecurityUtils.currentUserId())
                    ? "/mfa/challenge" : "/mfa/setup";
        } else if (bootstrap && !passwordChangeRequired) {
            // bootstrapはパスワード変更 → MFAの順。パスワード変更済みならMFAの登録または検証へ進める。
            targetUrl = mfaService.isConfigured(com.ses.common.util.SecurityUtils.currentUserId())
                    ? "/mfa/challenge" : "/mfa/setup";
        }
        // session発行まで完了した認証だけを成功として監査する。第二要素が必須の主体は、第二要素が済んだ時に成功として残す
        // （SecondFactorLoginService。緊急の口座とbootstrapは、上の必須監査と第二要素の必須監査で残す）。
        if (!breakGlass && !bootstrap && auditLogService != null) {
            auditLogService.record(authentication.getName(), "AUTH", "/login", 200,
                    secondFactorRequired ? "LOGIN_FIRST_FACTOR" : "LOGIN_SUCCESS", true);
        }
        return targetUrl;
    }

    private static boolean awaitsSecondFactor(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        return session != null && session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE) != null;
    }

    /**
     * 成立させないloginのsessionと認証を、次の要求でも（500のerror dispatchでも）使えない状態にする。まず認証を消し（thread・request・
     * session）、登録した永続sessionの取り消し（DB。best-effort）を試み、その成否に関わらずsessionを破棄する。どの後始末の失敗も、
     * 呼出元が投げる元の例外を隠さない。
     */
    private void discardSession(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        SecurityContext empty = SecurityContextHolder.createEmptyContext();
        SecurityContextHolder.clearContext();
        try {
            // 認証filterが置いた認証を、sessionだけでなくrequestの属性からも消す（error dispatchは同じrequestで読み直す）
            SECURITY_CONTEXT_REPOSITORY.saveContext(empty, request, response);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させないloginの認証を消せません（sessionは破棄します）", e);
        }
        try {
            persistentSessionService.revokeCurrent(request, authentication, LOGIN_ABORTED);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させないloginの永続sessionを取り消せません（cookieのsessionは破棄します）", e);
        } finally {
            invalidate(session);
        }
    }

    private static void invalidate(jakarta.servlet.http.HttpSession session) {
        if (session == null) {
            return;
        }
        try {
            session.invalidate();
        } catch (RuntimeException alreadyInvalidatedOrFailed) {
            log.debug("[login] sessionは既に破棄されているか、破棄できません", alreadyInvalidatedOrFailed);
        }
    }

    /** loginがDBの失敗回数・停止を消した後、principalが持つ（loginの前に読んだ）行の値も揃える（review P2-2）。 */
    private static void syncUnlockedSnapshot(Authentication authentication) {
        if (authentication.getPrincipal() instanceof LoginUser loginUser && loginUser.getSysUser() != null) {
            loginUser.getSysUser().setFailedCount(0);
            loginUser.getSysUser().setLockedUntil(null);
        }
    }

    private SecondFactorAccess secondFactorAccess() {
        return secondFactorAccess != null ? secondFactorAccess
                : new SecondFactorAccess(new DefaultMfaRequirementPolicy(mfaService, productionBootstrapMode), mfaService,
                productionBootstrapMode, true);
    }

    private Instant now() {
        return Instant.now(clock == null ? Clock.systemUTC() : clock);
    }

    /** 認証主体の {@code sys_user.id}（LoginUserでなければnull。nullの印はどの主体にも一致しない）。 */
    private static Long principalUserId(Authentication authentication) {
        return authentication.getPrincipal() instanceof LoginUser loginUser && loginUser.getSysUser() != null
                ? loginUser.getSysUser().getId() : null;
    }

    /** 認証時に読み込んだ {@code sys_user.password_change_required} が1か（DBを再読込しない）。 */
    private static boolean isPasswordChangeRequired(Authentication authentication) {
        return authentication.getPrincipal() instanceof LoginUser loginUser
                && loginUser.getSysUser() != null
                && Integer.valueOf(1).equals(loginUser.getSysUser().getPasswordChangeRequired());
    }

    /** prodでbootstrapが有効化されている間の、初期管理者adminのlocal password loginか。 */
    private boolean isBootstrapLogin(Authentication authentication) {
        return authentication instanceof UsernamePasswordAuthenticationToken && productionBootstrapMode != null
                && productionBootstrapMode.isRequested()
                && productionBootstrapMode.isBootstrapUsername(authentication.getName());
    }

    private void recordBestEffort(String username, int status, String applicationCode) {
        if (auditLogService == null) {
            return;
        }
        try {
            auditLogService.record(username, "AUTH", "/login", status, applicationCode, false);
        } catch (RuntimeException ignored) {
            // 拒否は監査の成否に依存させない（fail-closed）
        }
    }

    private void rejectBreakGlass(HttpServletRequest request, String message) throws ServletException {
        rejectBreakGlass(request, message, null);
    }

    private void rejectBreakGlass(HttpServletRequest request, String message, RuntimeException cause)
            throws ServletException {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        throw cause == null ? new ServletException(message) : new ServletException(message, cause);
    }
}
