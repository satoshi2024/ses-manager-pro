package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.SecondFactorAccess;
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
    private ProductionBootstrapMode bootstrapMode;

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
        bootstrapMode = mode;
        use(new DefaultMfaRequirementPolicy(mfaService, mode));
    }

    /** 判定の部品だけを替える（順序・入口・確かめられない時の扱いは、本番と同じ SecondFactorAccess）。 */
    private void use(MfaRequirementPolicy policy) {
        filter.setCollaborators(provider(new SecondFactorAccess(policy, mfaService, bootstrapMode, true)),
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
        assertOnlyTheChangeEntryPasses(admin, changeRequired);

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

    /**
     * B1・B2: 判定の部品だけを「一般の利用者」に替えた時の順序。未登録の人は変更の入口だけ → 登録、登録済みの人は確認の入口だけ。登録の
     * 有無を確かめられない人には、変更をさせない。
     */
    @Test
    void 一般の利用者は登録の有無で順序が決まりどちらの間も業務へ通さない() throws Exception {
        use(subject -> MfaRequirementPolicy.Requirement.LOCAL_USER);
        Authentication user = local(3L, "operator");
        MockHttpSession session = pending(3L, NOW.plusSeconds(60));
        session.setAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
        assertOnlyTheChangeEntryPasses(user, session);

        when(mfaService.isConfigured(3L)).thenReturn(true);
        assertOnlyTheSecondFactorPasses(user, session, "/mfa/challenge");
        when(mfaService.isConfigured(3L)).thenThrow(new IllegalStateException("DB"));
        assertOnlyTheSecondFactorPasses(user, session, "/mfa/setup");

        session.removeAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE);
        org.mockito.Mockito.doReturn(false).when(mfaService).isConfigured(3L);
        assertOnlyTheSecondFactorPasses(user, session, "/mfa/setup");
        // 本人の証拠があれば通り、変更が残っていれば次の filter が止める
        assertPassed(run(user, "GET", "/api/engineers", withEvidence(session, 3L, "default")));
        // 期限の印の無い session は、変更の入口も通さない
        MockHttpSession unbound = new MockHttpSession();
        unbound.setAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
        assertThat(run(user, "PUT", "/api/profile/password", unbound).getStatus()).isEqualTo(403);
    }

    /** B8: 判定の部品が答えない・主体が分からない・登録の部品が無い時は、必須でないとしない。 */
    @Test
    void 確かめられない主体は必須でないとしない() throws Exception {
        use(subject -> null);
        assertThat(run(local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()).getStatus()).isEqualTo(403);
        use(subject -> MfaRequirementPolicy.Requirement.NONE);
        Authentication unexpected = UsernamePasswordAuthenticationToken.authenticated("operator", null, ADMIN);
        assertThat(run(unexpected, "GET", "/api/engineers", new MockHttpSession()).getStatus()).isEqualTo(403);
        // 対照: 分かる主体で、部品が「必須でない」と答えれば通る
        assertPassed(run(local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()));

        use(new DefaultMfaRequirementPolicy((MfaService) null, null));
        assertThat(run(local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()).getStatus()).isEqualTo(403);
        use(null);
        assertThat(run(local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()).getStatus()).isEqualTo(403);
        assertPassed(run(oidc(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()));
    }

    private void assertOnlyTheChangeEntryPasses(Authentication subject, MockHttpSession session) throws Exception {
        for (String[] entry : new String[][]{{"PUT", "/api/profile/password"}, {"GET", "/password/change"},
                {"HEAD", "/password/change"}, {"GET", "/logout"}, {"POST", "/logout"}, {"GET", "/login"}}) {
            assertPassed(run(subject, entry[0], entry[1], session));
        }
        for (String[] entry : new String[][]{{"GET", "/api/engineers"}, {"POST", "/api/security/mfa/setup"},
                {"POST", "/api/security/mfa/enable"}, {"POST", "/api/security/mfa/verify"}, {"GET", "/api/security/mfa/status"},
                {"POST", "/api/profile/password"}, {"GET", "/api/profile/password"}}) {
            MockHttpServletResponse refused = run(subject, entry[0], entry[1], session);
            assertThat(refused.getStatus()).as("%s %s", entry[0], entry[1]).isEqualTo(403);
            assertThat(refused.getContentAsString()).contains("パスワードの変更が必要です");
        }
        for (String uri : List.of("/dashboard", "/mfa/setup", "/mfa/challenge")) {
            assertThat(run(subject, "GET", uri, session).getRedirectedUrl()).as(uri).isEqualTo("/password/change");
        }
    }

    private void assertOnlyTheSecondFactorPasses(Authentication subject, MockHttpSession session, String page) throws Exception {
        assertPassed(run(subject, "POST", "/api/security/mfa/verify", session));
        assertPassed(run(subject, "GET", "/mfa/challenge", session));
        assertPassed(run(subject, "POST", "/logout", session));
        assertThat(run(subject, "PUT", "/api/profile/password", session).getStatus()).isEqualTo(403);
        assertThat(run(subject, "GET", "/password/change", session).getRedirectedUrl()).isEqualTo(page);
        assertThat(run(subject, "GET", "/api/engineers", session).getStatus()).isEqualTo(403);
        assertThat(run(subject, "GET", "/dashboard", session).getRedirectedUrl()).isEqualTo(page);
    }

    /** B8: 本番で判定の部品・登録の状態を確かめられない時は、local の主体を通さない。OIDC と匿名は従来どおり。 */
    @Test
    void 本番で判定の部品が無ければlocalの主体を通さない() throws Exception {
        MfaEnforcementFilter bare = new MfaEnforcementFilter();
        bare.setEnvironment(new org.springframework.mock.env.MockEnvironment().withProperty("spring.profiles.active", "prod"));
        assertThat(run(bare, local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()).getStatus()).isEqualTo(403);
        assertPassed(run(bare, oidc(4L, "operator"), "GET", "/api/engineers", new MockHttpSession()));
        assertPassed(run(bare, null, "GET", "/api/engineers", null));
        // 対照: 本番でない構成（slice の試験）では、印のある session だけを止める
        MfaEnforcementFilter slice = new MfaEnforcementFilter();
        slice.setEnvironment(new org.springframework.mock.env.MockEnvironment());
        assertPassed(run(slice, local(3L, "operator"), "GET", "/api/engineers", new MockHttpSession()));
    }

    /** 必須かどうかは主体だけで決まる（1か所）。 */
    @Test
    void 必須の判定は緊急の口座とbootstrapのlocalの主体だけである() {
        MfaRequirementPolicy withoutBootstrap = new DefaultMfaRequirementPolicy(mfaService, null);
        assertThat(withoutBootstrap.requirementFor(local(1L, "bg-operator")))
                .isEqualTo(MfaRequirementPolicy.Requirement.BREAK_GLASS);
        assertThat(withoutBootstrap.requirementFor(local(1L, "admin"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(local(1L, "operator"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(oidc(1L, "bg-operator"))).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(withoutBootstrap.requirementFor(null)).isEqualTo(MfaRequirementPolicy.Requirement.NONE);
        assertThat(new DefaultMfaRequirementPolicy(mfaService, bootstrapMode).requirementFor(local(1L, "admin")))
                .isEqualTo(MfaRequirementPolicy.Requirement.BOOTSTRAP);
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
