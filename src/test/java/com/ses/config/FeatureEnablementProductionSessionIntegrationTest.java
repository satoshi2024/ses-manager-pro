package com.ses.config;

import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.entity.SysUser;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementActorPolicy;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.PersistentSessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 独立再確認 A-P1-1（feature-enablement-console design §11.2・判断点 J-04）: {@code prod} の profile の実際の
 * {@code SecurityFilterChain} で、機能の開放の API を使える session と使えない session を確かめる。
 *
 * <p>欠陥: 行為者の判定（{@link FeatureEnablementActorPolicy}）が OIDC の主体に local の MFA の印（session の
 * {@code SES_MFA_VERIFIED}）を要求していた。この印を立てられるのは break-glass の username と bootstrap の最中の session だけで、
 * prod はその両方を別の規則で拒否するため、機能の開放の操作が誰にもできなかった。単体試験は印を手で立て、
 * 画面の試験と Demo は {@code dev}・{@code test} の local の form login を通っていたため、見つからなかった。
 *
 * <p>実物で通す部分:
 * <ul>
 *   <li>OIDC の主体は context の {@link OidcLoginUserService}（prod の設定・実際の mapper と H2 の行）が作る。IdP の MFA の保証は
 *       ID token の {@code amr} で決まる。</li>
 *   <li>login の完了は実際の {@link LoginSuccessHandler}（前の主体の印の消去・永続 session の登録・監査）が行い、要求は session に
 *       置かれた認証を実際の filter の鎖（永続 session・break-glass・tenant・menu と action の権限・MFA・パスワード変更・bootstrap）
 *       で読む。試験用の認証の差込み（{@code SecurityMockMvcRequestPostProcessors.authentication}）は使わない。</li>
 * </ul>
 * 実物でない部分: IdP との往復（認可の redirect・code と token の交換・ID token の署名の検証）は行わない
 * （{@link OidcLoginTestSupport}）。break-glass と bootstrap の session は、login と local の TOTP の検証が済んだ後の状態
 * （認証・session の属性・永続 session の行）を直接作る。{@code ProductionSecurityConfigurationValidator}・
 * {@code ProductionSchemaVersionGuard}・{@code BackupQuiesceProductionValidator} は mock（H2 で起動するため）。bootstrap は期限内の
 * mode を試験用の bean で与える（{@code ProductionBootstrapIntegrationTest} と同じ）。
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        // prod の profile は静止応答の thread を動かすため class 専用の H2 にし、class の後に context を閉じる
        // （BackupQuiesceTestContextInventoryTest）
        "spring.datasource.url=jdbc:h2:mem:fe_prod_actor_session;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        // import した application-test.yml は OIDC を無効・local login を有効にし、application-prod.yml の値より優先される
        // （既存の prod の profile の試験はこの状態で動く）。本試験は prod の値へ戻す
        "app.security.oidc.enabled=true",
        "app.security.oidc.local-login-enabled=false",
        "app.security.oidc.require-mfa-assurance=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.issuer-uri=https://idp.invalid/fe-prod-actor",
        "app.security.oidc.authorization-uri=https://idp.invalid/fe-prod-actor/authorize",
        "app.security.oidc.token-uri=https://idp.invalid/fe-prod-actor/token",
        "app.security.oidc.jwk-set-uri=https://idp.invalid/fe-prod-actor/jwks",
        "app.security.oidc.user-info-uri=https://idp.invalid/fe-prod-actor/userinfo",
        "app.security.oidc.client-id=fe-prod-actor-client",
        "app.security.oidc.client-secret=fe-prod-actor-secret",
        // 初期管理者 admin は bootstrap の口座として使うため、break-glass の名前に入れない
        "app.security.oidc.break-glass-usernames=fe-breakglass-1,fe-breakglass-2",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.hash-key=test-production-session-hash-key-0001",
        "app.security.trusted-proxies=10.0.0.0/24",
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
@Import({FeatureEnablementTestConfiguration.class,
        FeatureEnablementProductionSessionIntegrationTest.BootstrapModeConfiguration.class})
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FeatureEnablementProductionSessionIntegrationTest {

    private static final String TENANT = FeatureEnablementH2Fixture.TENANT;
    private static final String ISSUER = "https://idp.invalid/fe-prod-actor";
    private static final String BREAK_GLASS_USERNAME = "fe-breakglass-1";
    private static final String ALB_NODE = "10.0.0.5";
    private static final Map<String, Object> AMR_MFA = Map.of("amr", List.of("pwd", "mfa"));
    /** bootstrap の mode の時計（期限はその2時間後）。 */
    private static final Instant BOOTSTRAP_NOW = Instant.parse("2026-11-23T01:00:00Z");
    private static final String BOOTSTRAP_EXPIRES_AT = "2026-11-23T12:00:00+09:00";

    @TestConfiguration
    static class BootstrapModeConfiguration {

        /** 期限内の初回 bootstrap（完了 marker 無し）。prod の判定を明示する。 */
        @Bean
        @Primary
        ProductionBootstrapMode activeProductionBootstrapMode() {
            ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
            properties.setEnabled(true);
            properties.setExpiresAt(BOOTSTRAP_EXPIRES_AT);
            return new ProductionBootstrapMode(properties, true, Clock.fixed(BOOTSTRAP_NOW, ZoneOffset.UTC),
                    ProductionBootstrapModeTest.notCompletedLatch());
        }
    }

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;
    // DB に依存する prod の起動時検査は単体・fixture の試験が確かめる（ProductionSecurityConfigurationTest と同じ）
    @MockitoBean
    private ProductionSecurityConfigurationValidator productionSecurityConfigurationValidator;
    @MockitoBean
    private ProductionSchemaVersionGuard productionSchemaVersionGuard;
    @MockitoBean
    private BackupQuiesceProductionValidator backupQuiesceProductionValidator;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Environment environment;
    @Autowired
    private OidcSecurityProperties oidcSecurityProperties;
    @Autowired
    private PersistentSessionProperties persistentSessionProperties;
    @Autowired
    private OidcLoginUserService oidcLoginUserService;
    @Autowired
    private LoginSuccessHandler loginSuccessHandler;
    @Autowired
    private PersistentSessionService persistentSessionService;
    @Autowired
    private ProductionBootstrapMode productionBootstrapMode;
    @Autowired
    private FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private MessageSource messageSource;
    /** context の全ての bean が見る試験の時計（永続 session・incident の有効期間はこの時計で判定される）。 */
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementActor adminA;
    private FeatureEnablementActor adminB;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, "
                + "deleted_flag) VALUES (?, 'OIDC', ?, 'fe-prod-actor-client', 1, 0)", TENANT, ISSUER);
        Long providerId = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                Long.class, TENANT, ISSUER);
        adminA = linkedAdministrator(providerId);
        adminB = linkedAdministrator(providerId);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @AfterTransaction
    void reloadSnapshot() {
        holder.reload();
    }

    @Test
    void prodの構成はOIDCが有効でIdPのMFAの保証を要求する() {
        assertThat(environment.acceptsProfiles(Profiles.of("prod"))).isTrue();
        assertThat(oidcSecurityProperties.isEnabled()).isTrue();
        assertThat(oidcSecurityProperties.isRequireMfaAssurance()).isTrue();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).isFalse();
        // 永続 session を追跡しない session は通さない（要求が filter の鎖で実際の永続 session の行と照合される）
        assertThat(persistentSessionProperties.isEnabled()).isTrue();
        assertThat(persistentSessionProperties.isAllowUntrackedSessions()).isFalse();
        assertThat(productionBootstrapMode.isActive()).isTrue();
    }

    @Test
    void IdPがMFAを保証したOIDCの管理者はlocalのMFAの印が無くても参照と内容の確認ができ1名で開ける() throws Exception {
        // 同じ browser に前の主体の印が残っていても、login の時に消える（OIDC の login は local の印を立てない）
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE, localEvidence(adminA.userId()));
        OidcLoginUser principal = oidcLogin(adminA, AMR_MFA);
        assertThat(principal.isMfaAssured()).isTrue();
        completeLogin(session, OidcLoginTestSupport.authentication(principal));
        assertThat(session.getAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();

        mockMvc.perform(get("/api/feature-enablement/units").session(session).with(viaAlb()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());
        mockMvc.perform(get("/api/feature-enablement/settings").session(session).with(viaAlb()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        String preview = mockMvc.perform(post("/api/feature-enablement/units/NF03/open-preview").session(session)
                        .with(viaAlb()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        String fingerprint = com.jayway.jsonpath.JsonPath.read(preview, "$.data.operationFingerprint");
        Integer version = com.jayway.jsonpath.JsonPath.read(preview, "$.data.version");
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").session(session).with(viaAlb()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":" + version + ",\"operationFingerprint\":\"" + fingerprint
                                + "\",\"reason\":\"prod の行為者の結合試験\",\"acknowledged\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("OPEN"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND feature_key = 'NF03' AND state = 'OPEN' AND opened_by = ?", Long.class, TENANT,
                adminA.userId())).isEqualTo(1L);

        // 別の OIDC の管理者も、自分の session で一覧を読める
        MockHttpSession other = new MockHttpSession();
        completeLogin(other, OidcLoginTestSupport.authentication(oidcLogin(adminB, AMR_MFA)));
        mockMvc.perform(get("/api/feature-enablement/units").session(other).with(viaAlb()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        // login の後も local の MFA の印は立っていない（印に頼らずに通った）
        assertThat(session.getAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();
        assertThat(other.getAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();
    }

    @Test
    void IdPのMFAの保証が無いloginはprodでは成立せず保証なしの主体はlocalのMFAの印があっても403() throws Exception {
        // prod の設定（require-mfa-assurance=true）では、amr が許可値に一致しない login 自体を拒否する
        OAuth2AuthenticationException refused = catchThrowableOfType(
                () -> oidcLogin(adminA, Map.of("amr", List.of("pwd"))), OAuth2AuthenticationException.class);
        assertThat(refused).isNotNull();
        assertThat(refused.getError().getErrorCode()).isEqualTo("oidc_mfa_assurance_missing");

        // 何らかの経路で保証なしの主体が session に居ても（prod の login では作られない）、行為者の判定が拒否する。
        // local の TOTP の印を立てても代わりにならない
        OidcLoginUser assured = oidcLogin(adminA, AMR_MFA);
        OidcLoginUser unassured = new OidcLoginUser(assured.getSysUser(), assured, assured.getAuthorities());
        assertThat(unassured.isMfaAssured()).isFalse();
        MockHttpSession session = new MockHttpSession();
        completeLogin(session, OidcLoginTestSupport.authentication(unassured));
        session.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE, localEvidence(adminA.userId()));

        mockMvc.perform(get("/api/feature-enablement/units").session(session).with(viaAlb()))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("X-SES-Error-Code"))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value(actorNotAllowedMessage()));
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").session(session).with(viaAlb()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":-1,\"operationFingerprint\":\"" + "0".repeat(64) + "\",\"reason\":\"保証なし\","
                                + "\"acknowledged\":true}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(actorNotAllowedMessage()));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND opened_by = ?", Long.class, TENANT, adminA.userId())).isZero();
    }

    @Test
    void break_glassのusernameのsessionはlocalのTOTPを検証していても403() throws Exception {
        Long breakGlassId = insertAdministrator(BREAK_GLASS_USERNAME);
        Authentication authentication = localAuthentication(breakGlassId);

        // 1. incident の API が作れる許可 action（feature-enablement.* は起票の時に拒否する）: scope の検査が 403 にする
        MockHttpSession scoped = breakGlassSession(authentication, breakGlassId, "dashboard.view");
        mockMvc.perform(get("/api/feature-enablement/units").session(scoped).with(viaAlb()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BREAK_GLASS_SCOPE_VIOLATION"));

        // 2. DB へ直接書かれた incident が feature-enablement.* を許していても、行為者の判定が 403 にする（二重の拒否）
        MockHttpSession forged = breakGlassSession(authentication, breakGlassId,
                "dashboard.view,feature-enablement.view,feature-enablement.create");
        mockMvc.perform(get("/api/feature-enablement/units").session(forged).with(viaAlb()))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("X-SES-Error-Code"))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value(actorNotAllowedMessage()));
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").session(forged).with(viaAlb()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":-1,\"operationFingerprint\":\"" + "0".repeat(64) + "\",\"reason\":\"break-glass\","
                                + "\"acknowledged\":true}"))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND opened_by = ?", Long.class, TENANT, breakGlassId)).isZero();

        // 行為者の判定そのものも、incident の属性と break-glass の username の両方で拒否する
        assertActorDenied(authentication, forged);
        assertActorDenied(authentication, localTotpVerifiedSession(breakGlassId));
    }

    @Test
    void bootstrapのsessionはlocalのTOTPを検証していても403() throws Exception {
        Long adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class,
                ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        Authentication authentication = localAuthentication(adminId);
        MockHttpSession session = localTotpVerifiedSession(adminId);
        session.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(ProductionBootstrapMode.SESSION_USER_ATTRIBUTE, adminId);
        establish(session, authentication);

        // bootstrap の filter が、bootstrap 用の入口でない機能の開放の API を 403 にする（範囲の拒否まで届くのは、期限内の mode・
        // 本人の session・パスワード変更と MFA の済んだ状態の時だけ。session の不備の 401 や MFA の要求とは別の応答）
        mockMvc.perform(get("/api/feature-enablement/units").session(session).with(viaAlb()))
                .andExpect(status().isForbidden())
                .andExpect(header().string("X-SES-Error-Code", "BOOTSTRAP_SCOPE_VIOLATION"));
        mockMvc.perform(post("/api/feature-enablement/units/NF03/open").session(session).with(viaAlb()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedVersion\":-1,\"operationFingerprint\":\"" + "0".repeat(64) + "\",\"reason\":\"bootstrap\","
                                + "\"acknowledged\":true}"))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state WHERE tenant_id = ? "
                + "AND opened_by = ?", Long.class, TENANT, adminId)).isZero();

        // 行為者の判定そのものも bootstrap の session を拒否する（filter に頼らない二重の拒否）
        assertActorDenied(authentication, session);
    }

    // ---------------------------------------------------------------- helper

    /** 有効な管理者を作り、OIDC の外部 identity を承認済みで紐付ける。 */
    private FeatureEnablementActor linkedAdministrator(Long providerId) {
        FeatureEnablementActor admin = fixture.admin();
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, "
                        + "reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, 'APPROVED', ?, ?, 0)",
                TENANT, admin.userId(), providerId, subject(admin), LocalDateTime.of(2026, 11, 1, 10, 0),
                admin.userId());
        return admin;
    }

    private static String subject(FeatureEnablementActor actor) {
        return "sub-" + actor.username();
    }

    /** context の {@link OidcLoginUserService} で login した主体（拒否されれば {@code OAuth2AuthenticationException}）。 */
    private OidcLoginUser oidcLogin(FeatureEnablementActor actor, Map<String, Object> idTokenClaims) {
        return (OidcLoginUser) oidcLoginUserService.loadUser(
                OidcLoginTestSupport.userRequest(ISSUER, subject(actor), idTokenClaims));
    }

    /**
     * 実際の login の完了と同じ処理: {@link LoginSuccessHandler}（印の消去・永続 session の登録・監査）を通し、認証を session に置く
     * （以後の要求は filter の鎖が session から読む）。
     */
    private void completeLogin(MockHttpSession session, Authentication authentication) throws Exception {
        MockHttpServletRequest request = loginRequest(session);
        SecurityContext context = bind(authentication);
        try {
            loginSuccessHandler.onAuthenticationSuccess(request, new MockHttpServletResponse(), authentication);
        } finally {
            SecurityContextHolder.clearContext();
        }
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    }

    /** login と local の TOTP の検証が済んだ後の状態を直接作る（永続 session の登録と、session への認証の配置）。 */
    private void establish(MockHttpSession session, Authentication authentication) {
        SecurityContext context = bind(authentication);
        try {
            persistentSessionService.register(loginRequest(session), authentication);
        } finally {
            SecurityContextHolder.clearContext();
        }
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    }

    private static SecurityContext bind(Authentication authentication) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        return context;
    }

    private static MockHttpServletRequest loginRequest(MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/enterprise");
        request.setRemoteAddr(ALB_NODE);
        request.addHeader("X-Forwarded-Proto", "https");
        request.setSession(session);
        return request;
    }

    private Long insertAdministrator(String username) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES (?, ?, 'unused', ?, '管理者', 1, 0, 0)", TENANT, username, username);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    /** local の form login が作る認証（{@code CustomUserDetailsService} と同じく tenant を束縛した {@link LoginUser}）。 */
    private Authentication localAuthentication(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, TENANT), null, authorities);
    }

    /** local の TOTP を検証した session（{@code SecondFactorLoginService} が置く証拠）。 */
    private static MockHttpSession localTotpVerifiedSession(Long userId) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE, localEvidence(userId));
        return session;
    }

    private static com.ses.service.security.MfaSessionEvidence localEvidence(Long userId) {
        return new com.ses.service.security.MfaSessionEvidence(userId, TENANT,
                com.ses.service.security.MfaEvidenceMethod.TOTP, java.time.Instant.now());
    }

    /** 有効な incident に束縛され、local の TOTP を検証した break-glass の session。 */
    private MockHttpSession breakGlassSession(Authentication authentication, Long breakGlassId, String allowedActions) {
        LocalDateTime now = LocalDateTime.now(clock);
        String incidentKey = "FE-PROD-ACTOR-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO t_break_glass_incident (tenant_id, incident_key, status, reason, idp_outage_confirmed, "
                        + "correlation_id, allowed_actions, requested_by, approved_by_1, approved_at_1, approved_by_2, "
                        + "approved_at_2, enabled_from, enabled_until, deleted_flag) "
                        + "VALUES (?, ?, 'ACTIVE', '試験', 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                TENANT, incidentKey, incidentKey, allowedActions, breakGlassId, adminA.userId(), now, adminB.userId(), now,
                now.minusMinutes(1), now.plusMinutes(30));
        Long incidentId = jdbc.queryForObject("SELECT id FROM t_break_glass_incident WHERE tenant_id = ? "
                + "AND incident_key = ?", Long.class, TENANT, incidentKey);
        MockHttpSession session = localTotpVerifiedSession(breakGlassId);
        session.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, incidentId);
        establish(session, authentication);
        return session;
    }

    private void assertActorDenied(Authentication authentication, MockHttpSession session) {
        BusinessException denied = catchThrowableOfType(() -> actorPolicy.resolve(authentication, session),
                BusinessException.class);
        assertThat(denied).isNotNull();
        assertThat(denied.getCode()).isEqualTo(403);
        assertThat(denied.getMessageKey()).isEqualTo(FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED);
    }

    private String actorNotAllowedMessage() {
        return messageSource.getMessage(FeatureEnablementActorPolicy.ACTOR_NOT_ALLOWED, null, Locale.JAPANESE);
    }

    /** ALB（信頼する proxy）経由の HTTPS の要求。 */
    private static RequestPostProcessor viaAlb() {
        return request -> {
            request.setRemoteAddr(ALB_NODE);
            request.addHeader("X-Forwarded-Proto", "https");
            // 実の container と同じく cookie で届いた session を有効として扱う（Spring 7.1 の mock の既定は無効で、login の session 固定の保護を通らない）。
            request.setRequestedSessionIdValid(true);
            return request;
        };
    }
}
