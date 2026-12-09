package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.test.DisableDefaultTenantTestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.MultiValueMap;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ENT-AUTH-F1 裁定1・3・4・7: ログインの方式 OIDC の本番の組み合わせ（{@code prod} の profile・本物の起動時検査・実際の filter の鎖）。
 * 本物の {@link ProductionSecurityConfigurationValidator} が、起動の前に入れた OIDC でログインできる日常の管理者2名・緊急の口座1つ
 * （{@code sql/ent-auth-f1-oidc-mode-h2.sql}）で通る。login の画面の日常の入口は企業の SSO だけで、日常の管理者のパスワードの
 * login は開かない。IdP が多要素を保証した OIDC の管理者は、直前の確認（LOCAL の方式だけ）なしに1名で機能を開ける（OIDC の流れは変えない）。
 *
 * <p>新しい context にする理由と、方式から導く値の確かめ方は {@link LocalLoginModeProductionIntegrationTest} と同じ。IdP との往復は
 * 行わない（{@link OidcLoginTestSupport}。主体は context の {@link OidcLoginUserService} が作る）。ENT-PKCE の試験だけは、login の入口と
 * IdP からの戻りを実際の filter の鎖に通し、IdP の token endpoint の代わりに socket を開かない request factory が応答する。</p>
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:ent_auth_f1_oidc_mode;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "spring.sql.init.data-locations=classpath:sql/dummy.sql,classpath:sql/permission-group-seed-h2.sql,"
                + "classpath:sql/ent-auth-f1-oidc-mode-h2.sql",
        "app.backup-quiesce.enabled=false",
        "app.security.login-mode=OIDC",
        // application-prod.yml と同じ式（import した application-test.yml の値を使わない）
        "app.security.oidc.enabled=${app.security.login-modes.${app.security.login-mode}.oidc:false}",
        "app.security.oidc.local-login-enabled=${app.security.login-modes.${app.security.login-mode}.local:false}",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.require-mfa-assurance=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.issuer-uri=" + OidcLoginModeProductionIntegrationTest.ISSUER,
        "app.security.oidc.authorization-uri=https://idp.invalid/ent-auth-f1-oidc/authorize",
        "app.security.oidc.token-uri=https://idp.invalid/ent-auth-f1-oidc/token",
        "app.security.oidc.jwk-set-uri=https://idp.invalid/ent-auth-f1-oidc/jwks",
        "app.security.oidc.user-info-uri=https://idp.invalid/ent-auth-f1-oidc/userinfo",
        "app.security.oidc.client-id=ent-auth-f1-oidc-client",
        "app.security.oidc.client-secret=ent-auth-f1-oidc-secret",
        "app.security.oidc.break-glass-usernames=f1-oidc-emergency",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.enabled=true",
        "app.security.session.allow-untracked-sessions=false",
        "app.security.session.hash-key=test-production-session-hash-key-0001",
        "app.security.trusted-proxies=10.0.0.0/24",
        // import した application-test.yml の節流の上限（共有の context 向けの大きな値）は本番の範囲の外のため、本番の範囲の値にする
        "app.security.login-throttle.account-per-source=10",
        "app.security.login-throttle.per-source=300",
        "app.security.login-throttle.per-source-restricted=30",
        "app.digital-invoice.provider=none",
        "app.batch.token-secret=test-batch-token-hmac-secret",
        "compliance.gate.credential-crypto.current-key-version=v1",
        "compliance.gate.credential-crypto.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE",
        "compliance.gate.fingerprint-keys.default.current-key-version=v1",
        "compliance.gate.fingerprint-keys.default.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE",
        "certification.number-crypto.current-key-version=v1",
        "certification.number-crypto.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE"
})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@DisableDefaultTenantTestContext
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OidcLoginModeProductionIntegrationTest {

    static final String ISSUER = "https://idp.invalid/ent-auth-f1-oidc";
    private static final String OPS_A = "f1-oidc-ops-a";
    private static final String OPS_B = "f1-oidc-ops-b";
    private static final Map<String, Object> AMR_MFA = Map.of("amr", List.of("pwd", "mfa"));

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;
    /** token の交換の client（ENT-PKCE の試験だけが、socket を開かない実物の client へ委ねる）。 */
    @MockitoBean
    private OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenResponseClient;
    @MockitoBean
    private ProductionSchemaVersionGuard productionSchemaVersionGuard;
    @MockitoBean
    private BackupQuiesceProductionValidator backupQuiesceProductionValidator;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ConfigurableEnvironment environment;
    @Autowired
    private OidcSecurityProperties oidcSecurityProperties;
    @Autowired
    private ProductionSecurityConfigurationValidator securityValidator;
    @Autowired
    private ProductionBootstrapCompletionLatch completionLatch;
    @Autowired
    private OidcLoginUserService oidcLoginUserService;
    @Autowired
    private LoginSuccessHandler loginSuccessHandler;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 方式から導いた値はimportした試験の設定に上書きされていない() {
        assertThat(environment.getProperty(LoginMode.PROPERTY)).isEqualTo("OIDC");
        assertThat(oidcSecurityProperties.isEnabled()).as("application-test.yml は false").isTrue();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).as("application-test.yml は true").isFalse();
        for (String key : List.of("app.security.oidc.enabled", "app.security.oidc.local-login-enabled")) {
            PropertySource<?> effective = environment.getPropertySources().stream().filter(source -> source.containsProperty(key))
                    .findFirst().orElseThrow();
            assertThat(effective.getName()).as(key).doesNotContain("application-test.yml");
            assertThat(String.valueOf(effective.getProperty(key))).as(key).contains("app.security.login-modes.");
        }
    }

    @Test
    void 本物の起動時検査が日常の管理者2名と緊急の口座1つで通りlogin画面の日常の入口は企業のSSOだけ() throws Exception {
        clock.reset();
        assertThat(Mockito.mockingDetails(securityValidator).isMock()).isFalse();
        assertThat(completionLatch.findCompletedAt()).isPresent();
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> {
            assertThat(check.satisfied()).as(check.condition().name()).isTrue();
            assertThat(check.count()).as(check.condition().name()).isEqualTo(check.required());
        });
        assertThat(securityValidator.countUnenrolledAdministrators()).as("OIDC の方式は数えない").isZero();

        MockHttpServletResponse login = response(get("/login").accept(MediaType.TEXT_HTML), new MockHttpSession());
        assertThat(login.getContentAsString(StandardCharsets.UTF_8)).contains("/oauth2/authorization/")
                .doesNotContain("name=\"password\"").doesNotContain("id=\"login-activation-link\"");
        // 日常の管理者のパスワードの login は開かない（OIDC の方式は通常の local login を無効にする）
        MockHttpServletResponse refused = response(post("/login").param("username", OPS_A).param("password", "not-a-hash")
                .with(csrf()), new MockHttpSession());
        assertThat(refused.getRedirectedUrl()).doesNotContain("/mfa/").contains("/login");
    }

    @Test
    void IdPが多要素を保証したOIDCの管理者は直前の確認なしに1名で機能を開ける() throws Exception {
        clock.reset();
        MockHttpSession session = new MockHttpSession();
        completeLogin(session, OidcLoginTestSupport.authentication((OidcLoginUser) oidcLoginUserService.loadUser(
                OidcLoginTestSupport.userRequest(ISSUER, "f1-oidc-subject-" + OPS_A, AMR_MFA))));
        // 15分を過ぎても OIDC の session には確認を求めない（OIDC の流れは変えない）
        clock.advance(Duration.ofMinutes(20));
        JsonNode preview = data(response(post("/api/feature-enablement/units/NF03/open-preview").with(csrf()), session));
        assertThat(preview.get("allowed").asBoolean()).isTrue();
        MockHttpServletResponse opened = response(post("/api/feature-enablement/units/NF03/open").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":" + preview.get("version").asInt()
                        + ",\"operationFingerprint\":\"" + preview.get("operationFingerprint").asText()
                        + "\",\"reason\":\"OIDC の方式の結合試験\",\"acknowledged\":true}"), session);
        assertThat(opened.getStatus()).as(opened.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        assertThat(opened.getHeader("X-SES-Error-Code")).isNull();
        // NF07 の privacy-admin は OIDC でログインできる管理者（外部 ID の連携）で数える
        JsonNode evaluation = data(response(post("/api/feature-enablement/units/NF07_RETENTION/evaluate").with(csrf()), session));
        List<String> privacyChecks = new java.util.ArrayList<>();
        evaluation.get("checks").forEach(check -> {
            if (check.get("code").asText().startsWith("privacyAdmins.")) {
                privacyChecks.add(check.get("code").asText() + "=" + check.get("status").asText());
            }
        });
        assertThat(privacyChecks).containsExactly("privacyAdmins.valid=SATISFIED");
    }

    /**
     * ENT-BREAKGLASS-UI の独立 review（6f7cab34）P3-5: シングルサインオンの方式の日常の管理者2名が、HTTP（controller・直前の確認の
     * interceptor・{@code AdministratorOperationService}）を通して、緊急の口座の登録し直しを申請・承認でき、出たコードを設定コードの入口が
     * 受け付ける。IdP が多要素を保証した OIDC の session には、15分を過ぎても確認コードを求めない（{@code IDP_MFA}）。
     */
    @Test
    void シングルサインオンの方式の管理者2名がHTTPで緊急の口座の登録し直しを申請し承認できる() throws Exception {
        clock.reset();
        MockHttpSession opsA = oidcSession(OPS_A);
        MockHttpSession opsB = oidcSession(OPS_B);
        Long emergencyId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'f1-oidc-emergency'", Long.class);
        clock.advance(Duration.ofMinutes(20));

        MockHttpServletResponse requested = response(post("/api/security/break-glass/account-resets").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"targetUserId\":" + emergencyId
                        + ",\"reason\":\"OIDC の方式の登録し直し\",\"correlationId\":\"CHG-OIDC-1\"}"), opsA);
        long incidentId = data(requested).asLong();
        assertThat(requested.getHeader("X-SES-Error-Code")).isNull();
        assertThat(response(post("/api/security/break-glass/account-resets/" + incidentId + "/approve").with(csrf()), opsA)
                .getStatus()).as("起票者は承認できない").isEqualTo(409);

        MockHttpServletResponse approved = response(post("/api/security/break-glass/account-resets/" + incidentId + "/approve")
                .with(csrf()), opsB);
        JsonNode issued = data(approved);
        assertThat(approved.getHeader("X-SES-Error-Code")).isNull();
        String code = issued.get("code").asText();
        assertThat(issued.get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
        assertThat(issued.get("path").asText()).isEqualTo("/activate#" + code);
        assertThat(jdbc.queryForObject("SELECT status FROM t_break_glass_incident WHERE id = ?", String.class, incidentId))
                .isEqualTo("CLOSED");
        JsonNode listed = null;
        for (JsonNode row : data(response(get("/api/security/break-glass/incidents"), opsA)).get("records")) {
            if (row.get("id").asLong() == incidentId) {
                listed = row;
            }
        }
        assertThat(listed).as("一覧の行").isNotNull();
        assertThat(listed.get("status").asText()).isEqualTo("ISSUED");
        assertThat(listed.get("codeState").asText()).as("出したコードは未使用").isEqualTo("UNUSED");

        // 設定コードの入口（シングルサインオンの方式でも開く）が、登録し直しのコードを受け付ける
        JsonNode state = data(response(post("/api/auth/activation/inspect").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\"}"), new MockHttpSession()));
        assertThat(state.get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
        assertThat(state.get("needsCurrentPassword").asBoolean()).isFalse();
    }

    /**
     * ENT-PKCE: 実際の filter の鎖で、login の入口（{@code /oauth2/authorization}）が作った PKCE の code_verifier が HTTP session に残り、
     * IdP からの戻り（{@code /login/oauth2/code}）の token の交換の form に載る。その code_verifier の S256 が、IdP へ送った
     * code_challenge と一致する。registration は本物の設定（{@link OidcClientRegistrationConfiguration}）で作り、token の交換は本物の
     * client に socket を開かない request factory を差して、IdP が invalid_grant で断った形にする（IdP へは通信しない）。
     */
    @Test
    void loginの入口で作ったPKCEのcode_verifierはsessionに残りIdPからの戻りのtokenの交換のformに載る() throws Exception {
        ClientRegistration registration = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(oidcSecurityProperties).findByRegistrationId("enterprise");
        Mockito.when(clientRegistrationRepository.findByRegistrationId("enterprise")).thenReturn(registration);
        AtomicReference<MockClientHttpRequest> sent = new AtomicReference<>();
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> client =
                OidcClientRegistrationConfiguration.tokenResponseClient((uri, method) -> {
                    MockClientHttpRequest request = new MockClientHttpRequest(method, uri);
                    MockClientHttpResponse response = new MockClientHttpResponse(
                            "{\"error\":\"invalid_grant\"}".getBytes(StandardCharsets.UTF_8), HttpStatus.BAD_REQUEST);
                    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    request.setResponse(response);
                    sent.set(request);
                    return request;
                });
        Mockito.when(tokenResponseClient.getTokenResponse(Mockito.any()))
                .thenAnswer(invocation -> client.getTokenResponse(invocation.getArgument(0)));
        MockHttpSession session = new MockHttpSession();

        MockHttpServletResponse authorize = response(get("/oauth2/authorization/enterprise"), session);

        assertThat(authorize.getStatus()).isEqualTo(302);
        assertThat(authorize.getRedirectedUrl()).startsWith("https://idp.invalid/ent-auth-f1-oidc/authorize?");
        MultiValueMap<String, String> query = UriComponentsBuilder.fromUriString(authorize.getRedirectedUrl()).build()
                .getQueryParams();
        String challenge = query.getFirst("code_challenge");
        assertThat(challenge).as("code_challenge").isNotBlank();
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(query).containsKey("nonce").doesNotContainKey("code_verifier");
        String state = UriUtils.decode(query.getFirst("state"), StandardCharsets.UTF_8);

        MockHttpServletResponse callback = response(get("/login/oauth2/code/enterprise")
                .param("code", "code-1").param("state", state), session);

        assertThat(callback.getRedirectedUrl()).as("IdP が断った交換は OIDC の失敗の画面へ").endsWith("/login?oidcError");
        MockClientHttpRequest exchange = sent.get();
        assertThat(exchange).as("IdP の token endpoint への交換").isNotNull();
        assertThat(exchange.getURI().toString()).isEqualTo("https://idp.invalid/ent-auth-f1-oidc/token");
        assertThat(exchange.getHeaders().getFirst("Authorization")).as("client_secret_basic").isEqualTo("Basic "
                + java.util.Base64.getEncoder().encodeToString("ent-auth-f1-oidc-client:ent-auth-f1-oidc-secret"
                .getBytes(StandardCharsets.UTF_8)));
        MultiValueMap<String, String> form = OidcClientRegistrationConfigurationTest.formParameters(
                exchange.getBodyAsString(StandardCharsets.UTF_8));
        assertThat(form.get("code_verifier")).as("code_verifier").hasSize(1);
        assertThat(OidcClientRegistrationConfigurationTest.s256(form.getFirst("code_verifier")))
                .as("交換の code_verifier の S256 は、認可の要求の code_challenge").isEqualTo(challenge);
        assertThat(form.toSingleValueMap()).containsEntry("grant_type", "authorization_code").containsEntry("code", "code-1")
                .containsEntry("redirect_uri", UriUtils.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8))
                .doesNotContainKeys("client_secret", "client_id");
    }

    // ---------------------------------------------------------------- helper

    /** IdP が多要素を保証した OIDC の login を終えた session。 */
    private MockHttpSession oidcSession(String username) throws Exception {
        MockHttpSession session = new MockHttpSession();
        completeLogin(session, OidcLoginTestSupport.authentication((OidcLoginUser) oidcLoginUserService.loadUser(
                OidcLoginTestSupport.userRequest(ISSUER, "f1-oidc-subject-" + username, AMR_MFA))));
        return session;
    }

    /** 実際の login の完了と同じ処理（{@link LoginSuccessHandler}）を通し、認証を session に置く。 */
    private void completeLogin(MockHttpSession session, Authentication authentication) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/enterprise");
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-Proto", "https");
        request.setSession(session);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try {
            loginSuccessHandler.onAuthenticationSuccess(request, new MockHttpServletResponse(), authentication);
        } finally {
            SecurityContextHolder.clearContext();
        }
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
    }

    private MockHttpServletResponse response(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.session(session).with(request1 -> {
            request1.setRemoteAddr("10.0.0.5");
            request1.addHeader("X-Forwarded-Proto", "https");
            return request1;
        })).andReturn().getResponse();
        SecurityContextHolder.clearContext();
        return response;
    }
}
