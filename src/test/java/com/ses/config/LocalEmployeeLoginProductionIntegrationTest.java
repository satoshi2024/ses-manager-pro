package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaSessionEvidence;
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
import org.junit.jupiter.params.provider.ValueSource;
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
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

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
    private RememberedDeviceProperties rememberedDeviceProperties;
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
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id IN (SELECT id FROM sys_user WHERE username LIKE '" + PREFIX
                + "%')");
        jdbc.update("DELETE FROM m_permission_group WHERE group_name = '" + PREFIX + "group'");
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

    // ---------------------------------------------------------------- 端末を覚えて確認コードを省略する

    /** 印を付けて6桁で入ると、同じ browser の次の login はパスワードだけで終わり、権限の高い操作の前にだけ6桁を求める。 */
    @ParameterizedTest
    @CsvSource({"営業", "HR", "マネージャー", "要員"})
    void 覚えた端末ではパスワードだけで入り重要な変更の前に6桁を求める(String role) throws Exception {
        String username = PREFIX + "role";
        user(username, role);
        String secret = enroll(username);
        MockHttpSession first = login(username, "/mfa/challenge");
        assertThat(page("/mfa/challenge", first)).contains("id=\"mfa-remember-device\"").contains("30日間")
                .doesNotContain("checked");
        MockHttpServletResponse verified = verify(first, nextCode(secret), true);
        Cookie device = verified.getCookie("SES_DEVICE");
        assertThat(evidence(first).method()).isEqualTo(MfaEvidenceMethod.TOTP);
        Instant provedAt = evidence(first).verifiedAt();
        assertThat(device.isHttpOnly()).isTrue();
        assertThat(device.getSecure()).isTrue();
        assertThat(device.getPath()).isEqualTo("/login");
        assertThat(response(post("/logout").with(csrf()), first).getStatus()).isEqualTo(302);

        CLOCK.advance(Duration.ofDays(1));
        MockHttpSession session = login(username, "/", device);
        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.REMEMBERED_DEVICE);
        assertThat(evidence(session).verifiedAt()).isEqualTo(provedAt.truncatedTo(ChronoUnit.SECONDS));
        assertThat(session.getMaxInactiveInterval()).isEqualTo(120 * 60);
        assertThat(idleExpiresAt(session)).isEqualTo(now().plusMinutes(120));
        assertThat(status(session)).isEqualTo(200);
        assertThat(json(response(get("/api/security/mfa/status"), session)).get("data").get("method").asText())
                .isEqualTo("REMEMBERED_DEVICE");
        assertThat(auditCodes(username)).contains("MFA_DEVICE_REMEMBERED", "LOGIN_SUCCESS_REMEMBERED_DEVICE");
        assertThat(response(get("/api/security/activity"), session).getContentAsString())
                .contains("SIGNED_IN_REMEMBERED_DEVICE").contains("DEVICE_REMEMBERED");
        assertThat(page("/security/settings", session)).contains("確認コードの省略をやめる時");

        // 省略した session では、パスワードの変更と回復コードの作り直しの前に6桁を求め、確かめると続けられる
        MockHttpServletResponse refused = changePassword(session, "Changed-Employee-2026");
        assertThat(refused.getStatus()).isEqualTo(403);
        assertThat(refused.getHeader("X-SES-Error-Code")).isEqualTo("STEP_UP_REQUIRED");
        MockHttpServletResponse codes = response(json(post("/api/security/mfa/recovery-codes"), "{}"), session);
        assertThat(codes.getHeader("X-SES-Error-Code")).isEqualTo("STEP_UP_REQUIRED");
        MockHttpServletResponse stepUp = response(json(post("/api/security/step-up"), "{\"code\":\"" + nextCode(secret) + "\"}"), session);
        assertThat(stepUp.getStatus()).isEqualTo(200);
        assertThat(stepUp.getCookie("SES_DEVICE")).as("操作の前の確認では30日を数え直さない").isNull();
        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.TOTP);
        assertThat(changePassword(session, "Changed-Employee-2026").getStatus()).isEqualTo(200);
        assertThat(submit(username, "Changed-Employee-2026", new MockHttpSession(), device).getRedirectedUrl())
                .as("パスワードを変えると省略は終わる").endsWith("/mfa/challenge");
    }

    /** 30日は最後に6桁で入った時から数え、パスワードだけの login では延びない。 */
    @Test
    void 覚えた端末は毎日使っても最後の6桁から30日で切れる() throws Exception {
        String secret = enroll(SALES);
        Cookie device = remember(SALES, secret);
        Instant proved = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
        for (int day = 1; day < 30; day += 7) {
            CLOCK.advance(Duration.between(CLOCK.instant(), proved.plus(Duration.ofDays(day))));
            MockHttpSession session = new MockHttpSession();
            MockHttpServletResponse signedIn = submit(SALES, PASSWORD, session, device);
            assertThat(signedIn.getRedirectedUrl()).endsWith("localhost/");
            assertThat(signedIn.getCookie("SES_DEVICE")).isNull();
        }
        CLOCK.advance(Duration.between(CLOCK.instant(), proved.plus(Duration.ofDays(30)).minusSeconds(1)));
        login(SALES, "/", device);
        CLOCK.advance(Duration.ofSeconds(1));
        MockHttpSession expired = login(SALES, "/mfa/challenge", device);
        assertThat(evidence(expired)).isNull();
        // もう一度印を付けて6桁で入れば、そこから数え直す
        Cookie renewed = verify(expired, nextCode(secret), true).getCookie("SES_DEVICE");
        CLOCK.advance(Duration.ofDays(29));
        login(SALES, "/", renewed);
    }

    @Test
    void 印を付けない時と別のbrowserと別の人と違うパスワードでは省略しない() throws Exception {
        String secret = enroll(SALES);
        Cookie plain = verify(login(SALES, "/mfa/challenge"), nextCode(secret), null).getCookie("SES_DEVICE");
        login(SALES, "/mfa/challenge", plain);
        Cookie device = remember(SALES, secret);
        login(SALES, "/mfa/challenge");

        String other = PREFIX + "other";
        user(other, "営業");
        enroll(other);
        login(other, "/mfa/challenge", device);

        MockHttpSession wrong = new MockHttpSession();
        assertThat(submit(SALES, "wrong-password", wrong, device).getRedirectedUrl()).endsWith("/login?error");
        assertThat(evidence(wrong)).isNull();
        assertThat(status(wrong)).isEqualTo(401);

        Cookie tampered = (Cookie) device.clone();
        char last = device.getValue().charAt(device.getValue().length() - 2);
        tampered.setValue(device.getValue().substring(0, device.getValue().length() - 2) + (last == 'A' ? 'B' : 'A')
                + device.getValue().charAt(device.getValue().length() - 1));
        login(SALES, "/mfa/challenge", tampered);
        // 対照: 元の cookie は今も使える。次に印を付けずに6桁で入ると、その browser の省略は終わる
        login(SALES, "/", device);
        MockHttpServletResponse again = verify(login(SALES, "/mfa/challenge"), nextCode(secret), false);
        login(SALES, "/mfa/challenge", again.getCookie("SES_DEVICE"));
    }

    /** 管理者の画面には出さず、API へ印を直接送っても省略にならない。 */
    @Test
    void 管理者は印を送っても毎回6桁を入れる() throws Exception {
        String secret = enroll(ADMIN);
        MockHttpSession session = login(ADMIN, "/mfa/challenge");
        assertThat(page("/mfa/challenge", session)).contains("mfa-verify-code").doesNotContain("mfa-remember-device");
        Cookie device = verify(session, nextCode(secret), true).getCookie("SES_DEVICE");
        assertThat(device).isNotNull();
        assertThat(page("/security/settings", session)).doesNotContain("確認コードの省略をやめる時");
        login(ADMIN, "/mfa/challenge", device);
        assertThat(auditCodes(ADMIN)).doesNotContain("MFA_DEVICE_REMEMBERED", "LOGIN_SUCCESS_REMEMBERED_DEVICE");
    }

    /** 管理者の側の変更と、本人の側の取り消しの後は、覚えた端末でも6桁が要る。 */
    @ParameterizedTest
    @ValueSource(strings = {"ロールを管理者へ", "ロールをHRへ", "無効にして有効へ戻す", "登録の解除", "他の端末のログアウト", "全ての端末のログアウト",
            "回復コードの作り直し"})
    void 変更と取り消しの後は省略が終わる(String change) throws Exception {
        String secret = enroll(SALES);
        MockHttpSession admin = signIn(ADMIN, enroll(ADMIN));
        // role の変更は、新しい role の既定の権限 group へ移す（H2 の既定の data には無い）。cleanup で消す
        for (String key : List.of("role-hr", "role-admin")) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM m_permission_group WHERE tenant_id = 'default' AND group_key = ?",
                    Integer.class, key) == 0) {
                jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                        + "VALUES ('default', ?, ?, 1, 0)", key, PREFIX + "group");
            }
        }
        MockHttpSession own = login(SALES, "/mfa/challenge");
        Cookie device = verify(own, nextCode(secret), true).getCookie("SES_DEVICE");
        login(SALES, "/", device);
        String path = "/api/users/" + userId(SALES);
        // 利用者の更新は画面を開いた時の版が必須（#1696）。読み取った今の版を送る。
        Integer salesVersion = jdbc.queryForObject(
                "SELECT version FROM sys_user WHERE username = ?", Integer.class, SALES);
        assertThat(salesVersion).as("利用者の版が読めること").isNotNull();
        List<MockHttpServletRequestBuilder> steps = switch (change) {
            case "ロールを管理者へ", "ロールをHRへ" -> List.of(json(put(path), "{\"username\":\"" + SALES + "\",\"realName\":\"" + SALES
                    + "\",\"role\":\"" + (change.contains("HR") ? "HR" : "管理者") + "\",\"status\":1,\"version\":" + salesVersion
                    + ",\"operationReason\":\"異動\"}"));
            case "無効にして有効へ戻す" -> List.of(json(put(path + "/status?status=0"), "{}"), json(put(path + "/status?status=1"), "{}"));
            case "登録の解除" -> List.of(json(post("/api/security/mfa/" + userId(SALES) + "/reset"), "{\"reason\":\"紛失\"}"));
            default -> List.of();
        };
        for (MockHttpServletRequestBuilder step : steps) {
            MockHttpServletResponse changed = response(step, admin);
            assertThat(changed.getStatus()).as(changed.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        }
        if (change.endsWith("ログアウト")) {
            // 他の端末の session が残っていなくても終えられる
            assertThat(response(post("/api/security/sessions/" + (change.startsWith("他") ? "revoke-others" : "revoke-all")).with(csrf()),
                    own).getStatus()).isEqualTo(200);
        } else if (change.startsWith("回復コード")) {
            assertThat(response(json(post("/api/security/mfa/recovery-codes"), "{}"), own).getStatus()).isEqualTo(200);
        }
        MockHttpSession after = new MockHttpSession();
        assertThat(submit(SALES, PASSWORD, after, device).getRedirectedUrl()).isNotNull().doesNotEndWith("localhost/").doesNotContain("error");
        assertThat(evidence(after)).isNull();
    }

    @Test
    void パスワードの変更を求められている人は覚えた端末でも6桁を入れる() throws Exception {
        String secret = enroll(SALES);
        Cookie device = remember(SALES, secret);
        jdbc.update("UPDATE sys_user SET password_change_required = 1 WHERE username = ?", SALES);
        MockHttpSession session = login(SALES, "/mfa/challenge", device);
        assertThat(changePassword(session, "Changed-Employee-2026").getStatus()).isEqualTo(403);
        assertThat(evidence(session)).isNull();
    }

    /** 回復コードで入った時と、回復コードから登録し直した後の制限の間は、覚えない。 */
    @Test
    void 回復コードで入った時と登録し直した後の24時間は覚えない() throws Exception {
        String secret = enroll(SALES);
        List<String> codes = new ArrayList<>();
        json(response(json(post("/api/security/mfa/recovery-codes"), "{}"), signIn(SALES, secret))).get("data").get("recoveryCodes")
                .forEach(code -> codes.add(code.asText()));
        Cookie recovered = verify(login(SALES, "/mfa/challenge"), codes.get(0), true).getCookie("SES_DEVICE");
        assertThat(recovered).isNotNull();
        login(SALES, "/mfa/challenge", recovered);

        jdbc.update("UPDATE t_user_mfa SET enrollment_origin = 'RECOVERY_CODE', enrollment_origin_at = ? WHERE user_id = ?",
                now(), userId(SALES));
        MockHttpSession restricted = login(SALES, "/mfa/challenge");
        assertThat(page("/mfa/challenge", restricted)).doesNotContain("mfa-remember-device");
        login(SALES, "/mfa/challenge", verify(restricted, nextCode(secret), true).getCookie("SES_DEVICE"));
        assertThat(auditCodes(SALES)).doesNotContain("MFA_DEVICE_REMEMBERED");
    }

    /** スマートフォンを無くした人は、覚えた端末の省略を本人が終えれば、回復コードで入って認証アプリを登録し直せる（管理者の手当ては要らない）。 */
    @ParameterizedTest
    @ValueSource(strings = {"全ての端末のログアウト", "他の端末のログアウトの後にログアウト"})
    void 覚えた端末でも省略を終えれば回復コードで認証アプリを登録し直せる(String way) throws Exception {
        String secret = enroll(SALES);
        List<String> codes = new ArrayList<>();
        json(response(json(post("/api/security/mfa/recovery-codes"), "{}"), signIn(SALES, secret))).get("data").get("recoveryCodes")
                .forEach(code -> codes.add(code.asText()));
        Cookie device = remember(SALES, secret);
        CLOCK.advance(Duration.ofDays(1));
        MockHttpSession session = login(SALES, "/", device);

        // 覚えた端末のままでは、登録し直しの前の6桁に回復コードは使えない。その画面に、省略を終える出口がある
        assertThat(response(json(post("/api/security/mfa/setup"), "{}"), session).getHeader("X-SES-Error-Code"))
                .isEqualTo("STEP_UP_REQUIRED");
        assertThat(response(json(post("/api/security/step-up"), "{\"code\":\"" + codes.get(0) + "\"}"), session).getStatus())
                .isNotEqualTo(200);
        assertThat(page("/security/settings", session)).contains("id=\"step-up-no-authenticator\"", "全ての端末からログアウトする",
                "回復コードを使ってください");

        // どちらの出口も、認証アプリを使わずに押せる
        if (way.startsWith("全て")) {
            assertThat(response(json(post("/api/security/sessions/revoke-all"), "{}"), session).getStatus()).isEqualTo(200);
            assertThat(session.isInvalid()).isTrue();
        } else {
            assertThat(response(json(post("/api/security/sessions/revoke-others"), "{}"), session).getStatus()).isEqualTo(200);
            assertThat(response(post("/logout").with(csrf()), session).getStatus()).isEqualTo(302);
        }

        MockHttpSession recovered = login(SALES, "/mfa/challenge", device);
        verify(recovered, codes.get(0), null);
        assertThat(evidence(recovered).method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        MockHttpServletResponse setup = response(json(post("/api/security/mfa/setup"), "{}"), recovered);
        assertThat(setup.getStatus()).as(setup.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        String renewed = json(setup).get("data").get("secret").asText();
        assertThat(renewed).isNotEqualTo(secret);
        MockHttpServletResponse enabled = response(json(post("/api/security/mfa/enable"),
                "{\"code\":\"" + nextCode(renewed) + "\"}"), recovered);
        assertThat(enabled.getStatus()).as(enabled.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
    }

    /** 機能・日数・ロールの設定は、既に配った cookie にも次の login から効く。 */
    @Test
    void 機能を止めると覚えた端末でも6桁に戻る() throws Exception {
        String secret = enroll(SALES);
        Cookie device = remember(SALES, secret);
        List<String> roles = rememberedDeviceProperties.getRoles();
        try {
            rememberedDeviceProperties.setEnabled(false);
            MockHttpSession session = login(SALES, "/mfa/challenge", device);
            assertThat(page("/mfa/challenge", session)).doesNotContain("mfa-remember-device");
            rememberedDeviceProperties.setEnabled(true);
            rememberedDeviceProperties.setRoles(List.of("HR", "管理者"));
            login(SALES, "/mfa/challenge", device);
            rememberedDeviceProperties.setRoles(roles);
            login(SALES, "/", device);
            rememberedDeviceProperties.setDays(1);
            CLOCK.advance(Duration.ofDays(1));
            login(SALES, "/mfa/challenge", device);
        } finally {
            rememberedDeviceProperties.setEnabled(true);
            rememberedDeviceProperties.setRoles(roles);
            rememberedDeviceProperties.setDays(30);
        }
    }

    @Test
    void 確認コードの画面の文言は4言語で出る() throws Exception {
        enroll(SALES);
        MockHttpSession session = login(SALES, "/mfa/challenge");
        for (Map.Entry<String, String> text : Map.of("ja", "この端末では30日間、確認コードの入力を省略する",
                "en", "Skip the confirmation code on this device for 30 days", "zh-CN", "30 天内在此设备上免输验证码",
                "ko", "이 기기에서 30일 동안 확인 코드 입력 생략").entrySet()) {
            assertThat(page("/mfa/challenge?lang=" + text.getKey(), session)).as(text.getKey()).contains(text.getValue());
        }
    }

    // ---------------------------------------------------------------- 部品

    /** 印を付けて6桁で入り、その browser の cookie を返す。 */
    private Cookie remember(String username, String secret) throws Exception {
        Cookie device = verify(login(username, "/mfa/challenge"), nextCode(secret), true).getCookie("SES_DEVICE");
        assertThat(device).isNotNull();
        return device;
    }

    private MockHttpServletResponse verify(MockHttpSession session, String code, Boolean remember) throws Exception {
        MockHttpServletResponse response = response(json(post("/api/security/mfa/verify"), "{\"code\":\"" + code + "\""
                + (remember == null ? "" : ",\"rememberDevice\":" + remember) + "}"), session);
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return response;
    }

    private MockHttpServletResponse changePassword(MockHttpSession session, String next) throws Exception {
        return response(json(put("/api/profile/password"),
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + next + "\"}"), session);
    }

    private String page(String path, MockHttpSession session) throws Exception {
        return response(get(path), session).getContentAsString(StandardCharsets.UTF_8);
    }

    private static MfaSessionEvidence evidence(MockHttpSession session) {
        return (MfaSessionEvidence) session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE);
    }

    private List<String> auditCodes(String username) {
        return jdbc.queryForList("SELECT application_code FROM t_audit_log WHERE username = ? AND application_code IS NOT NULL",
                String.class, username);
    }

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
