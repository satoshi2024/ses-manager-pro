package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import com.ses.test.DisableDefaultTenantTestContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ENT-AUTH-A: {@code prod} profile の実際の {@code SecurityFilterChain} へ本物の {@code POST /login}・HTTP Basic を送り、local login を
 * 有効にした構成（次の batch の前提。現在の prod は起動時検査が拒否する）でも、パスワードを照合してはならない口座を照合しないことを確かめる。
 *
 * <p>{@code application-test.yml} の import は {@code application-prod.yml} より優先されるため、認証の形を決める値は全て明示する
 * （{@link #prodの構成は明示した値になっている}）。パスワードの種は BCrypt（prod の encoder）で、拒否の試験は必ず同じ構成で通る口座・
 * 同じ口座が通る条件と対にする。{@code SES_MFA_VERIFIED} 等の印は手で立てない。
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        // prod の profile は静止応答の thread を動かすため class 専用の H2 にし、class の後に context を閉じる
        // （BackupQuiesceTestContextInventoryTest）
        "spring.datasource.url=jdbc:h2:mem:ent_auth_prod_local_login;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        "app.security.oidc.enabled=false",
        "app.security.oidc.local-login-enabled=true",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.break-glass-usernames=" + ProductionLocalLoginHardeningIntegrationTest.BREAK_GLASS
                + ",ent-auth-bg-2",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.enabled=true",
        "app.security.session.allow-untracked-sessions=false",
        "app.security.session.hash-key=test-production-session-hash-key-0001",
        "app.security.bootstrap.enabled=false",
        "app.security.trusted-proxies=10.0.0.0/24",
        "app.metrics.scraper.enabled=true",
        "app.metrics.scraper.username=" + ProductionLocalLoginHardeningIntegrationTest.SCRAPER,
        "app.metrics.scraper.password=" + ProductionLocalLoginHardeningIntegrationTest.SCRAPER_PASSWORD,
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
@Transactional
@DisableDefaultTenantTestContext
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ProductionLocalLoginHardeningIntegrationTest {

    static final String BREAK_GLASS = "ent-auth-bg-1";
    static final String SCRAPER = "ent-auth-scraper";
    static final String SCRAPER_PASSWORD = "Scraper-Password-2026";
    private static final String LOCAL_USER = "ent-auth-local";
    private static final String BOOTSTRAP_ADMIN = ProductionBootstrapMode.BOOTSTRAP_USERNAME;
    private static final String PASSWORD = "Local-Password-2026";
    private static final String NEW_EMERGENCY_PASSWORD = "Emergency-Reset-2026x";
    private static final String UNKNOWN_CODE = "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH";
    private static final String ALB_NODE = "10.0.0.5";
    private static final String METRICS = "/actuator/prometheus";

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
    private ProductionBootstrapMode productionBootstrapMode;
    /** 照合の回数（時間）を数えるための spy（実物は BCrypt）。 */
    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;
    /** 照合に使う hash を読んだ直後に、別の所でパスワードが変わる競合を作るための spy。 */
    @MockitoSpyBean
    private CustomUserDetailsService customUserDetailsService;
    @Autowired
    private com.ses.service.SysUserService sysUserService;
    @Autowired
    private Clock clock;
    /** 一般の利用者を、設定コードで管理する local の利用者として扱うための spy（ENT-BREAKGLASS-UI の OIDC の登録し直しの試験）。 */
    @MockitoSpyBean
    private MfaRequirementPolicy requirementPolicy;
    @Autowired
    private UserActivationService activationService;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private com.ses.service.security.BreakGlassAccountResetService accountResetService;
    @Autowired
    private com.ses.service.security.LocalAccountPolicy localAccountPolicy;
    @Autowired
    private com.ses.mapper.BreakGlassIncidentMapper incidentMapper;
    @Autowired
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @BeforeEach
    void seed() {
        String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
        insertUser(LOCAL_USER, "管理者", "default", hash);
        insertUser(BREAK_GLASS, "管理者", "default", hash);
        // V2 の初期管理者。prod の admin は bootstrap（または break-glass の incident）の間だけ local login できる
        assertThat(jdbc.update("UPDATE sys_user SET password = ?, failed_count = 0, locked_until = NULL, status = 1, "
                + "tenant_id = 'default', password_change_required = 0 WHERE username = ?", hash, BOOTSTRAP_ADMIN))
                .isEqualTo(1);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        reset(requirementPolicy);
    }

    /**
     * ENT-AUTH-E2 P3-13: どの目的の設定コードも受け付けない構成（local のログインも緊急の口座のログインの入口も閉じた構成。本番の起動時
     * 検査は緊急の口座の入口を必須にするため、本番には無い）では、設定コードの画面も API も無く、DB に何も書かない。
     */
    @Test
    void どの目的の設定コードも受け付けない構成では設定コードの入口が無くDBに書かない() throws Exception {
        jdbc.update("DELETE FROM t_login_throttle");
        oidcSecurityProperties.setLocalLoginEnabled(false);
        oidcSecurityProperties.setBreakGlassLoginEnabled(false);
        try {
            assertThat(activationPage()).isEqualTo(404);
            for (String step : List.of("inspect", "authenticator", "complete")) {
                assertThat(activation(step, UNKNOWN_CODE).getStatus()).as(step).isEqualTo(404);
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_throttle", Integer.class)).isZero();
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
            oidcSecurityProperties.setBreakGlassLoginEnabled(true);
        }
        assertThat(activationPage()).as("対照: 開いている構成では画面がある").isEqualTo(200);
    }

    // ---------------------------------------------------------------- ENT-BREAKGLASS-UI の OIDC の登録し直し（利用者の決定 2026-12-08）

    /**
     * （a）シングルサインオンの方式（local のログインを閉じ、緊急の口座のログインの入口がある構成）でも、二人の確認の後に出す緊急の口座の
     * 登録し直しのコードで、緊急の口座のパスワードと認証アプリを設定できる。login の画面の「初めての方」の入口は出さない（コードを持つ人は
     * 渡された URL を開く）。設定の後も、緊急の口座の login は今までどおり緊急の手続が無ければ照合もしない。
     */
    @Test
    void シングルサインオンの方式でも緊急の口座の登録し直しのコードで設定でき設定の後もloginは緊急の手続に限る() throws Exception {
        Long emergency = userId(BREAK_GLASS);
        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            assertThat(activationPage()).as("緊急の口座の登録し直しのために開く").isEqualTo(200);
            assertThat(loginPage()).as("一般の利用者への入口は出さない").doesNotContain("login-activation-link");
            // 申請（日常の管理者）と承認（別の管理者）。申請の段で「この方式では受け付けない」と断らない
            Long requester = userId(LOCAL_USER);
            Long approver = userId(BOOTSTRAP_ADMIN);
            String code = com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default", () -> {
                assertThat(accountResetService.targets(requester).available()).isTrue();
                Long incident = accountResetService.request(requester, emergency, "端末の紛失", "CHG-OIDC-1").getId();
                return accountResetService.approve(approver, BOOTSTRAP_ADMIN, incident, emergency).code();
            });

            JsonNode state = data(activation("inspect", code));
            assertThat(state.get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
            assertThat(state.get("needsNewPassword").asBoolean()).isTrue();
            assertThat(state.get("needsEnrollment").asBoolean()).isTrue();
            String secret = data(activation("authenticator", code)).get("secret").asText();
            MockHttpServletResponse completed = activation("complete", objectMapper.writeValueAsString(Map.of("code", code,
                    "newPassword", NEW_EMERGENCY_PASSWORD, "confirmationCode",
                    TotpUtil.code(secret, clock.instant().getEpochSecond() / 30, 6))));
            assertThat(data(completed).get("recoveryCodes")).isNotEmpty();
            assertThat(new BCryptPasswordEncoder().matches(NEW_EMERGENCY_PASSWORD,
                    jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, emergency))).isTrue();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE user_id = ? AND deleted_flag = 0", Integer.class,
                    emergency)).isEqualTo(1);
            assertThat(activation("inspect", code).getStatus()).as("2回目は使えない").isEqualTo(404);

            assertRefusedBeforePasswordCheck(BREAK_GLASS, NEW_EMERGENCY_PASSWORD);
            insertActiveIncident();
            assertThat(login(BREAK_GLASS, NEW_EMERGENCY_PASSWORD)).as("対照: 緊急の手続の間は新しいパスワードで入る")
                    .isEqualTo(new LoginOutcome(302, "/mfa/challenge", true));
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
    }

    /**
     * （b）（c）シングルサインオンの方式では、一般の目的（初期設定・パスワードの再設定・認証アプリの再設定）のコードは、存在しないコードと
     * 同じ応答（状態・本文）と同じ節流の数え方で断る（コードの有無も目的も外から分からない）。方式を戻すと同じコードが使える（断ったのは
     * 目的のため）。コードの無い要求・GET・CSRF の無い要求も断る。
     */
    @Test
    void シングルサインオンの方式では一般の目的のコードを存在しないコードと同じ応答と節流で断る() throws Exception {
        Long local = userId(LOCAL_USER);
        Long operator = userId(BOOTSTRAP_ADMIN);
        String passwordBefore = password(local);
        requireLocalUser();
        // local のログインがある間に出した一般の目的のコード（方式を替えた後も行は残る）
        List<String> general = List.of(
                activationService.issue(operator, BOOTSTRAP_ADMIN, local, UserActivationPurpose.INITIAL, false).code(),
                activationService.issue(operator, BOOTSTRAP_ADMIN, local, UserActivationPurpose.PASSWORD_RESET, false).code(),
                activationService.issue(operator, BOOTSTRAP_ADMIN, local, UserActivationPurpose.MFA_RESET, false).code());
        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            // 照会の段で、存在しないコード・終わったコードと同じに扱う（利用者の行を読みに行かない。コードの照会の回数は鍵の版の数で
            // 一定で、鍵の版が複数の時も同じことは UserActivationLookupCountTest が確かめる）
            for (String code : general) {
                assertThat(activationService.exists(code)).isFalse();
            }
            for (String step : List.of("inspect", "authenticator", "complete")) {
                int before = throttleAttempts();
                MockHttpServletResponse unknown = activation(step, UNKNOWN_CODE);
                int perUnknown = throttleAttempts() - before;
                assertThat(unknown.getStatus()).isEqualTo(404);
                assertThat(perUnknown).as("存在しないコードは数える").isPositive();
                for (String code : general) {
                    int beforeGeneral = throttleAttempts();
                    MockHttpServletResponse refused = activation(step, code);
                    assertThat(refused.getStatus()).as(step).isEqualTo(unknown.getStatus());
                    assertThat(refused.getContentAsString(StandardCharsets.UTF_8)).as(step)
                            .isEqualTo(unknown.getContentAsString(StandardCharsets.UTF_8));
                    assertThat(throttleAttempts() - beforeGeneral).as(step + " の節流の数え方").isEqualTo(perUnknown);
                }
            }

            // （c）コードの無い要求・GET・CSRF の無い要求
            assertThat(activation("inspect", "{}").getStatus()).as("コードの無い要求").isEqualTo(400);
            assertThat(mockMvc.perform(get("/api/auth/activation/inspect").with(viaAlb())).andReturn().getResponse().getStatus())
                    .as("GET").isIn(403, 404, 405);
            for (String code : List.of(general.get(0), UNKNOWN_CODE)) {
                assertThat(mockMvc.perform(post("/api/auth/activation/inspect").contentType(MediaType.APPLICATION_JSON)
                        .content(codeBody(code)).with(viaAlb())).andReturn().getResponse().getStatus()).as("CSRF の無い要求")
                        .isEqualTo(403);
            }
            assertThat(password(local)).as("一般の利用者のパスワードは変わらない").isEqualTo(passwordBefore);
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
        assertThat(activation("inspect", general.get(1)).getStatus()).as("対照: 方式を戻すと同じコードが使える").isEqualTo(200);
    }

    /**
     * （d）シングルサインオンの方式では、一般の利用者（日常の管理者を含む）を対象にした設定コードは、どの目的でも作れない。緊急の口座用の
     * 目的も一般の利用者には出せず、緊急の口座用のコードの行が一般の利用者を指していても使えない（存在しないコードと同じ応答）。
     */
    @Test
    void シングルサインオンの方式では一般の利用者を対象にした設定コードを作れず使えない() throws Exception {
        Long local = userId(LOCAL_USER);
        Long operator = userId(BOOTSTRAP_ADMIN);
        String passwordBefore = password(local);
        requireLocalUser();
        assertThat(localAccountPolicy.isManaged(sysUserMapper.selectById(local))).as("対照: local のログインがあれば管理する").isTrue();
        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            for (UserActivationPurpose purpose : List.of(UserActivationPurpose.INITIAL, UserActivationPurpose.PASSWORD_RESET,
                    UserActivationPurpose.MFA_RESET)) {
                assertThatThrownBy(() -> activationService.issue(operator, BOOTSTRAP_ADMIN, local, purpose, false)).as(purpose.name())
                        .isInstanceOfSatisfying(BusinessException.class,
                                e -> assertThat(e.getMessageKey()).isEqualTo("error.activation.notLocalUser"));
            }
            assertThatThrownBy(() -> activationService.issueBreakGlassReset(operator, BOOTSTRAP_ADMIN, local))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getMessageKey()).isEqualTo("error.breakGlassReset.notTarget"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE user_id = ?", Integer.class, local)).isZero();

            String code = activationService.issueBreakGlassReset(operator, BOOTSTRAP_ADMIN, userId(BREAK_GLASS)).code();
            assertThat(jdbc.update("UPDATE t_user_activation SET user_id = ? WHERE user_id = ? AND purpose = 'BREAK_GLASS_RESET'",
                    local, userId(BREAK_GLASS))).isEqualTo(1);
            String unknown = activation("inspect", UNKNOWN_CODE).getContentAsString(StandardCharsets.UTF_8);
            for (String step : List.of("inspect", "authenticator", "complete")) {
                MockHttpServletResponse refused = activation(step, objectMapper.writeValueAsString(Map.of("code", code,
                        "newPassword", NEW_EMERGENCY_PASSWORD, "confirmationCode", "000000")));
                assertThat(refused.getStatus()).as(step).isEqualTo(404);
                assertThat(refused.getContentAsString(StandardCharsets.UTF_8)).as(step).isEqualTo(unknown);
            }
            assertThat(password(local)).isEqualTo(passwordBefore);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE user_id = ? AND deleted_flag = 0", Integer.class,
                    local)).isZero();
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
    }

    private MockHttpServletResponse activation(String step, String codeOrBody) throws Exception {
        String body = codeOrBody.startsWith("{") ? codeOrBody : codeBody(codeOrBody);
        MockHttpServletResponse response = mockMvc.perform(post("/api/auth/activation/" + step).contentType(MediaType.APPLICATION_JSON)
                .content(body).with(viaAlb()).with(csrf())).andReturn().getResponse();
        SecurityContextHolder.clearContext();
        return response;
    }

    private static String codeBody(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
    }

    /** 一般の利用者を、本番の LOCAL の方式と同じく「第二要素が必須の local の利用者」として扱う（設定コードで管理する）。 */
    private void requireLocalUser() {
        doAnswer(call -> LOCAL_USER.equals(((org.springframework.security.core.Authentication) call.getArgument(0)).getName())
                ? MfaRequirementPolicy.Requirement.LOCAL_USER : call.callRealMethod()).when(requirementPolicy).requirementFor(any());
    }

    private int throttleAttempts() {
        Integer sum = jdbc.queryForObject("SELECT COALESCE(SUM(attempt_count), 0) FROM t_login_throttle WHERE kind = 'ACTIVATION'",
                Integer.class);
        return sum == null ? 0 : sum;
    }

    private String password(Long userId) {
        return jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, userId);
    }

    /**
     * ENT-AUTH-E4: 通常の local のログインを閉じている本番でも、有効な incident の間は、匿名の login 画面に緊急の入口（利用者名とパスワードの欄）が
     * 出る。匿名の要求には利用者の tenant の文脈が無いため、配備の tenant で判定する。incident が無い・別の tenant の incident では出ない。
     */
    @Test
    void 有効なincidentの間だけ匿名のlogin画面に緊急の入口が出る() throws Exception {
        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            assertThat(loginPage()).as("incident が無い").doesNotContain("name=\"password\"");
            insertActiveIncident();
            assertThat(loginPage()).as("有効な incident").contains("name=\"password\"");
            jdbc.update("UPDATE t_break_glass_incident SET tenant_id = 'other-tenant'");
            assertThat(loginPage()).as("別の tenant の incident").doesNotContain("name=\"password\"");
            jdbc.update("UPDATE t_break_glass_incident SET tenant_id = 'default', enabled_until = ?", LocalDateTime.now().minusMinutes(1));
            assertThat(loginPage()).as("期限切れ").doesNotContain("name=\"password\"");
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
    }

    private String loginPage() throws Exception {
        return mockMvc.perform(get("/login").accept(org.springframework.http.MediaType.TEXT_HTML).with(viaAlb()))
                .andReturn().getResponse().getContentAsString();
    }

    private int activationPage() throws Exception {
        return mockMvc.perform(get("/activate").accept(org.springframework.http.MediaType.TEXT_HTML).with(viaAlb()))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void prodの構成は明示した値になっている() {
        assertThat(environment.acceptsProfiles(Profiles.of("prod"))).isTrue();
        assertThat(environment.acceptsProfiles(Profiles.of("test"))).isFalse();
        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder.class);
        assertThat(oidcSecurityProperties.isEnabled()).isFalse();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).isTrue();
        assertThat(oidcSecurityProperties.getTenantId()).isEqualTo("default");
        assertThat(oidcSecurityProperties.isBreakGlassUsername(BREAK_GLASS)).isTrue();
        assertThat(oidcSecurityProperties.isBreakGlassUsername(BOOTSTRAP_ADMIN)).isFalse();
        assertThat(persistentSessionProperties.isEnabled()).isTrue();
        assertThat(persistentSessionProperties.isAllowUntrackedSessions()).isFalse();
        assertThat(productionBootstrapMode.isRequested()).isFalse();
    }

    @Test
    void 通常の利用者は正しいパスワードで通り誤りは数える() throws Exception {
        LoginOutcome success = login(LOCAL_USER, PASSWORD);
        assertThat(success).isEqualTo(new LoginOutcome(302, "/", true));
        assertThat(failedCount(LOCAL_USER)).isZero();

        assertThat(login(LOCAL_USER, "wrong-" + PASSWORD)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        assertThat(failedCount(LOCAL_USER)).isEqualTo(1);
    }

    @Test
    void break_glassはincidentが無ければ正しいパスワードも誤りも同じ応答で数えずincidentがあれば通る() throws Exception {
        assertRefusedBeforePasswordCheck(BREAK_GLASS);

        insertActiveIncident();
        assertThat(login(BREAK_GLASS, "wrong-" + PASSWORD)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        assertThat(failedCount(BREAK_GLASS)).as("照合する経路の失敗は従来どおり数える").isEqualTo(1);
        assertThat(login(BREAK_GLASS, PASSWORD)).isEqualTo(new LoginOutcome(302, "/mfa/setup", true));
    }

    @Test
    void 初期管理者はbootstrapの外では正しいパスワードも誤りも同じ応答で数えない() throws Exception {
        assertRefusedBeforePasswordCheck(BOOTSTRAP_ADMIN);
        // 対照: 同じ構成・同じパスワードで、通常の利用者は通る（拒否は構成やパスワードの種の誤りではない）
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/", true));
    }

    @Test
    void 設定のtenantと違う利用者は正しいパスワードも誤りも同じ応答で数えず同じtenantなら通る() throws Exception {
        jdbc.update("UPDATE sys_user SET tenant_id = 'other-tenant' WHERE username = ?", LOCAL_USER);
        assertRefusedBeforePasswordCheck(LOCAL_USER);

        jdbc.update("UPDATE sys_user SET tenant_id = 'default' WHERE username = ?", LOCAL_USER);
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/", true));
    }

    @Test
    void scraperはmetricsだけで通りformLoginとDB利用者のBasicは通らない() throws Exception {
        assertThat(metrics(SCRAPER, SCRAPER_PASSWORD)).isEqualTo(200);
        assertThat(metrics(SCRAPER, "wrong")).isEqualTo(401);
        for (String username : List.of(LOCAL_USER, BREAK_GLASS, BOOTSTRAP_ADMIN)) {
            for (String password : List.of(PASSWORD, "wrong-" + PASSWORD)) {
                assertThat(metrics(username, password)).as("%s", username).isEqualTo(401);
            }
            assertThat(failedCount(username)).isZero();
        }

        for (String password : List.of(SCRAPER_PASSWORD, "wrong")) {
            assertThat(login(SCRAPER, password)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        }
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/", true));
    }

    /**
     * review P2-5: 照合の前に拒否する経路も、照合する経路と同じ回数（1回）だけ BCrypt を計算する。しないと、応答の時間だけで
     * break-glass の名前・初期管理者・別 tenant・無効・lock 中の口座を見分けられる。
     */
    @Test
    void loginのどの結果もBCryptの照合は1回だけ行う() throws Exception {
        insertUser("ent-auth-disabled", "管理者", "default", hash());
        jdbc.update("UPDATE sys_user SET status = 0 WHERE username = 'ent-auth-disabled'");
        insertUser("ent-auth-locked", "管理者", "default", hash());
        jdbc.update("UPDATE sys_user SET locked_until = ? WHERE username = 'ent-auth-locked'",
                LocalDateTime.now().plusMinutes(20));
        insertUser("ent-auth-tenant", "管理者", "other-tenant", hash());
        login(LOCAL_USER, PASSWORD);

        for (String username : List.of(LOCAL_USER, "ent-auth-unknown", BREAK_GLASS, BOOTSTRAP_ADMIN, "ent-auth-tenant",
                "ent-auth-disabled", "ent-auth-locked")) {
            for (String password : List.of(PASSWORD, "wrong-" + PASSWORD)) {
                clearInvocations(passwordEncoder);
                login(username, password);
                verify(passwordEncoder, times(1).description(username)).matches(any(), any());
            }
        }
    }

    /** review P2-5・P3-1: metrics の Basic も、どの名前でも BCrypt の照合は1回（scraper・未知・DB 利用者・拒否する名前）。 */
    @Test
    void metricsのBasicのどの結果もBCryptの照合は1回だけ行う() throws Exception {
        metrics(SCRAPER, "warm-up");
        for (String username : List.of(SCRAPER, "ent-auth-unknown", LOCAL_USER, BREAK_GLASS, BOOTSTRAP_ADMIN)) {
            clearInvocations(passwordEncoder);
            assertThat(metrics(username, "wrong")).isEqualTo(401);
            verify(passwordEncoder, times(1).description(username)).matches(any(), any());
        }
    }

    /**
     * review P2-4(a): 古いパスワードで照合を終えた login は、session を登録する前にパスワードが変わっていたら成立させない。
     * 変更の時に失効させるのは登録済みの session だけなので、止めないと古いパスワードの session が残る。
     */
    @Test
    void 照合の後にパスワードが変わったloginは成立せずsessionも残らない() throws Exception {
        doAnswer(invocation -> {
            Object loaded = invocation.callRealMethod();
            // 照合に使う hash を読んだ後、照合と session の登録の前に、別の所でパスワードが変わる
            jdbc.update("UPDATE sys_user SET password = ? WHERE username = ?",
                    new BCryptPasswordEncoder(4).encode("Changed-Password-2026"), LOCAL_USER);
            return loaded;
        }).when(customUserDetailsService).loadUserByUsername(LOCAL_USER);

        assertThat(login(LOCAL_USER, PASSWORD)).as("誤りと同じ応答").isEqualTo(new LoginOutcome(302, "/login?error", false));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ?", Integer.class,
                userId(LOCAL_USER))).isZero();
        assertThat(failedCount(LOCAL_USER)).as("照合は一致しているため数えない").isZero();

        // 対照: 変わらなければ同じ構成で通る（新しいパスワードで）
        reset(customUserDetailsService);
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        assertThat(login(LOCAL_USER, "Changed-Password-2026")).isEqualTo(new LoginOutcome(302, "/", true));
    }

    /**
     * P3-13: prod profile でも、管理者がパスワードを設定した利用者の session は失効する（本物の login で作った session）。管理者の継続性
     * guard は READ_COMMITTED の transaction と起動時検査の判定を要するため、分離の水準を揃え、mock の検査は「判定しない」を返す。
     */
    @Test
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    void 管理者がパスワードを設定した利用者の本物のloginのsessionは失効する() throws Exception {
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/", true));
        Long targetId = userId(LOCAL_USER);
        insertUser("ent-auth-operator", "管理者", "default", hash());
        when(productionSecurityConfigurationValidator.checkAdministratorConditions()).thenReturn(
                java.util.Arrays.stream(AdministratorConditionCheck.Condition.values())
                        .map(condition -> AdministratorConditionCheck.notEvaluated(condition, 0)).toList());
        org.springframework.security.authentication.UsernamePasswordAuthenticationToken operator =
                com.ses.test.TenantTestSecurity.authentication(userId("ent-auth-operator"), "ent-auth-operator", "default",
                        "管理者");
        SecurityContextHolder.getContext().setAuthentication(operator);
        com.ses.entity.SysUser update = new com.ses.entity.SysUser();
        update.setPassword("Administrator-Set-2026");
        update.setVersion(jdbc.queryForObject("SELECT version FROM sys_user WHERE id = ?",
                Integer.class, targetId));
        com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default",
                () -> sysUserService.updateUser(targetId, update, operator));
        SecurityContextHolder.clearContext();

        assertThat(jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ?", String.class, targetId))
                .containsExactly("PASSWORD_SET_BY_ADMINISTRATOR");
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        assertThat(login(LOCAL_USER, "Administrator-Set-2026")).isEqualTo(new LoginOutcome(302, "/", true));
    }

    /**
     * 承認待ちの登録し直しの申請を探す LIKE は、key の接頭辞の {@code _} を1文字の wildcard にせず、文字どおりに比べる（独立 review P3-10）。
     */
    @Test
    void 登録し直しの承認待ちの申請はkeyの接頭辞を文字どおりに比べる() {
        LocalDateTime now = LocalDateTime.now(clock);
        Long target = userId(BREAK_GLASS);
        String prefix = com.ses.service.security.BreakGlassIncidentKind.ACCOUNT_RESET_PREFIX + target + ":";
        assertThat(prefix).as("key の接頭辞は _ を含む").contains("_");
        // _ の位置だけ違う key（_ を wildcard として比べれば一致する）
        insertPendingIncident(prefix.replace('_', 'X') + "lookalike", now);
        assertThat(incidentMapper.selectOpenAccountResetForUpdate("default", prefix, now)).isNull();

        insertPendingIncident(prefix + "real", now);
        com.ses.entity.BreakGlassIncident found = incidentMapper.selectOpenAccountResetForUpdate("default", prefix, now);
        assertThat(found).isNotNull();
        assertThat(found.getIncidentKey()).isEqualTo(prefix + "real");
    }

    // ---------------------------------------------------------------- helper

    private void insertPendingIncident(String key, LocalDateTime now) {
        jdbc.update("INSERT INTO t_break_glass_incident (tenant_id, incident_key, status, reason, idp_outage_confirmed, "
                        + "correlation_id, allowed_actions, requested_by, enabled_until, deleted_flag) "
                        + "VALUES ('default', ?, 'PENDING', '試験', 0, 'P3-10', '', ?, ?, 0)",
                key, userId(LOCAL_USER), now.plusHours(1));
    }

    private static String hash() {
        return new BCryptPasswordEncoder(4).encode(PASSWORD);
    }

    /** login の外から見える結果（応答の code・遷移先・session に認証が置かれたか）。 */
    private record LoginOutcome(int status, String redirect, boolean authenticated) {
    }

    /** 正しいパスワードでも誤りでも、結果・失敗回数・永続 session のどれも変わらない。 */
    private void assertRefusedBeforePasswordCheck(String username) throws Exception {
        assertRefusedBeforePasswordCheck(username, PASSWORD);
    }

    private void assertRefusedBeforePasswordCheck(String username, String correctPassword) throws Exception {
        LoginOutcome expected = new LoginOutcome(302, "/login?error", false);
        for (int attempt = 0; attempt < 6; attempt++) {
            String password = attempt % 2 == 0 ? correctPassword : "wrong-" + attempt;
            assertThat(login(username, password)).as("%s（%d 回目）", username, attempt + 1).isEqualTo(expected);
        }
        assertThat(failedCount(username)).as("照合していないため数えない").isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ? AND locked_until IS NOT NULL",
                Integer.class, username)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session s JOIN sys_user u ON u.id = s.user_id "
                + "WHERE u.username = ?", Integer.class, username)).isZero();
    }

    private LoginOutcome login(String username, String password) throws Exception {
        MockHttpSession session = new MockHttpSession();
        MvcResult result = mockMvc.perform(post("/login").param("username", username).param("password", password)
                .session(session).with(viaAlb()).with(csrf())).andReturn();
        SecurityContextHolder.clearContext();
        Object context = session.isInvalid() ? null
                : session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        boolean authenticated = context instanceof SecurityContext securityContext
                && securityContext.getAuthentication() != null && securityContext.getAuthentication().isAuthenticated();
        if (authenticated) {
            assertThat(session.getAttribute(PersistentSessionService.TRACKED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        }
        // framework の転送ヘッダーの処理は遷移先を絶対URLにするため、origin を除いて比べる
        String redirect = result.getResponse().getRedirectedUrl();
        return new LoginOutcome(result.getResponse().getStatus(),
                redirect == null ? null : redirect.replaceFirst("^https://localhost", ""), authenticated);
    }

    private int metrics(String username, String password) throws Exception {
        String token = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        return mockMvc.perform(get(METRICS).with(viaAlb()).header(HttpHeaders.AUTHORIZATION, "Basic " + token))
                .andReturn().getResponse().getStatus();
    }

    private int failedCount(String username) {
        Integer count = jdbc.queryForObject("SELECT COALESCE(failed_count, 0) FROM sys_user WHERE username = ?",
                Integer.class, username);
        return count == null ? 0 : count;
    }

    private void insertUser(String username, String role, String tenantId, String passwordHash) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES (?, ?, ?, ?, ?, 1, 0, 0, 0)", tenantId, username,
                passwordHash, username, role);
    }

    private void insertActiveIncident() {
        LocalDateTime now = LocalDateTime.now(clock);
        Long requester = userId(LOCAL_USER);
        jdbc.update("INSERT INTO t_break_glass_incident (tenant_id, incident_key, status, reason, idp_outage_confirmed, "
                        + "correlation_id, allowed_actions, requested_by, approved_by_1, approved_at_1, approved_by_2, "
                        + "approved_at_2, enabled_from, enabled_until, deleted_flag) "
                        + "VALUES ('default', 'ENT-AUTH-A-1', 'ACTIVE', '試験', 1, 'ENT-AUTH-A-1', 'dashboard.view', ?, ?, ?, "
                        + "?, ?, ?, ?, 0)",
                requester, userId(BOOTSTRAP_ADMIN), now, userId(BREAK_GLASS), now, now.minusMinutes(1),
                now.plusMinutes(30));
    }

    private Long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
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
