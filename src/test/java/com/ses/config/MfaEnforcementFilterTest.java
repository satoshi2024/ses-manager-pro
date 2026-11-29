package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.impl.DefaultMfaRequirementPolicy;
import jakarta.servlet.DispatcherType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-D A2: 第二要素の強制は「必須の主体に、本人の証拠が無ければ止める」。印の有無・session の有無・別の主体の証拠のどれでも
 * 飛び越せない。allow-list は完全一致。
 */
class MfaEnforcementFilterTest {

    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");
    private static final List<SimpleGrantedAuthority> ADMIN = List.of(new SimpleGrantedAuthority("ROLE_管理者"));

    private final MfaService mfaService = mock(MfaService.class);
    private final MfaEnforcementFilter filter = new MfaEnforcementFilter();

    @BeforeEach
    void setUp() {
        when(mfaService.isRequired(any())).thenAnswer(
                call -> "bg-operator".equals(((Authentication) call.getArgument(0)).getName()));
        ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
        properties.setEnabled(true);
        properties.setExpiresAt("2026-11-13T20:00:00+09:00");
        ProductionBootstrapMode mode = new ProductionBootstrapMode(properties, true, Clock.fixed(NOW, ZoneOffset.UTC),
                ProductionBootstrapModeTest.notCompletedLatch());
        mode.validateAtStartup();
        filter.setCollaborators(provider(new DefaultMfaRequirementPolicy(mfaService, mode)), provider(mfaService),
                provider(Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 必須の主体は本人の証拠があれば通り無ければ印の有無に依らず止まる() throws Exception {
        Authentication operator = local(1L, "bg-operator");
        for (MockHttpSession session : List.of(new MockHttpSession(), pending(1L, NOW.plusSeconds(60)),
                withEvidence(pending(1L, NOW.plusSeconds(60)), 2L, "default"),
                withEvidence(pending(1L, NOW.plusSeconds(60)), 1L, "other-tenant"), withLegacyMarks())) {
            assertThat(run(operator, "GET", "/api/engineers", session).getStatus()).isEqualTo(403);
            assertThat(run(operator, "GET", "/dashboard", session).getRedirectedUrl()).isNotNull();
        }
        // 対照: 本人の証拠があれば、印が残っていても通る
        assertPassed(run(operator, "GET", "/api/engineers", withEvidence(new MockHttpSession(), 1L, "default")));
        assertPassed(run(operator, "GET", "/api/engineers", withEvidence(pending(1L, NOW.plusSeconds(60)), 1L, "default")));
        // 対照: 必須でない local の主体と OIDC の主体は、従来どおり証拠なしで通る
        assertPassed(run(local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()));
        assertPassed(run(oidc(4L, "bg-operator"), "GET", "/api/engineers", new MockHttpSession()));
    }

    @Test
    void 認証があるのにsessionが無い要求や破棄されたsessionの要求は401にする() throws Exception {
        for (Authentication subject : List.of(local(1L, "bg-operator"), local(3L, "operator"), oidc(4L, "someone"))) {
            assertThat(run(subject, "GET", "/api/engineers", null).getStatus()).isEqualTo(401);
            assertThat(run(subject, "GET", "/dashboard", null).getRedirectedUrl()).isEqualTo("/login?sessionExpired");
            MockHttpSession invalidated = withEvidence(new MockHttpSession(), 1L, "default");
            invalidated.invalidate();
            assertThat(run(subject, "GET", "/api/engineers", invalidated).getStatus()).isEqualTo(401);
            // 判定の途中で破棄された session
            assertThat(run(subject, "GET", "/api/engineers", new BrokenSession()).getStatus()).isEqualTo(401);
        }
        // 対照: 未認証の要求は、session が無くても従来どおり素通しする（認可は後段が判定する）
        assertPassed(run(null, "GET", "/api/engineers", null));
    }

    @Test
    void 第二要素の前でも通す入口は完全一致でmethodも見る() throws Exception {
        Authentication operator = local(1L, "bg-operator");
        MockHttpSession session = pending(1L, NOW.plusSeconds(60));
        String[][] allowed = {{"GET", "/mfa/setup"}, {"HEAD", "/mfa/setup"}, {"GET", "/mfa/challenge"},
                {"GET", "/api/security/mfa/status"}, {"POST", "/api/security/mfa/setup"},
                {"POST", "/api/security/mfa/enable"}, {"POST", "/api/security/mfa/verify"}, {"GET", "/logout"},
                {"GET", "/css/common.css"}, {"GET", "/js/modules/mfa.js"}, {"GET", "/lib/bootstrap/bootstrap.min.css"}};
        for (String[] entry : allowed) {
            assertPassed(run(operator, entry[0], entry[1], session));
        }
        String[][] denied = {{"GET", "/mfa/"}, {"GET", "/mfa/other"}, {"GET", "/mfa/setup/x"}, {"POST", "/mfa/setup"},
                {"GET", "/security/settings"}, {"GET", "/api/security/sessions"}, {"POST", "/api/security/step-up"},
                {"POST", "/api/security/mfa/recovery-codes"}, {"GET", "/api/security/mfa/setup"},
                {"POST", "/api/security/mfa/1/reset"}, {"GET", "/api/security/mfa/status/x"}, {"POST", "/css/common.css"},
                {"GET", "/password/change"}, {"PUT", "/api/profile/password"}};
        for (String[] entry : denied) {
            MockHttpServletResponse response = run(operator, entry[0], entry[1], session);
            assertThat(response.getHeader("X-Test-Passed")).as("%s %s", entry[0], entry[1]).isNull();
        }
        // ERROR dispatch は従来どおり通す
        MockHttpServletRequest error = new MockHttpServletRequest("GET", "/error");
        error.setSession(session);
        error.setDispatcherType(DispatcherType.ERROR);
        MockFilterChain chain = new MockFilterChain();
        SecurityContextHolder.getContext().setAuthentication(operator);
        filter.doFilter(error, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void 第二要素の前のsessionは期限を過ぎたら破棄し期限の無いsessionは入口も通さない() throws Exception {
        Authentication operator = local(1L, "bg-operator");
        MockHttpSession expired = pending(1L, NOW);
        assertThat(run(operator, "POST", "/api/security/mfa/verify", expired).getStatus()).isEqualTo(401);
        assertThat(expired.isInvalid()).isTrue();

        // login の完了の途中（印を立てる前）。通さないが、並行する login の session は壊さない
        MockHttpSession unbound = new MockHttpSession();
        assertThat(run(operator, "POST", "/api/security/mfa/setup", unbound).getStatus()).isEqualTo(403);
        assertThat(run(operator, "GET", "/mfa/challenge", unbound).getRedirectedUrl()).isEqualTo("/login?sessionExpired");
        assertPassed(run(operator, "GET", "/login", unbound));
        assertThat(unbound.isInvalid()).isFalse();
        MockHttpSession others = pending(2L, NOW.plusSeconds(60));
        assertThat(run(operator, "POST", "/api/security/mfa/setup", others).getStatus()).isEqualTo(403);

        // 対照: 期限の内なら入口を通す
        assertPassed(run(operator, "POST", "/api/security/mfa/verify", pending(1L, NOW.plusMillis(1))));
    }

    @Test
    void bootstrapはパスワードの変更の後に第二要素を求め登録の状態で画面を選ぶ() throws Exception {
        Authentication admin = local(1L, "admin");
        MockHttpSession changeRequired = pending(1L, NOW.plusSeconds(60));
        changeRequired.setAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
        assertPassed(run(admin, "PUT", "/api/profile/password", changeRequired));

        MockHttpSession changed = pending(1L, NOW.plusSeconds(60));
        assertThat(run(admin, "GET", "/user/list", changed).getRedirectedUrl()).isEqualTo("/mfa/setup");
        assertThat(run(admin, "GET", "/api/users", changed).getStatus()).isEqualTo(403);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        assertThat(run(admin, "GET", "/user/list", changed).getRedirectedUrl()).isEqualTo("/mfa/challenge");
        assertPassed(run(admin, "POST", "/api/security/mfa/enable", changed));
        assertPassed(run(admin, "GET", "/user/list", withEvidence(changed, 1L, "default")));
        // OIDC で入った同じ利用者には、local の第二要素を求めない
        assertPassed(run(oidc(1L, "admin"), "GET", "/api/users", new MockHttpSession()));
    }

    @Test
    void 判定の部品の無いsliceでは印のあるsessionだけを止める() throws Exception {
        MfaEnforcementFilter bare = new MfaEnforcementFilter();
        MockHttpSession marked = new MockHttpSession();
        marked.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
        assertThat(run(bare, local(1L, "bg-operator"), "GET", "/api/engineers", marked).getStatus()).isEqualTo(403);
        assertPassed(run(bare, local(1L, "bg-operator"), "GET", "/api/engineers", new MockHttpSession()));
    }

    /** 必須かどうかは主体だけで決まる（1か所）。 */
    @Test
    void 必須の判定は緊急の口座とbootstrapのlocalの主体だけである() {
        MfaRequirementPolicy withoutBootstrap = new DefaultMfaRequirementPolicy(mfaService, null);
        assertThat(withoutBootstrap.requirementFor(local(1L, "bg-operator")))
                .isEqualTo(MfaRequirementPolicy.Requirement.BEFORE_PASSWORD_CHANGE);
        assertThat(withoutBootstrap.requirementFor(local(1L, "admin"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(local(1L, "operator"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(oidc(1L, "bg-operator"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(null)).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
    }

    private static final class BrokenSession extends MockHttpSession {
        @Override
        public Object getAttribute(String name) {
            throw new IllegalStateException("invalidated concurrently");
        }
    }

    private static MockHttpSession pending(Long userId, Instant deadline) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(userId, deadline));
        return session;
    }

    private static MockHttpSession withEvidence(MockHttpSession session, Long userId, String tenantId) {
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(userId, tenantId, MfaEvidenceMethod.TOTP, NOW));
        return session;
    }

    private static MockHttpSession withLegacyMarks() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE, 1L);
        return session;
    }

    private static void assertPassed(MockHttpServletResponse response) {
        assertThat(response.getHeader("X-Test-Passed")).isEqualTo("true");
    }

    private MockHttpServletResponse run(Authentication authentication, String method, String uri, MockHttpSession session)
            throws Exception {
        return run(filter, authentication, method, uri, session);
    }

    private static MockHttpServletResponse run(MfaEnforcementFilter filter, Authentication authentication, String method,
                                               String uri, MockHttpSession session) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        if (session != null) {
            request.setSession(session);
        }
        SecurityContextHolder.clearContext();
        if (authentication != null) {
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        if (chain.getRequest() != null) {
            response.setHeader("X-Test-Passed", "true");
        }
        return response;
    }

    private static Authentication local(Long userId, String username) {
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user(userId, username), ADMIN, "default"), null,
                ADMIN);
    }

    private static Authentication oidc(Long userId, String username) {
        OidcIdToken idToken = OidcIdToken.withTokenValue("t").subject("s").issuer("https://idp.invalid/t").issuedAt(NOW)
                .expiresAt(NOW.plusSeconds(300)).build();
        OidcLoginUser principal = new OidcLoginUser(user(userId, username), new DefaultOidcUser(ADMIN, idToken), ADMIN, true);
        return new OAuth2AuthenticationToken(principal, ADMIN, "oidc");
    }

    private static SysUser user(Long userId, String username) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
