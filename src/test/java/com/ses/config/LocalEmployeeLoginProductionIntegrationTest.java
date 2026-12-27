package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import com.ses.test.DisableDefaultTenantTestContext;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * #1527: {@code LOCAL} の方式の一般の利用者（営業・HR・マネージャー・要員）の日常の login を、{@code prod} profile の実際の filter の鎖・DB・
 * BCrypt・TOTP で通す。第二要素の印は手で立てず、全て設定コードと {@code POST /login} → {@code /api/security/mfa/verify} の本物の code で作る。
 *
 * <p>方式（{@code app.security.login-mode}）で決まる動きの試験のため、方式を与えない {@code SecondFactorLoginProductionIntegrationTest} とは
 * 別の context にする。起動の後の別の thread（通知）と commit した行を読むため class の transaction を持たず、専用の H2 と
 * {@code @AfterEach} の削除で隔離する。</p>
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:local_employee_login;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        "app.security.login-mode=LOCAL",
        "app.security.oidc.enabled=${app.security.login-modes.${app.security.login-mode}.oidc:false}",
        "app.security.oidc.local-login-enabled=${app.security.login-modes.${app.security.login-mode}.local:false}",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.break-glass-usernames=local-employee-emergency",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.enabled=true",
        "app.security.session.allow-untracked-sessions=false",
        "app.security.session.hash-key=test-production-session-hash-key-0001",
        "app.security.trusted-proxies=10.0.0.0/24",
        "app.security.login-throttle.account-per-source=10",
        "app.security.login-throttle.per-source=300",
        "app.security.login-throttle.per-source-restricted=30",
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
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(LocalEmployeeLoginProductionIntegrationTest.ClockConfiguration.class)
class LocalEmployeeLoginProductionIntegrationTest {

    private static final String PREFIX = "local-employee-";
    private static final String ADMIN = PREFIX + "admin";
    private static final String SALES = PREFIX + "sales";
    private static final String PASSWORD = "Local-Employee-2026";
    private static final String CSRF_TOKEN = "local-employee-csrf-token";
    private static final SecondFactorLoginProductionIntegrationTest.AdvancingClock CLOCK =
            new SecondFactorLoginProductionIntegrationTest.AdvancingClock();

    @TestConfiguration
    static class ClockConfiguration {

        @Bean
        @Primary
        Clock localEmployeeTestClock() {
            return CLOCK;
        }
    }

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;
    @MockitoBean
    private ProductionSecurityConfigurationValidator productionSecurityConfigurationValidator;
    @MockitoBean
    private ProductionSchemaVersionGuard productionSchemaVersionGuard;
    @MockitoBean
    private BackupQuiesceProductionValidator backupQuiesceProductionValidator;

    @Autowired
    private UserActivationService activationService;
    @Autowired
    private org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor taskExecutor;
    @Autowired
    private LoginModePolicy loginModePolicy;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void seed() {
        cleanup();
        org.mockito.Mockito.when(productionSecurityConfigurationValidator.checkAdministratorConditions()).thenReturn(
                java.util.Arrays.stream(AdministratorConditionCheck.Condition.values())
                        .map(condition -> AdministratorConditionCheck.notEvaluated(condition, 0)).toList());
        user(ADMIN, "管理者");
        user(SALES, "営業");
        assertThat(loginModePolicy.isLocal()).isTrue();
    }

    @AfterEach
    void cleanup() {
        awaitNotifications();
        SecurityContextHolder.clearContext();
        CLOCK.restore();
        for (String table : List.of("t_login_throttle", "t_login_known_source", "t_account_security_event", "t_user_activation",
                "t_mfa_attempt_guard", "t_mfa_recovery_code", "t_user_mfa", "t_user_session", "t_notification_outbox",
                "t_notification_read", "t_notification", "t_audit_log")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM sys_user WHERE username LIKE '" + PREFIX + "%'");
    }

    // ---------------------------------------------------------------- 操作しない時間

    /** 30分を過ぎても使え、2時間操作しないと切れる（管理者は30分のまま）。servlet の session と永続 session の行の両方を見る。 */
    @ParameterizedTest
    @CsvSource({"営業,120", "HR,120", "マネージャー,120", "要員,120", "管理者,30"})
    void 操作しない時間は一般の利用者だけ2時間になる(String role, int minutes) throws Exception {
        String username = PREFIX + "role";
        user(username, role);
        String secret = enroll(username);

        MockHttpSession session = login(username, "/mfa/challenge");
        assertThat(session.getMaxInactiveInterval()).as("第二要素の前は延ばさない").isEqualTo(servletDefault(session));
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(minutes == 120 ? 120 * 60 : servletDefault(session));
        assertThat(idleExpiresAt(session)).isEqualTo(now().plusMinutes(minutes));

        CLOCK.advance(Duration.ofMinutes(minutes).minusSeconds(1));
        assertThat(status(session)).isEqualTo(200);
        assertThat(idleExpiresAt(session)).as("操作した時から数え直す").isEqualTo(now().plusMinutes(minutes));
        CLOCK.advance(Duration.ofMinutes(minutes));
        assertThat(status(session)).as("ちょうどの時刻で切れる").isEqualTo(401);
    }

    @Test
    void 操作を続けても12時間で切れる() throws Exception {
        String secret = enroll(SALES);
        MockHttpSession session = signIn(SALES, secret);
        LocalDateTime signedIn = now();
        while (now().isBefore(signedIn.plusHours(12).minusMinutes(100))) {
            CLOCK.advance(Duration.ofMinutes(100));
            assertThat(status(session)).isEqualTo(200);
        }
        CLOCK.advance(Duration.between(now(), signedIn.plusHours(12)));
        assertThat(status(session)).isEqualTo(401);
    }

    /** 同じ session で管理者が入り直した時に、前の人の2時間を残さない。 */
    @Test
    void 同じsessionで管理者が入り直すと30分へ戻る() throws Exception {
        String salesSecret = enroll(SALES);
        String adminSecret = enroll(ADMIN);
        MockHttpSession session = signIn(SALES, salesSecret);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(120 * 60);

        assertThat(submit(ADMIN, PASSWORD, session).getRedirectedUrl()).endsWith("/mfa/challenge");
        assertThat(session.getMaxInactiveInterval()).isEqualTo(servletDefault(session));
        assertThat(verify(session, nextCode(adminSecret)).getStatus()).isEqualTo(200);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(servletDefault(session));
        assertThat(idleExpiresAt(session)).isEqualTo(now().plusMinutes(30));
    }

    // ---------------------------------------------------------------- 部品

    private void user(String username, String role) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                        + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, ?, 1, 0, 0, 0)", username,
                new BCryptPasswordEncoder(4).encode(PASSWORD), username, role);
    }

    /** 設定コード（初期設定）で認証アプリを登録し、secret を返す。 */
    private String enroll(String username) throws Exception {
        jdbc.update("UPDATE sys_user SET password = 'not-a-hash' WHERE username = ?", username);
        String code = activationService.issue(userId(ADMIN), ADMIN, userId(username), UserActivationPurpose.INITIAL, false).code();
        String secret = json(activation("authenticator", Map.of("code", code))).get("data").get("secret").asText();
        Map<String, Object> body = new HashMap<>();
        body.put("code", code);
        body.put("newPassword", PASSWORD);
        body.put("confirmationCode", nextCode(secret));
        json(activation("complete", body));
        return secret;
    }

    private MockHttpServletResponse activation(String step, Map<String, ?> body) throws Exception {
        MockHttpServletResponse response = response(json(post("/api/auth/activation/" + step),
                objectMapper.writeValueAsString(body)), new MockHttpSession());
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return response;
    }

    private MockHttpServletResponse submit(String username, String password, MockHttpSession session, Cookie... cookies)
            throws Exception {
        MockHttpServletRequestBuilder request = post("/login").param("username", username).param("password", password);
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        return response(request.with(csrf()), session);
    }

    private MockHttpSession login(String username, String expectedRedirect, Cookie... cookies) throws Exception {
        MockHttpSession session = new MockHttpSession();
        assertThat(submit(username, PASSWORD, session, cookies).getRedirectedUrl()).endsWith(expectedRedirect);
        return session;
    }

    /** パスワードと6桁で入った session。 */
    private MockHttpSession signIn(String username, String secret) throws Exception {
        MockHttpSession session = login(username, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        return session;
    }

    private MockHttpServletResponse verify(MockHttpSession session, String code) throws Exception {
        return response(json(post("/api/security/mfa/verify"), "{\"code\":\"" + code + "\"}"), session);
    }

    /** 時計を1区切り進め、その区切りの本物の code を返す（前に使った区切りと重ならない）。 */
    private static String nextCode(String secret) {
        CLOCK.advance(Duration.ofSeconds(30));
        return TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    /** 本人の安全の設定の状態（login を終えた人なら、どのロールでも読める API）。 */
    private int status(MockHttpSession session) throws Exception {
        return response(get("/api/security/mfa/status").accept(MediaType.APPLICATION_JSON), session).getStatus();
    }

    private static int servletDefault(MockHttpSession session) {
        return session.getServletContext().getSessionTimeout() * 60;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(CLOCK);
    }

    private LocalDateTime idleExpiresAt(MockHttpSession session) {
        return jdbc.queryForObject("SELECT idle_expires_at FROM t_user_session WHERE session_id_hash = ?", Timestamp.class,
                session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE)).toLocalDateTime();
    }

    private Long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body).with(csrf());
    }

    private MockHttpServletResponse response(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.session(session).with(viaAlb())).andReturn().getResponse();
        SecurityContextHolder.clearContext();
        return response;
    }

    /** 通知は別の thread で送る。送り終えるまで待つ（続けて2回空であることを確かめる）。 */
    private void awaitNotifications() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        int idle = 0;
        while (idle < 2 && System.nanoTime() < deadline) {
            idle = taskExecutor.getActiveCount() > 0 || taskExecutor.getQueueSize() > 0 ? 0 : idle + 1;
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
        }
    }

    /** 本番と同じ、cookie の token を header へ写す方式。 */
    private static RequestPostProcessor csrf() {
        return request -> {
            List<Cookie> cookies = new ArrayList<>(request.getCookies() == null ? List.of() : List.of(request.getCookies()));
            cookies.add(new Cookie("XSRF-TOKEN", CSRF_TOKEN));
            request.setCookies(cookies.toArray(new Cookie[0]));
            request.addHeader("X-XSRF-TOKEN", CSRF_TOKEN);
            return request;
        };
    }

    /** ALB（信頼する proxy）経由の HTTPS の要求。session は cookie で届いた有効なものとして扱う。 */
    private static RequestPostProcessor viaAlb() {
        return request -> {
            request.setRemoteAddr("10.0.0.5");
            request.addHeader("X-Forwarded-Proto", "https");
            request.setRequestedSessionIdValid(true);
            return request;
        };
    }
}
