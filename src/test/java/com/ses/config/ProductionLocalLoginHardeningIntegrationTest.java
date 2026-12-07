package com.ses.config;

import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.service.security.PersistentSessionService;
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

import static org.assertj.core.api.Assertions.assertThat;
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
    }

    /** ENT-AUTH-E2 P3-13: local のログインを閉じている本番では、設定コードの画面も API も無く、DB に何も書かない。 */
    @Test
    void localのログインを閉じている本番では設定コードの入口が無くDBに書かない() throws Exception {
        jdbc.update("DELETE FROM t_login_throttle");
        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            assertThat(activationPage()).isEqualTo(404);
            for (String step : List.of("inspect", "authenticator", "complete")) {
                assertThat(mockMvc.perform(post("/api/auth/activation/" + step).contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH\"}").with(viaAlb()).with(csrf()))
                        .andReturn().getResponse().getStatus()).as(step).isEqualTo(404);
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_throttle", Integer.class)).isZero();
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
        assertThat(activationPage()).as("対照: 開いている構成では画面がある").isEqualTo(200);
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
        com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default",
                () -> sysUserService.updateUser(targetId, update, operator));
        SecurityContextHolder.clearContext();

        assertThat(jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ?", String.class, targetId))
                .containsExactly("PASSWORD_SET_BY_ADMINISTRATOR");
        assertThat(login(LOCAL_USER, PASSWORD)).isEqualTo(new LoginOutcome(302, "/login?error", false));
        assertThat(login(LOCAL_USER, "Administrator-Set-2026")).isEqualTo(new LoginOutcome(302, "/", true));
    }

    // ---------------------------------------------------------------- helper

    private static String hash() {
        return new BCryptPasswordEncoder(4).encode(PASSWORD);
    }

    /** login の外から見える結果（応答の code・遷移先・session に認証が置かれたか）。 */
    private record LoginOutcome(int status, String redirect, boolean authenticated) {
    }

    /** 正しいパスワードでも誤りでも、結果・失敗回数・永続 session のどれも変わらない。 */
    private void assertRefusedBeforePasswordCheck(String username) throws Exception {
        LoginOutcome expected = new LoginOutcome(302, "/login?error", false);
        for (int attempt = 0; attempt < 6; attempt++) {
            String password = attempt % 2 == 0 ? PASSWORD : "wrong-" + attempt;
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
