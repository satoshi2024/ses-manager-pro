package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.util.TotpUtil;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.service.security.StepUpRequiredException;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ENT-AUTH-F1 裁定1〜8: ログインの方式 LOCAL の本番の組み合わせ（{@code prod} の profile・本物の起動時検査・BCrypt・実際の filter の鎖）で、
 * IdP 無しに最初から日常の運用まで通す。
 *
 * <ol>
 *   <li>起動: 本物の {@link ProductionSecurityConfigurationValidator}（mock にしない）が、起動の前に入れた日常の管理者2名・緊急の口座1つ
 *       （{@code sql/ent-auth-f1-local-mode-h2.sql}）で通り、初回の完了の印を書く。</li>
 *   <li>緊急の入口: 配備の設定（{@code EMERGENCY_ACCESS_*}）で、起動の最後に必須の監査と緊急の口座の incident を作り、管理者へ知らせる。
 *       緊急の口座はパスワードとその場で登録する認証アプリで入り、範囲の中（設定コードの発行）だけを使える。</li>
 *   <li>最初の設定: 日常の管理者は設定コードでパスワード（BCrypt）と認証アプリを設定し、本物の {@code POST /login} と確認コードで入る。</li>
 *   <li>1名で機能を開け、15分を過ぎた変更の前は確認（step-up）を求める。NF07 の privacy-admin も IdP 無しで数える。回復コードの
 *       session は機能の開放に使えない。</li>
 *   <li>緊急の口座の登録し直し（ENT-BREAKGLASS-UI B2）: 日常の管理者1名が申請し、別の1名が承認すると、承認の応答にだけ緊急の口座用の
 *       設定コードが1回出る。使い終えるとパスワードと認証アプリが入れ替わり、起動の条件（緊急の口座の登録済み1件）は途中も後も満たす。
 *       一般の発行・承認の前・起票者の承認・2回目の使用・期限の後は拒む。</li>
 * </ol>
 *
 * <p>新しい context にする理由: 本物の起動時検査は、起動の前に DB にある管理者を読む。既存の2つの prod の context
 * （{@code SecondFactorLoginProductionIntegrationTest}・{@code ProductionLocalLoginHardeningIntegrationTest}）は利用者を試験ごとに作り、
 * 起動時検査を mock にしているため、mock を外すと全ての試験の前提（起動の時に管理者がいない）が変わる。方式も property で固定のため、
 * 1つの context で LOCAL と OIDC を兼ねられない。</p>
 *
 * <p>方式から導く値: import した {@code application-test.yml} は {@code app.security.oidc.enabled=false}・{@code local-login-enabled=true} を
 * 置き、{@code application-prod.yml} より優先される。この試験は {@code application-prod.yml} と同じ式で方式から導き直し、その値が
 * import の値でないこと（効いている源）を {@link #方式から導いた値はimportした試験の設定に上書きされていない} で確かめる。
 * 式そのものは {@code LoginModeDerivationConfigurationTest} が {@code application-prod.yml} を読んで確かめる。</p>
 *
 * <p>mock にするのは、H2 で起動するための {@code ProductionSchemaVersionGuard}（Flyway の履歴が無い）と、静止の停止口の
 * {@code BackupQuiesceProductionValidator}（{@code BackupQuiesceTestContextInventoryTest}）と、使わない OIDC の client の登録だけ。</p>
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:ent_auth_f1_local_mode;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "spring.sql.init.data-locations=classpath:sql/dummy.sql,classpath:sql/permission-group-seed-h2.sql,"
                + "classpath:sql/ent-auth-f1-local-mode-h2.sql",
        "app.backup-quiesce.enabled=false",
        "app.security.login-mode=LOCAL",
        // application-prod.yml と同じ式（import した application-test.yml の値を使わない）
        "app.security.oidc.enabled=${app.security.login-modes.${app.security.login-mode}.oidc:false}",
        "app.security.oidc.local-login-enabled=${app.security.login-modes.${app.security.login-mode}.local:false}",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.break-glass-usernames=" + LocalLoginModeProductionIntegrationTest.EMERGENCY,
        "app.security.emergency-access.expires-at=2026-11-23T12:00:00+09:00",
        "app.security.emergency-access.ticket=" + LocalLoginModeProductionIntegrationTest.TICKET,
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
class LocalLoginModeProductionIntegrationTest {

    static final String EMERGENCY = "f1-local-emergency";
    static final String TICKET = "ENT-F1-LOCAL";
    private static final String OPS_A = "f1-local-ops-a";
    private static final String OPS_B = "f1-local-ops-b";
    /** 初回の設定の前の管理者（日常の管理者に数えない。ENT-AUTH-F1b P3-1）。 */
    private static final String OPS_C = "f1-local-ops-c";
    private static final String EMERGENCY_PASSWORD = "Emergency-Account-2026";
    private static final String PASSWORD = "Local-Mode-First-2026";

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;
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
    private PasswordEncoder passwordEncoder;
    @Autowired
    private ProductionSecurityConfigurationValidator securityValidator;
    @Autowired
    private ProductionBootstrapCompletionLatch completionLatch;
    @Autowired
    private AdministratorReadinessMonitor readinessMonitor;
    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 方式から導いた値はimportした試験の設定に上書きされていない() {
        assertThat(environment.getProperty(LoginMode.PROPERTY)).isEqualTo("LOCAL");
        assertThat(oidcSecurityProperties.isEnabled()).isFalse();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).isTrue();
        assertThat(environment.getProperty("app.security.login-modes.LOCAL.local")).as("application-prod.yml の表").isEqualTo("true");
        // 効いている値の源は、試験の property（application-prod.yml と同じ式）で、import した application-test.yml ではない
        for (String key : List.of("app.security.oidc.enabled", "app.security.oidc.local-login-enabled")) {
            PropertySource<?> effective = environment.getPropertySources().stream().filter(source -> source.containsProperty(key))
                    .findFirst().orElseThrow();
            assertThat(effective.getName()).as(key).doesNotContain("application-test.yml");
            assertThat(String.valueOf(effective.getProperty(key))).as(key).contains("app.security.login-modes.");
        }
        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder.class);
    }

    @Test
    void login画面の日常の入口はformと初めての方だけで企業のSSOの入口は無い() throws Exception {
        String html = page("/login", new MockHttpSession());
        assertThat(html).contains("name=\"password\"").contains("id=\"login-activation-link\"").contains("href=\"/activate\"")
                .contains("初めての方").doesNotContain("/oauth2/authorization/").doesNotContain("id=\"login-emergency-caption\"");
    }

    @Test
    void IdP無しで緊急の口座が設定コードを発行し日常の管理者が最初の設定とTOTPのloginで機能を1名で開ける() throws Exception {
        clock.reset();
        // 0. 起動: 本物の起動時検査が通り、初回の完了の印を書いた（認証アプリの未登録の日常の管理者2名を知らせる）
        assertThat(localPrivacyAdministrators()).as("privacy-admin も日常の管理者と同じ数え方（初回の設定の前の %s を数えない）", OPS_C)
                .containsExactly(OPS_A, OPS_B);
        assertThat(Mockito.mockingDetails(securityValidator).isMock()).isFalse();
        assertThat(completionLatch.findCompletedAt()).isPresent();
        AdministratorReadinessMonitor.Readiness readiness = readinessMonitor.current();
        assertThat(readiness).isNotNull();
        assertThat(readiness.daily()).isEqualTo(2);
        assertThat(readiness.emergency()).isEqualTo(1);
        assertThat(readiness.unenrolled()).isEqualTo(2);
        assertThat(readiness.shortage()).isFalse();
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> assertThat(check.satisfied()).isTrue());
        assertThat(dailyAdministrators()).as("初回の設定の前の %s は数えない", OPS_C).isEqualTo(2);

        // 1. 緊急の入口: 必須の監査・緊急の口座の incident（期限まで）・管理者への通知（開いているかは DB の incident で決める）
        Map<String, Object> incident = jdbc.queryForMap("SELECT * FROM t_break_glass_incident WHERE incident_key = ?",
                EmergencyAccessMode.INCIDENT_KEY_PREFIX + TICKET);
        assertThat(incident.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) incident.get("requested_by")).longValue()).isEqualTo(userId(EMERGENCY));
        assertThat(incident.get("approved_by_1")).isNull();
        assertThat(incident.get("enabled_until").toString()).startsWith("2026-11-23 12:00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ?", Integer.class,
                EmergencyAccessMode.AUDIT_CODE)).isEqualTo(1);
        awaitCount("SELECT COUNT(*) FROM t_notification WHERE type = 'ACCOUNT_SECURITY' AND recipient_user_id = ? "
                + "AND dedupe_key LIKE 'SECURITY:EMERGENCY_ACCESS_OPENED:" + TICKET + ":%'", userId(OPS_A));
        assertThat(page("/login", new MockHttpSession())).as("緊急の口座の入口も同じ form").contains("name=\"password\"");

        // 2. 緊急の口座: 管理者が決めたパスワードと、その場で登録する認証アプリで入る（範囲の外の機能の開放は使えない）
        jdbc.update("UPDATE sys_user SET password = ? WHERE username = ?", passwordEncoder.encode(EMERGENCY_PASSWORD), EMERGENCY);
        jdbc.update("DELETE FROM t_user_mfa WHERE user_id = ?", userId(EMERGENCY));
        MockHttpSession emergency = login(EMERGENCY, EMERGENCY_PASSWORD, "/mfa/setup");
        String setup = data(response(json(post("/api/security/mfa/setup"), "{}"), emergency)).get("secret").asText();
        assertThat(status(json(post("/api/security/mfa/enable"), code(nextCode(setup))), emergency)).isEqualTo(200);
        assertThat(status(get("/api/feature-enablement/units"), emergency)).isEqualTo(403);
        // ENT-BREAKGLASS-UI B3: 緊急の入口は認証アプリの解除を許すため、利用者の画面に解除の導線を出す。削除は許さないため出さない。
        // 緊急の手続の tab（break-glass.manage）は緊急の口座の session には出さない
        String emergencyUsers = page("/user/list", emergency);
        assertThat(emergencyUsers).contains("id=\"mfa-reset-available\"").doesNotContain("id=\"user-delete-available\"")
                .doesNotContain("id=\"break-glass-pane\"").doesNotContain("user-break-glass.js");
        assertThat(status(get("/api/security/mfa/" + userId(OPS_A) + "/reset-impact"), emergency)).as("API も許す").isEqualTo(200);
        MockHttpServletResponse deleted = response(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/users/" + userId(OPS_C)).with(csrf()), emergency);
        assertThat(deleted.getStatus()).as("削除は API も拒む").isEqualTo(403);
        assertThat(deleted.getHeader("X-SES-Error-Code")).as("緊急の手続の範囲で拒む（直前の確認の前）").isNotEqualTo(StepUpRequiredException.CODE);
        assertThat(userId(OPS_C)).isNotNull();

        // 3. 設定コードの発行（対象が管理者: 理由と15分以内の確認。登録した直後なので確認は済んでいる）
        String codeA = issue(emergency, OPS_A);
        String codeB = issue(emergency, OPS_B);
        String codeC = issue(emergency, OPS_C);

        // 4. 最初の設定: 設定コード → パスワード（BCrypt）と認証アプリ → 回復コード
        String secretA = activate(codeA).get(0);
        List<String> b = activate(codeB);
        String secretB = b.get(0);
        assertThat(jdbc.queryForObject("SELECT password FROM sys_user WHERE username = ?", String.class, OPS_A)).startsWith("$2");
        assertThat(securityValidator.countUnenrolledAdministrators()).isZero();
        assertThat(dailyAdministrators()).as("%s は初回の設定を終えるまで数えない", OPS_C).isEqualTo(2);
        activate(codeC);
        assertThat(dailyAdministrators()).as("初回の設定を終えた %s を数える", OPS_C).isEqualTo(3);
        assertThat(localPrivacyAdministrators()).containsExactly(OPS_A, OPS_B, OPS_C);

        // 5. 本物の POST /login → 確認コード
        MockHttpSession opsA = login(OPS_A, PASSWORD, "/mfa/challenge");
        assertThat(status(json(post("/api/security/mfa/verify"), code(nextCode(secretA))), opsA)).isEqualTo(200);

        // 6. 1名で機能を開く（IdP は無い）
        assertThat(status(get("/api/feature-enablement/units"), opsA)).isEqualTo(200);
        JsonNode preview = data(response(post("/api/feature-enablement/units/NF03/open-preview").with(csrf()), opsA));
        assertThat(preview.get("allowed").asBoolean()).isTrue();
        MockHttpServletResponse opened = response(json(post("/api/feature-enablement/units/NF03/open"),
                "{\"expectedVersion\":" + preview.get("version").asInt() + ",\"operationFingerprint\":\""
                        + preview.get("operationFingerprint").asText() + "\",\"reason\":\"LOCAL の方式の結合試験\",\"acknowledged\":true}"),
                opsA);
        assertThat(opened.getStatus()).as(opened.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_state WHERE feature_key = 'NF03' AND state = 'OPEN' "
                + "AND opened_by = ?", Long.class, userId(OPS_A))).isEqualTo(1L);

        // 7. 15分を過ぎた変更の前は確認を求め、確かめれば続けられる（読むだけの要求は止めない）
        clock.advance(Duration.ofMinutes(16));
        assertThat(status(get("/api/feature-enablement/units"), opsA)).isEqualTo(200);
        MockHttpServletResponse stale = response(post("/api/feature-enablement/units/NF03/open-preview").with(csrf()), opsA);
        assertThat(stale.getStatus()).isEqualTo(403);
        assertThat(stale.getHeader("X-SES-Error-Code")).isEqualTo(StepUpRequiredException.CODE);
        // F1b P3-6: 組織・外部の口座・会計の接続の変更と freee の接続の解除も同じく確認を求める（handler の前で止める）
        for (String path : List.of("/api/organizations", "/api/external-accounts", "/api/accounting/connections/1/status")) {
            MockHttpServletResponse guarded = response(json(post(path), "{}"), opsA);
            assertThat(guarded.getHeader("X-SES-Error-Code")).as(path).isEqualTo(StepUpRequiredException.CODE);
        }
        MockHttpServletResponse disconnect = response(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/integrations/freee").with(csrf()), opsA);
        assertThat(disconnect.getHeader("X-SES-Error-Code")).as("freee の接続の解除").isEqualTo(StepUpRequiredException.CODE);
        assertThat(status(json(post("/api/security/step-up"), code(nextCode(secretA))), opsA)).isEqualTo(200);
        assertThat(status(post("/api/feature-enablement/units/NF03/open-preview").with(csrf()), opsA)).isEqualTo(200);

        // 8. NF07: 開く条件の privacy-admin（2名）を、OIDC の provider と外部 ID の連携なしに数える（その場の評価）
        JsonNode evaluation = data(response(post("/api/feature-enablement/units/NF07_RETENTION/evaluate").with(csrf()), opsA));
        List<String> privacyChecks = new ArrayList<>();
        evaluation.get("checks").forEach(check -> {
            if (check.get("code").asText().startsWith("privacyAdmins.")) {
                privacyChecks.add(check.get("code").asText() + "=" + check.get("status").asText());
            }
        });
        assertThat(privacyChecks).containsExactly("privacyAdmins.valid=SATISFIED");

        // 9. 回復コードで入った session は機能の開放に使えない
        MockHttpSession recovery = login(OPS_B, PASSWORD, "/mfa/challenge");
        assertThat(status(json(post("/api/security/mfa/verify"), code(b.get(1))), recovery)).isEqualTo(200);
        assertThat(status(get("/api/feature-enablement/units"), recovery)).isEqualTo(403);
        assertThat(secretB).isNotBlank();

        // 10. 設定を外して再起動すると、期限の前でも緊急の入口を閉じ、緊急の口座の session を終える（ENT-AUTH-F1b P2-2）
        assertThat(status(get("/api/users"), emergency)).as("閉じる前は緊急の口座の session が使える").isEqualTo(200);
        restartWithoutEmergencySettings();
        Map<String, Object> closed = jdbc.queryForMap("SELECT status, closed_at FROM t_break_glass_incident WHERE incident_key = ?",
                EmergencyAccessMode.INCIDENT_KEY_PREFIX + TICKET);
        assertThat(closed.get("status")).isEqualTo("CLOSED");
        assertThat(closed.get("closed_at")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ?", Integer.class,
                EmergencyAccessMode.CLOSE_AUDIT_CODE)).isEqualTo(1);
        assertThat(status(get("/api/users"), emergency)).as("緊急の口座の session は失効した").isIn(401, 403);
        MockHttpServletResponse refused = response(post("/login").param("username", EMERGENCY).param("password", EMERGENCY_PASSWORD)
                .with(csrf()), new MockHttpSession());
        assertThat(refused.getRedirectedUrl()).as("緊急の口座は login できない").contains("/login").doesNotContain("/mfa/");
        assertThat(page("/login", new MockHttpSession())).doesNotContain("id=\"login-emergency-caption\"");
        awaitCount("SELECT COUNT(*) FROM t_notification WHERE type = 'ACCOUNT_SECURITY' AND recipient_user_id = ? "
                + "AND dedupe_key LIKE 'SECURITY:EMERGENCY_ACCESS_CLOSED:" + TICKET + ":%'", userId(OPS_A));
        // もう一度起動しても、閉じた incident には何もしない（監査は1件のまま）
        restartWithoutEmergencySettings();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ?", Integer.class,
                EmergencyAccessMode.CLOSE_AUDIT_CODE)).isEqualTo(1);

        // 11. 緊急の口座の登録し直し（ENT-BREAKGLASS-UI B2）
        resetEmergencyAccountByTwoAdministrators(secretA, secretB);
    }

    /**
     * 緊急の口座の登録し直し: 申請（A）→ 承認（B。設定コードは応答にだけ1回）→ 保持者が /activate でパスワードと認証アプリを設定する。
     * 設定が終わるまでは今の登録が残り、終えると入れ替わる（起動の条件は途中も後も満たす）。
     */
    private void resetEmergencyAccountByTwoAdministrators(String secretA, String secretB) throws Exception {
        // A と B は緊急の口座が発行した設定コードで設定した（別の管理者が変えた口座）ため、24時間は二人の確認に加われない
        clock.advance(Duration.ofHours(25));
        MockHttpSession opsA = login(OPS_A, PASSWORD, "/mfa/challenge");
        assertThat(status(json(post("/api/security/mfa/verify"), code(nextCode(secretA))), opsA)).isEqualTo(200);
        MockHttpSession opsB = login(OPS_B, PASSWORD, "/mfa/challenge");
        assertThat(status(json(post("/api/security/mfa/verify"), code(nextCode(secretB))), opsB)).isEqualTo(200);
        Long emergencyId = userId(EMERGENCY);
        String secretBefore = jdbc.queryForObject("SELECT encrypted_totp_secret FROM t_user_mfa WHERE user_id = ? AND deleted_flag = 0",
                String.class, emergencyId);

        // 画面: 日常の管理者には緊急の手続の tab と登録し直しの form を出す
        assertThat(page("/user/list", opsA)).contains("id=\"break-glass-pane\"", "id=\"break-glass-reset-form\"",
                "id=\"mfa-reset-available\"", "id=\"user-delete-available\"");
        JsonNode targets = data(response(get("/api/security/break-glass/account-resets/targets"), opsA));
        assertThat(targets.get("available").asBoolean()).isTrue();
        assertThat(targets.get("accounts")).hasSize(1);
        assertThat(targets.get("accounts").get(0).get("userId").asLong()).isEqualTo(emergencyId);
        assertThat(targets.get("accounts").get(0).get("enrolled").asBoolean()).isTrue();

        // 一般の発行では、緊急の口座用の目的も、緊急の口座への他の目的も出せない
        MockHttpServletResponse generic = response(json(post("/api/users/" + emergencyId + "/security/activation"),
                "{\"purpose\":\"BREAK_GLASS_RESET\",\"reason\":\"一般の発行\"}"), opsA);
        assertThat(generic.getStatus()).as(generic.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(409);
        MockHttpServletResponse other = response(json(post("/api/users/" + emergencyId + "/security/activation"),
                "{\"purpose\":\"MFA_RESET\",\"reason\":\"一般の発行\"}"), opsA);
        assertThat(other.getStatus()).as(other.getContentAsString(StandardCharsets.UTF_8)).isNotEqualTo(200);
        assertThat(resetCodes(emergencyId)).isZero();

        // 申請（承認の前は設定コードを出さない。重ねた申請と起票者の承認は拒む）
        long incidentId = data(response(json(post("/api/security/break-glass/account-resets"),
                "{\"targetUserId\":" + emergencyId + ",\"reason\":\"端末の紛失\",\"correlationId\":\"CHG-2026-12\"}"), opsA)).asLong();
        assertThat(resetCodes(emergencyId)).as("承認の前は出さない").isZero();
        assertThat(response(json(post("/api/security/break-glass/account-resets"),
                "{\"targetUserId\":" + emergencyId + ",\"reason\":\"重ねた申請\",\"correlationId\":\"CHG-2026-13\"}"), opsB)
                .getStatus()).isEqualTo(409);
        assertThat(response(post("/api/security/break-glass/account-resets/" + incidentId + "/approve").with(csrf()), opsA)
                .getStatus()).as("起票者は承認できない").isEqualTo(409);
        JsonNode listed = data(response(get("/api/security/break-glass/incidents"), opsB)).get("records").get(0);
        assertThat(listed.get("kind").asText()).isEqualTo("ACCOUNT_RESET");
        assertThat(listed.get("status").asText()).isEqualTo("PENDING");
        assertThat(listed.get("requestedByMe").asBoolean()).isFalse();
        assertThat(listed.get("targetUserId").asLong()).isEqualTo(emergencyId);

        // 承認（別の管理者）: 設定コードは応答にだけ1回。行は閉じ、login を許す行にならない
        MockHttpServletResponse approved = response(post("/api/security/break-glass/account-resets/" + incidentId + "/approve")
                .with(csrf()), opsB);
        JsonNode issued = data(approved);
        assertThat(approved.getHeader("Cache-Control")).contains("no-store");
        String resetCode = issued.get("code").asText();
        assertThat(issued.get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
        assertThat(issued.get("path").asText()).isEqualTo("/activate#" + resetCode);
        Map<String, Object> row = jdbc.queryForMap("SELECT status, approved_by_1, idp_outage_confirmed FROM t_break_glass_incident "
                + "WHERE id = ?", incidentId);
        assertThat(row.get("status")).isEqualTo("CLOSED");
        assertThat(((Number) row.get("approved_by_1")).longValue()).isEqualTo(userId(OPS_B));
        assertThat(((Number) row.get("idp_outage_confirmed")).intValue()).isZero();
        assertThat(response(post("/api/security/break-glass/account-resets/" + incidentId + "/approve").with(csrf()), opsA)
                .getStatus()).as("承認は1回だけ").isEqualTo(409);
        assertThat(resetCodes(emergencyId)).isEqualTo(1);
        assertThat(codeState(opsB, incidentId)).as("一覧の行は、出したコードの今の状態を出す（review P3-3）").isEqualTo("UNUSED");

        // 使う前: 今の登録が残り、起動の条件（緊急の口座の登録済み1件）を満たしたまま
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> assertThat(check.satisfied()).isTrue());
        JsonNode state = data(response(json(post("/api/auth/activation/inspect"), code(resetCode)), new MockHttpSession()));
        assertThat(state.get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
        assertThat(state.get("needsCurrentPassword").asBoolean()).as("新しい保持者も使える").isFalse();
        assertThat(state.get("needsNewPassword").asBoolean()).isTrue();
        assertThat(state.get("needsEnrollment").asBoolean()).isTrue();

        // 使う: パスワードと認証アプリが入れ替わる。起動の条件は後も満たす
        List<String> replaced = activate(resetCode);
        assertThat(passwordEncoder.matches(PASSWORD, jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class,
                emergencyId))).isTrue();
        assertThat(passwordEncoder.matches(EMERGENCY_PASSWORD, jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?",
                String.class, emergencyId))).as("前の保持者のパスワードは使えない").isFalse();
        assertThat(jdbc.queryForObject("SELECT encrypted_totp_secret FROM t_user_mfa WHERE user_id = ? AND deleted_flag = 0",
                String.class, emergencyId)).isNotEqualTo(secretBefore);
        assertThat(replaced.get(1)).as("新しい回復コード").isNotBlank();
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> assertThat(check.satisfied()).isTrue());
        assertThat(response(json(post("/api/auth/activation/inspect"), code(resetCode)), new MockHttpSession()).getStatus())
                .as("2回目は使えない").isNotEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code IN (?, ?)", Integer.class,
                "BREAK_GLASS_ACCOUNT_RESET_REQUESTED", "BREAK_GLASS_ACCOUNT_RESET_APPROVED")).isEqualTo(2);
        assertThat(codeState(opsB, incidentId)).as("設定を終えたコード").isEqualTo("USED");

        // 取消し: 発行して未使用のコードは、緊急の口座の「口座の安全」に出て、そこから取り消せる（独立 review P3-4）
        long withdrawn = data(response(json(post("/api/security/break-glass/account-resets"),
                "{\"targetUserId\":" + emergencyId + ",\"reason\":\"渡し誤り\",\"correlationId\":\"CHG-2026-14\"}"), opsB))
                .asLong();
        String toRevoke = data(response(post("/api/security/break-glass/account-resets/" + withdrawn + "/approve").with(csrf()), opsA))
                .get("code").asText();
        JsonNode beforeRevoke = data(response(get("/api/users/" + emergencyId + "/security"), opsA)).get("activations");
        assertThat(beforeRevoke).hasSize(1);
        assertThat(beforeRevoke.get(0).get("purpose").asText()).isEqualTo("BREAK_GLASS_RESET");
        assertThat(data(response(delete("/api/users/" + emergencyId + "/security/activation")
                .param("purpose", "BREAK_GLASS_RESET").with(csrf()), opsA)).asBoolean()).isTrue();
        assertThat(data(response(get("/api/users/" + emergencyId + "/security"), opsA)).get("activations")).isEmpty();
        assertThat(response(json(post("/api/auth/activation/inspect"), code(toRevoke)), new MockHttpSession()).getStatus())
                .as("取り消したコードは使えない").isNotEqualTo(200);
        assertThat(codeState(opsB, withdrawn)).as("取り消したコード").isEqualTo("REVOKED");
        assertThat(codeState(opsB, incidentId)).as("前の行は変わらない").isEqualTo("USED");
        // 同じ承認者の次の承認と発行の時刻を分ける（一覧は、対象・承認者・承認の時刻の前後で発行の行を引く）
        clock.advance(Duration.ofSeconds(10));
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> assertThat(check.satisfied()).isTrue());

        // 期限: 承認から24時間を過ぎた設定コードは使えない（新しい申請と承認。起票者と承認者を入れ替えても同じ規則）
        long second = data(response(json(post("/api/security/break-glass/account-resets"),
                "{\"targetUserId\":" + emergencyId + ",\"reason\":\"保持者の交代\",\"correlationId\":\"CHG-2026-15\"}"), opsB))
                .asLong();
        String expiring = data(response(post("/api/security/break-glass/account-resets/" + second + "/approve").with(csrf()), opsA))
                .get("code").asText();
        assertThat(codeState(opsB, second)).isEqualTo("UNUSED");
        assertThat(codeState(opsB, withdrawn)).as("同じ承認者の前の行は取り消しのまま").isEqualTo("REVOKED");
        clock.advance(Duration.ofHours(25));
        assertThat(response(json(post("/api/auth/activation/inspect"), code(expiring)), new MockHttpSession()).getStatus())
                .as("期限の後は使えない").isNotEqualTo(200);
        assertThat(securityValidator.checkAdministratorConditions()).allSatisfy(check -> assertThat(check.satisfied()).isTrue());
    }

    /** 「緊急の手続」の一覧の、その行の設定コードの状態（出さない時は null）。 */
    private String codeState(MockHttpSession session, long incidentId) throws Exception {
        for (JsonNode row : data(response(get("/api/security/break-glass/incidents"), session)).get("records")) {
            if (row.get("id").asLong() == incidentId) {
                JsonNode state = row.get("codeState");
                return state == null || state.isNull() ? null : state.asText();
            }
        }
        throw new AssertionError("一覧に行が無い: " + incidentId);
    }

    private int resetCodes(Long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE user_id = ? AND purpose = 'BREAK_GLASS_RESET'",
                Integer.class, userId);
    }

    /** EMERGENCY_ACCESS_* の無い prod の起動の最後（ApplicationReadyEvent）と同じ処理を、この context の部品で行う。 */
    private void restartWithoutEmergencySettings() {
        org.springframework.mock.env.MockEnvironment withoutSettings = new org.springframework.mock.env.MockEnvironment();
        withoutSettings.setActiveProfiles("prod");
        EmergencyAccessMode restarted = new EmergencyAccessMode(withoutSettings, clock,
                applicationContext.getBeanProvider(OidcSecurityProperties.class),
                applicationContext.getBeanProvider(com.ses.mapper.SysUserMapper.class),
                applicationContext.getBeanProvider(com.ses.mapper.BreakGlassIncidentMapper.class),
                applicationContext.getBeanProvider(com.ses.service.AuditLogService.class),
                applicationContext.getBeanProvider(com.ses.service.security.SecurityNotifier.class),
                applicationContext.getBeanProvider(org.springframework.transaction.PlatformTransactionManager.class),
                applicationContext.getBeanProvider(ProductionBootstrapMode.class),
                applicationContext.getBeanProvider(com.ses.mapper.UserMfaMapper.class),
                applicationContext.getBeanProvider(com.ses.service.security.PersistentSessionService.class));
        restarted.validateAtStartup();
        restarted.openWhenReady();
    }

    /** 起動時検査と同じ照会で数えた日常の管理者の人数。 */
    private int dailyAdministrators() {
        return securityValidator.checkAdministratorConditions().stream()
                .filter(check -> check.condition() == AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS)
                .findFirst().orElseThrow().count();
    }

    /** NF07 の開放の条件が LOCAL の方式で数える privacy-admin（緊急の口座と admin を除く前の照会の結果）。 */
    private List<String> localPrivacyAdministrators() {
        return applicationContext.getBean(com.ses.mapper.UserPermissionGroupMapper.class)
                .selectEffectiveLocalPrivacyAdminUsernames("default", "管理者");
    }

    // ---------------------------------------------------------------- helper

    private String issue(MockHttpSession operator, String username) throws Exception {
        MockHttpServletResponse issued = response(json(post("/api/users/" + userId(username) + "/security/activation"),
                "{\"purpose\":\"INITIAL\",\"reason\":\"LOCAL の方式の最初の設定\"}"), operator);
        assertThat(issued.getStatus()).as(issued.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return data(issued).get("code").asText();
    }

    /** 設定コードで設定し、[secret, 回復コード1つ目] を返す。 */
    private List<String> activate(String activationCode) throws Exception {
        MockHttpServletResponse authenticator = response(json(post("/api/auth/activation/authenticator"),
                "{\"code\":\"" + activationCode + "\"}"), new MockHttpSession());
        assertThat(authenticator.getStatus()).as(authenticator.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        String secret = data(authenticator).get("secret").asText();
        MockHttpServletResponse completed = response(json(post("/api/auth/activation/complete"),
                objectMapper.writeValueAsString(Map.of("code", activationCode, "newPassword", PASSWORD,
                        "confirmationCode", nextCode(secret)))), new MockHttpSession());
        assertThat(completed.getStatus()).as(completed.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        List<String> result = new ArrayList<>();
        result.add(secret);
        result.add(data(completed).get("recoveryCodes").get(0).asText());
        return result;
    }

    private MockHttpSession login(String username, String password, String expectedRedirect) throws Exception {
        MockHttpSession session = new MockHttpSession();
        MockHttpServletResponse response = response(post("/login").param("username", username).param("password", password)
                .with(csrf()), session);
        String redirect = response.getRedirectedUrl() == null ? null : response.getRedirectedUrl().replaceFirst("^https://localhost", "");
        assertThat(redirect).as(username).isEqualTo(expectedRedirect);
        return session;
    }

    /** 時計を1区切り進め、その区切りの本物の確認コードを返す（前に使った区切りと重ならない）。 */
    private String nextCode(String secret) {
        clock.advance(Duration.ofSeconds(30));
        return TotpUtil.code(secret, clock.instant().getEpochSecond() / 30, 6);
    }

    private void awaitCount(String sql, Object... args) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            Integer count = jdbc.queryForObject(sql, Integer.class, args);
            if (count != null && count > 0) {
                return;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        }
        throw new AssertionError("行が現れません: " + sql);
    }

    private String page(String uri, MockHttpSession session) throws Exception {
        MockHttpServletResponse response = response(get(uri).accept(MediaType.TEXT_HTML), session);
        assertThat(response.getStatus()).as(uri).isEqualTo(200);
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private static String code(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body).with(csrf());
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8)).get("data");
    }

    private int status(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        return response(request, session).getStatus();
    }

    private MockHttpServletResponse response(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(request.session(session).with(viaAlb())).andReturn().getResponse();
        SecurityContextHolder.clearContext();
        return response;
    }

    private Long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    /** ALB（信頼する proxy）経由の HTTPS の要求。 */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor viaAlb() {
        return request -> {
            request.setRemoteAddr("10.0.0.5");
            request.addHeader("X-Forwarded-Proto", "https");
            // 実の container と同じく cookie で届いた session を有効として扱う（Spring 7.1 の mock の既定は無効で、login の session 固定の保護を通らない）。
            request.setRequestedSessionIdValid(true);
            return request;
        };
    }
}
