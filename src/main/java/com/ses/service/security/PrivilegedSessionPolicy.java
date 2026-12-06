package com.ses.service.security;

import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/**
 * 権限の高い操作に使える session の判定（ENT-AUTH-F1 裁定7）。認証の強さは {@link AuthenticationAssuranceResolver} だけで決め、機能の開放の
 * 行為者（{@code FeatureEnablementActorPolicy}）・NF07 の再認可（{@code PrivacyAccessGuard}）・管理の操作の直前の確認
 * （{@link #requireStepUp}）・要員の PWA の復元が同じ規則を使う。
 *
 * <ul>
 *   <li>緊急の口座の session（incident の印・緊急の口座の名）と bootstrap の session は、機能の開放と NF07 に使えない
 *       （{@link #allows}）。</li>
 *   <li>OIDC の session: IdP が多要素を保証した login（{@link AuthenticationAssurance.Level#IDP_MFA}）だけ。OIDC の流れは変えない。</li>
 *   <li>local の session: prod の LOCAL の方式では、認証アプリ（TOTP）で確かめた session だけ。回復コードで入った session と、回復コードから
 *       登録し直して24時間に満たない認証アプリの session は使えない。prod の OIDC の方式では使えない。prod 以外（dev の Demo と試験）は
 *       今までどおり使える。</li>
 *   <li>prod の LOCAL の方式の local の session は、管理の変更の前に15分以内の確認（step-up）が要る（{@link #requireStepUp}。
 *       本番初回の bootstrap の session は除く: 最初の管理者を作る手順そのもので、認証アプリの登録の前の操作を含む）。</li>
 * </ul>
 */
@Component
public class PrivilegedSessionPolicy {

    private final AuthenticationAssuranceResolver assuranceResolver;
    private final Environment environment;
    private final ObjectProvider<LoginModePolicy> loginModePolicy;
    private final ObjectProvider<OidcSecurityProperties> oidcProperties;
    private final ObjectProvider<StepUpService> stepUpService;
    private final Clock clock;

    @Autowired
    public PrivilegedSessionPolicy(AuthenticationAssuranceResolver assuranceResolver, Environment environment,
                                   ObjectProvider<LoginModePolicy> loginModePolicy,
                                   ObjectProvider<OidcSecurityProperties> oidcProperties,
                                   ObjectProvider<StepUpService> stepUpService, Clock clock) {
        this.assuranceResolver = assuranceResolver;
        this.environment = environment;
        this.loginModePolicy = loginModePolicy;
        this.oidcProperties = oidcProperties;
        this.stepUpService = stepUpService;
        this.clock = clock;
    }

    /** 方式を読めない生成（単体の試験等）。prod の local の session は使えない（今までの判定と同じ）。 */
    public static PrivilegedSessionPolicy withoutLoginMode(Environment environment,
                                                           ObjectProvider<OidcSecurityProperties> oidcProperties) {
        return new PrivilegedSessionPolicy(new SessionAuthenticationAssuranceResolver(), environment, null, oidcProperties,
                null, Clock.systemUTC());
    }

    /** 機能の開放の行為者・NF07 の再認可に使える session か（緊急の口座と bootstrap の session は使えない）。 */
    public boolean allows(Authentication authentication, HttpSession session) {
        if (session == null || !AuthenticationSubjects.isAuthenticated(authentication)) {
            return false;
        }
        AuthenticationAssurance assurance = assuranceResolver.resolve(authentication, session);
        if (assurance.breakGlass() || assurance.bootstrap() || breakGlassName(authentication)) {
            return false;
        }
        if (AuthenticationSubjects.isFederated(authentication)) {
            return assurance.level() == AuthenticationAssurance.Level.IDP_MFA;
        }
        if (AuthenticationSubjects.loginUser(authentication) == null) {
            return false;
        }
        if (!production()) {
            // local の form login は prod 以外だけ無条件（dev の Demo と試験）
            return true;
        }
        return localProduction() && localTotp(assurance);
    }

    /** prod の LOCAL の方式で、この session が管理の変更の前の確認（step-up）を要るか。 */
    public boolean stepUpApplies(Authentication authentication, HttpSession session) {
        if (!localProduction() || AuthenticationSubjects.isFederated(authentication)
                || AuthenticationSubjects.loginUser(authentication) == null) {
            return false;
        }
        try {
            return session == null || !ProductionBootstrapMode.isBootstrapSession(session);
        } catch (IllegalStateException invalidated) {
            return true;
        }
    }

    /**
     * prod の LOCAL の方式の local の session に、15分以内の認証アプリの確認を求める（古ければ {@link StepUpRequiredException}。回復コードの
     * session・24時間の制限の間・第二要素の証拠が無い session は 403）。対象でなければ何もしない。
     */
    public void requireStepUp(Authentication authentication, HttpServletRequest request) {
        if (!stepUpApplies(authentication, request.getSession(false))) {
            return;
        }
        StepUpService service = stepUpService == null ? null : stepUpService.getIfAvailable();
        if (service == null) {
            // 確かめる部品が無いまま通さない（fail-closed）
            throw com.ses.common.exception.BusinessException.of(403, "error.mfa.reauthenticationRequired");
        }
        service.requireRecentTotp(authentication, request);
    }

    /** 要員の PWA の復元に TOTP の session を求めるか（prod の LOCAL の方式）。 */
    public boolean localProduction() {
        LoginModePolicy policy = loginModePolicy == null ? null : loginModePolicy.getIfAvailable();
        return policy != null && policy.isLocalProduction();
    }

    private boolean localTotp(AuthenticationAssurance assurance) {
        return assurance.level() == AuthenticationAssurance.Level.LOCAL_TOTP && !assurance.restricted(Instant.now(clock));
    }

    /** prod の profile か。 */
    public boolean production() {
        return environment != null && environment.acceptsProfiles(Profiles.of("prod"));
    }

    private boolean breakGlassName(Authentication authentication) {
        OidcSecurityProperties properties = oidcProperties == null ? null : oidcProperties.getIfAvailable();
        // OIDC の認証の名前は IdP の subject のことがあるため、主体の username で比べる
        String username = authentication.getPrincipal() instanceof com.ses.config.LoginUser principal
                ? principal.getUsername() : authentication.getName();
        return properties != null && properties.isBreakGlassUsername(username);
    }
}
