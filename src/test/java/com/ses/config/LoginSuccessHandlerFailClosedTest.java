package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.service.AuditLogService;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.StaleLoginCredentialException;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-A3（micro review N1）: login の完了の処理は、どこで例外になっても session を使えない状態にして終える（fail-closed）。
 *
 * <p>認証 filter は handler の前に認証を session へ置き、handler は途中で永続 session を登録する。その後の処理（失敗回数の消去・
 * bootstrap／初回変更／MFA の印）の途中で例外になると、応答は 500 でも、印の無い（制限されない）追跡済みの session が cookie に残った。
 */
class LoginSuccessHandlerFailClosedTest {

    private final AccountLockService accountLockService = mock(AccountLockService.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final PersistentSessionService persistentSessionService = mock(PersistentSessionService.class);
    private final BreakGlassService breakGlassService = mock(BreakGlassService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final OidcSecurityProperties oidcSecurityProperties = new OidcSecurityProperties();
    private final SecurityContextRepository contextRepository = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());

    private LoginSuccessHandler handler;

    @BeforeEach
    void setUp() {
        oidcSecurityProperties.setBreakGlassUsernames(Set.of("bg-operator"));
        handler = new LoginSuccessHandler(accountLockService, mfaService, persistentSessionService, oidcSecurityProperties,
                breakGlassService);
        ReflectionTestUtils.setField(handler, "auditLogService", auditLogService);
        ReflectionTestUtils.setField(handler, "productionBootstrapMode", activeBootstrap());
        resetCollaborators();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    /** どの協力者が例外になっても、session・認証・永続 session の登録を残さず、元の例外をそのまま投げる。 */
    @Test
    void loginの完了の途中のどの例外でもsessionと認証を残さずそのまま投げる() {
        Map<String, Consumer<RuntimeException>> failures = new LinkedHashMap<>();
        failures.put("register", this::failRegister);
        failures.put("onLoginSuccess", failure -> doThrow(failure).when(accountLockService).onLoginSuccess(anyString()));
        failures.put("mfa.isRequired", failure -> doThrow(failure).when(mfaService).isRequired(any()));
        for (String username : List.of("admin", "ops-user", "bg-operator")) {
            for (Map.Entry<String, Consumer<RuntimeException>> entry : failures.entrySet()) {
                if (entry.getKey().equals("onLoginSuccess") && !username.equals("ops-user")) {
                    // 第二要素が必須の主体は、第一要素の成功だけでは失敗回数を消さない（SecondFactorLoginServiceTest が完了の側を見る）
                    continue;
                }
                assertFailsClosed(username + "/" + entry.getKey(), localLogin(username, 1), entry.getValue());
            }
        }
        assertFailsClosed("bootstrap/mfa.isConfigured", localLogin("admin", 0),
                failure -> doThrow(failure).when(mfaService).isConfigured(any()));
        assertFailsClosed("break-glass/bindSession", localLogin("bg-operator", 0),
                failure -> doThrow(failure).when(breakGlassService).bindSession(any(), any()));
        assertFailsClosed("ops-user/audit", localLogin("ops-user", 0), failure -> doThrow(failure).when(auditLogService)
                .record(anyString(), anyString(), anyString(), anyInt(), anyString(), anyBoolean()));
        assertFailsClosed("oidc/onLoginSuccess", oidcLogin(),
                failure -> doThrow(failure).when(accountLockService).onLoginSuccess(anyString()));
        assertFailsClosed("oidc/register", oidcLogin(),
                this::failRegister);
    }

    /** 登録の取り消し（DB）が失敗しても、session の破棄は済んでおり、元の例外を隠さない。 */
    @Test
    void 登録の取り消しが失敗してもsessionは破棄され元の例外を投げる() throws Exception {
        IllegalStateException original = new IllegalStateException("onLoginSuccess failed");
        IllegalStateException revoke = new IllegalStateException("revoke failed");
        doThrow(original).when(accountLockService).onLoginSuccess(anyString());
        doThrow(revoke).when(persistentSessionService).revokeCurrent(any(), any(), any());
        MockHttpSession session = new MockHttpSession();

        Throwable thrown = catchThrowable(() -> login(session, localLogin("ops-user", 1)));

        assertThat(thrown).isSameAs(original);
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    /** 登録の取り消しが Error で終わっても、session の破棄は行い、元の例外を投げる。 */
    @Test
    void 登録の取り消しがErrorで終わってもsessionは破棄され元の例外を投げる() {
        IllegalStateException original = new IllegalStateException("onLoginSuccess failed");
        doThrow(original).when(accountLockService).onLoginSuccess(anyString());
        doThrow(new NoClassDefFoundError("revoke")).when(persistentSessionService).revokeCurrent(any(), any(), any());
        MockHttpSession session = new MockHttpSession();

        assertThat(catchThrowable(() -> login(session, localLogin("ops-user", 1)))).isSameAs(original);
        assertThat(session.isInvalid()).isTrue();
    }

    /** 取り消し（DB の待ち）の間も、session には認証が残っていない（取り消しは session の破棄より前に行うため）。 */
    @Test
    void 取り消しを試みる時には認証は既に消えている() {
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest request = request(session);
        Authentication authentication = localLogin("ops-user", 1);
        saveContext(request, authentication);
        doThrow(new IllegalStateException("onLoginSuccess failed")).when(accountLockService).onLoginSuccess(anyString());
        boolean[] checked = new boolean[1];
        doAnswer(invocation -> {
            assertThat(session.isInvalid()).isFalse();
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            assertThat(contextRepository.loadDeferredContext(request).get().getAuthentication()).isNull();
            assertThat(new HttpSessionSecurityContextRepository().loadDeferredContext(request).get().getAuthentication())
                    .isNull();
            checked[0] = true;
            return null;
        }).when(persistentSessionService).revokeCurrent(any(), any(), any());

        catchThrowable(() -> handler.onAuthenticationSuccess(request, new MockHttpServletResponse(), authentication));

        assertThat(checked[0]).isTrue();
        assertNothingRemains("revoke", request, session);
    }

    /** 同じ browser の再 login（前の session の追跡の属性が残る）で登録が例外になっても、前の session ごと使えなくする。 */
    @Test
    void 同じbrowserの再loginで登録が例外になれば前のsessionごと破棄する() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(PersistentSessionService.TRACKED_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "previous-hash");
        session.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        IllegalStateException original = new IllegalStateException("register failed");
        failRegister(original);

        assertThat(catchThrowable(() -> login(session, localLogin("admin", 0)))).isSameAs(original);
        assertThat(session.isInvalid()).isTrue();
    }

    /** 照合の後にパスワードが変わっていた login も、認証を request・session のどちらにも残さない（応答は /login?error）。 */
    @Test
    void 古いパスワードのloginも認証を残さない() throws Exception {
        doThrow(new StaleLoginCredentialException()).when(persistentSessionService).register(any(), any());
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest request = request(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        Authentication authentication = localLogin("ops-user", 0);
        saveContext(request, authentication);

        handler.onAuthenticationSuccess(request, response, authentication);

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error");
        assertNothingRemains("stale", request, session);
        verify(accountLockService, never()).onLoginSuccess(anyString());
    }

    /** 対照: 例外が無ければ、通常の local・bootstrap・break-glass・OIDC の login は従来どおり成立し、何も破棄しない。 */
    @Test
    void 例外が無いloginは従来どおり成立しsessionを破棄しない() throws Exception {
        Map<String, Authentication> logins = new LinkedHashMap<>();
        logins.put("/", localLogin("ops-user", 0));
        logins.put("/password/change", localLogin("admin", 1));
        logins.put("/mfa/setup", localLogin("bg-operator", 0));
        logins.put("/ ", oidcLogin());
        for (Map.Entry<String, Authentication> entry : logins.entrySet()) {
            resetCollaborators();
            MockHttpSession session = new MockHttpSession();
            MockHttpServletRequest request = request(session);
            MockHttpServletResponse response = new MockHttpServletResponse();
            saveContext(request, entry.getValue());

            handler.onAuthenticationSuccess(request, response, entry.getValue());

            assertThat(response.getRedirectedUrl()).isEqualTo(entry.getKey().trim());
            assertThat(session.isInvalid()).isFalse();
            assertThat(contextRepository.loadDeferredContext(request).get().getAuthentication()).isSameAs(entry.getValue());
            verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
            boolean secondFactorFirst = entry.getKey().equals("/password/change") || entry.getKey().equals("/mfa/setup");
            // 第一要素の成功だけで失敗回数を消さない（第二要素の必須の主体）。それ以外と OIDC は従来どおり消す
            verify(accountLockService, secondFactorFirst ? never() : org.mockito.Mockito.times(1)).onLoginSuccess(anyString());
            assertThat(session.getAttribute(com.ses.service.security.SecondFactorPending.SESSION_ATTRIBUTE) != null)
                    .as(entry.getKey()).isEqualTo(secondFactorFirst);
            if (entry.getKey().equals("/password/change")) {
                assertThat(session.getAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
                assertThat(session.getAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE))
                        .isEqualTo(Boolean.TRUE);
            }
            if (entry.getKey().equals("/mfa/setup")) {
                assertThat(session.getAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
            }
        }
    }

    // ---------------------------------------------------------------- helper

    private void assertFailsClosed(String label, Authentication authentication, Consumer<RuntimeException> stub) {
        resetCollaborators();
        IllegalStateException failure = new IllegalStateException(label);
        stub.accept(failure);
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest request = request(session);
        saveContext(request, authentication);

        Throwable thrown = catchThrowable(
                () -> handler.onAuthenticationSuccess(request, new MockHttpServletResponse(), authentication));

        assertThat(thrown).as(label).isSameAs(failure);
        assertNothingRemains(label, request, session);
        verify(persistentSessionService, org.mockito.Mockito.description(label))
                .revokeCurrent(request, authentication, "LOGIN_ABORTED");
    }

    private void assertNothingRemains(String label, HttpServletRequest request, MockHttpSession session) {
        assertThat(session.isInvalid()).as("%s: session を破棄する", label).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).as("%s: thread の認証", label).isNull();
        // 500 の error dispatch は同じ request で認証を読み直すため、request の属性にも残さない
        assertThat(contextRepository.loadDeferredContext(request).get().getAuthentication())
                .as("%s: request・session の認証", label).isNull();
    }

    private void login(MockHttpSession session, Authentication authentication) throws Exception {
        MockHttpServletRequest request = request(session);
        saveContext(request, authentication);
        handler.onAuthenticationSuccess(request, new MockHttpServletResponse(), authentication);
    }

    private static MockHttpServletRequest request(MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        request.setSession(session);
        return request;
    }

    /** 認証 filter（successfulAuthentication）と同じく、handler の前に認証を thread・request・session へ置く。 */
    private void saveContext(HttpServletRequest request, Authentication authentication) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, new MockHttpServletResponse());
    }

    /** 第二要素が必須の主体（印を渡す）とそれ以外の、どちらの登録も失敗させる。 */
    private void failRegister(RuntimeException failure) {
        doThrow(failure).when(persistentSessionService).register(any(), any());
        doThrow(failure).when(persistentSessionService).register(any(), any(), any());
    }

    private void resetCollaborators() {
        reset(accountLockService, mfaService, persistentSessionService, breakGlassService, auditLogService);
        when(breakGlassService.isLoginAllowed("bg-operator")).thenReturn(true);
        when(breakGlassService.bindSession(any(), any())).thenReturn(true);
        when(mfaService.isRequired(any())).thenAnswer(
                invocation -> "bg-operator".equals(((Authentication) invocation.getArgument(0)).getName()));
    }

    private static ProductionBootstrapMode activeBootstrap() {
        ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
        properties.setEnabled(true);
        properties.setExpiresAt("2026-11-13T20:00:00+09:00");
        ProductionBootstrapMode mode = new ProductionBootstrapMode(properties, true,
                Clock.fixed(Instant.parse("2026-11-13T09:00:00Z"), ZoneOffset.UTC),
                ProductionBootstrapModeTest.notCompletedLatch());
        mode.validateAtStartup();
        return mode;
    }

    private static Authentication localLogin(String username, int passwordChangeRequired) {
        LoginUser principal = new LoginUser(user(username, passwordChangeRequired),
                List.of(new SimpleGrantedAuthority("ROLE_管理者")), "default");
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private static Authentication oidcLogin() {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        OidcIdToken idToken = OidcIdToken.withTokenValue("fail-closed-id-token").subject("sub-1")
                .issuer("https://idp.invalid/tenant").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .build();
        OidcLoginUser principal = new OidcLoginUser(user("oidc-user", 0), new DefaultOidcUser(authorities, idToken),
                authorities);
        return new OAuth2AuthenticationToken(principal, authorities, "enterprise");
    }

    private static SysUser user(String username, int passwordChangeRequired) {
        SysUser user = new SysUser();
        user.setId(10L);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        user.setPasswordChangeRequired(passwordChangeRequired);
        return user;
    }
}
