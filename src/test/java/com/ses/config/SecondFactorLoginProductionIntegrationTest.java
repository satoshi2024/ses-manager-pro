package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.util.TotpUtil;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.AuditLogService;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.UserActivationPurpose;
import com.ses.service.security.UserActivationService;
import com.ses.test.DisableDefaultTenantTestContext;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * ENT-AUTH-D: {@code prod} profile の実際の filter の鎖・DB・BCrypt・TOTP で、緊急の口座と bootstrap の二要素の login を通す。第二要素の
 * 印は手で立てず、全て {@code POST /login} → {@code POST /api/security/mfa/*} の本物の code で作る。
 *
 * <p>login・検証・logout・失効の途中と並んで走る要求（A3 review N2）は、別の thread の要求を「永続 session の検査の後・第二要素の判定の前」
 * （action 権限の判定）で止め、順序を latch で固定して確かめる（sleep に頼らない）。commit した行を別の thread が読むため class の
 * transaction を持たず、専用の H2 と {@code @AfterEach} の削除で隔離する。</p>
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:ent_auth_second_factor;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        "app.security.oidc.enabled=false",
        "app.security.oidc.local-login-enabled=true",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.break-glass-usernames=" + SecondFactorLoginProductionIntegrationTest.BREAK_GLASS + ",ent-auth-sf-bg-2",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.enabled=true",
        "app.security.session.allow-untracked-sessions=false",
        "app.security.session.hash-key=test-production-session-hash-key-0001",
        "app.security.session.max-concurrent-sessions=5",
        "app.security.login-throttle.account-per-source=10",
        "app.security.login-throttle.per-source=300",
        "app.security.login-throttle.per-source-restricted=30",
        "app.security.trusted-proxies=10.0.0.0/24",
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
@Import(SecondFactorLoginProductionIntegrationTest.ClockConfiguration.class)
class SecondFactorLoginProductionIntegrationTest {

    static final String BREAK_GLASS = "ent-auth-sf-bg-1";
    private static final String SALES = "ent-auth-sf-sales";
    private static final String BOOTSTRAP_ADMIN = ProductionBootstrapMode.BOOTSTRAP_USERNAME;
    private static final String PASSWORD = "Second-Factor-2026";
    private static final String CREATED = "ent-auth-sf-created";
    /** {@link #requireLocalUsers} が「一般の local の利用者」とする名前。 */
    private static final java.util.Set<String> LOCAL_NAMES = java.util.Set.of(SALES, CREATED);
    /** incident で許した業務の API（緊急の口座が第二要素の後に使える）。 */
    private static final String BUSINESS_API = "/api/skill-tags";
    private static final AdvancingClock CLOCK = new AdvancingClock();
    private static final String CSRF_TOKEN = "ent-auth-sf-csrf-token";
    /** 一般の local の利用者の「必須」（次の batch で判定の部品が返す値）。 */
    private static final MfaRequirementPolicy.Requirement LOCAL_USER = MfaRequirementPolicy.Requirement.LOCAL_USER;

    @TestConfiguration
    static class ClockConfiguration {

        @Bean
        @Primary
        Clock secondFactorTestClock() {
            return CLOCK;
        }

        /** 期限内の初回 bootstrap（完了 marker 無し）。 */
        @Bean
        @Primary
        ProductionBootstrapMode activeProductionBootstrapMode() {
            ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
            properties.setEnabled(true);
            properties.setExpiresAt(OffsetDateTime.ofInstant(CLOCK.instant().plus(Duration.ofHours(20)), CLOCK.getZone()).toString());
            return new ProductionBootstrapMode(properties, true, CLOCK, ProductionBootstrapModeTest.notCompletedLatch());
        }
    }

    /** 進められる時計（既定の zone。TOTP の区切りを1つずつ進め、期限の試験で先へ飛ばす）。 */
    static final class AdvancingClock extends Clock {

        /** 秒に揃える（DB の列の精度への丸めで、期限ちょうどの判定が実行ごとに変わらないように）。 */
        private final Instant initial = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        private volatile Instant instant = initial;

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        /** 大きく進めた試験の後で戻す（bootstrap の期限を他の試験へ持ち越さない）。 */
        void restore() {
            instant = initial;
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
    /** 要求を「永続 session の検査の後・第二要素の判定の前」で止めるための spy。 */
    @MockitoSpyBean
    private AuthorizationService authorizationService;
    /** login・検証の完了の途中で止めるための spy。 */
    @MockitoSpyBean
    private PersistentSessionService persistentSessionService;

    /** 「必須か」の判定だけを替える試験のための spy。 */
    @MockitoSpyBean
    private MfaRequirementPolicy requirementPolicy;

    /** code の照合の直前で止める（先払いの上限を確かめる）ための spy。 */
    @MockitoSpyBean
    private MfaService mfaService;

    /** 行が済んだ（commit した）後・印を消す前で止めるための spy。 */
    @MockitoSpyBean
    private com.ses.service.security.AccountLockService accountLockService;

    /** 必須の監査を書けない時の試験のための spy。 */
    @MockitoSpyBean
    private AuditLogService auditLogService;

    /** 通知を書けない時の試験のための spy。 */
    @MockitoSpyBean
    private com.ses.service.notification.NotificationOutboxService notificationOutboxService;

    /** 優遇の記録を書けない時の試験のための spy。 */
    @MockitoSpyBean
    private com.ses.service.security.LoginThrottle loginThrottle;

    @Autowired
    private SecondFactorAccess secondFactorAccess;
    @Autowired
    private org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor taskExecutor;
    @Autowired
    private LoginThrottleProperties loginThrottleProperties;
    @Autowired
    private UserActivationService activationService;
    @Autowired
    private com.ses.service.security.LoginProtectionCleanupScheduler cleanupScheduler;
    @Autowired
    private com.ses.service.security.SensitiveActorPolicy sensitiveActorPolicy;
    @Autowired
    private com.ses.service.security.impl.MfaKeyInventory mfaKeyInventory;
    @Autowired
    private com.ses.service.security.AccountActivityService accountActivityService;
    @Autowired
    private com.ses.service.security.AdministratorMfaResetService mfaResetService;
    @Autowired
    private com.ses.service.SysUserService sysUserService;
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
    private MfaSecurityProperties mfaSecurityProperties;
    @Autowired
    private ProductionBootstrapMode productionBootstrapMode;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private Clock clock;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void seed() {
        cleanup();
        // 管理者の継続性の条件は、起動検査の mock が「判定しない」と答える（この試験の対象ではない）
        org.mockito.Mockito.when(productionSecurityConfigurationValidator.checkAdministratorConditions()).thenReturn(
                java.util.Arrays.stream(AdministratorConditionCheck.Condition.values())
                        .map(condition -> AdministratorConditionCheck.notEvaluated(condition, 0)).toList());
        String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
        for (String[] user : new String[][]{{BREAK_GLASS, "管理者"}, {SALES, "営業"}}) {
            jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                    + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, ?, 1, 0, 0, 0)", user[0], hash,
                    user[0], user[1]);
        }
        assertThat(jdbc.update("UPDATE sys_user SET password = ?, failed_count = 0, locked_until = NULL, status = 1, "
                + "tenant_id = 'default', password_change_required = 0 WHERE username = ?", hash, BOOTSTRAP_ADMIN)).isEqualTo(1);
        LocalDateTime now = LocalDateTime.now(CLOCK);
        jdbc.update("INSERT INTO t_break_glass_incident (tenant_id, incident_key, status, reason, idp_outage_confirmed, "
                        + "correlation_id, allowed_actions, requested_by, approved_by_1, approved_at_1, approved_by_2, "
                        + "approved_at_2, enabled_from, enabled_until, deleted_flag) "
                        + "VALUES ('default', 'ENT-AUTH-D', 'ACTIVE', '試験', 1, 'ENT-AUTH-D', 'skill-tag.view,engineer.view', "
                        + "?, ?, ?, ?, ?, ?, ?, 0)", userId(SALES), userId(BOOTSTRAP_ADMIN), now, userId(BREAK_GLASS), now,
                now.minusMinutes(1), now.plusHours(2));
    }

    @AfterEach
    void cleanup() {
        awaitNotifications();
        reset(authorizationService, persistentSessionService, requirementPolicy, mfaService, auditLogService, accountLockService,
                notificationOutboxService, loginThrottle);
        SecurityContextHolder.clearContext();
        CLOCK.restore();
        loginThrottleProperties.setPerSource(300);
        for (String table : List.of("t_login_throttle", "t_login_known_source", "t_account_security_event", "t_user_activation",
                "t_mfa_attempt_guard", "t_mfa_recovery_code", "t_user_mfa", "t_user_session",
                "t_break_glass_incident", "t_notification_outbox", "t_notification_read", "t_notification", "t_audit_log")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id IN (SELECT id FROM sys_user WHERE username LIKE 'ent-auth-sf-%')");
        jdbc.update("DELETE FROM m_permission_group WHERE group_name = 'ENT-AUTH-E'");
        jdbc.update("DELETE FROM sys_user WHERE username LIKE 'ent-auth-sf-%'");
    }

    @Test
    void prodの構成は明示した値になっている() {
        assertThat(environment.acceptsProfiles(Profiles.of("prod"))).isTrue();
        assertThat(environment.acceptsProfiles(Profiles.of("test"))).isFalse();
        assertThat(passwordEncoder).isInstanceOf(BCryptPasswordEncoder.class);
        assertThat(clock).isSameAs(CLOCK);
        assertThat(oidcSecurityProperties.isEnabled()).isFalse();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).isTrue();
        assertThat(oidcSecurityProperties.isBreakGlassLoginEnabled()).isTrue();
        assertThat(oidcSecurityProperties.getTenantId()).isEqualTo("default");
        assertThat(oidcSecurityProperties.isBreakGlassUsername(BREAK_GLASS)).isTrue();
        assertThat(mfaSecurityProperties.isEnabled()).isTrue();
        assertThat(mfaSecurityProperties.isRequiredForBreakGlass()).isTrue();
        assertThat(mfaSecurityProperties.getRecoveryCodeCount()).isEqualTo(10);
        assertThat(mfaSecurityProperties.isLegacyFormatsReadable()).as("prod は旧い形式を読まない（B12）").isFalse();
        assertThat(mfaSecurityProperties.getLongWindowMaxAttempts()).isEqualTo(20);
        assertThat(persistentSessionProperties.isEnabled()).isTrue();
        assertThat(persistentSessionProperties.isAllowUntrackedSessions()).isFalse();
        assertThat(persistentSessionProperties.getMaxConcurrentSessions()).isEqualTo(5);
        assertThat(productionBootstrapMode.isActive()).isTrue();
        LoginThrottleProperties defaults = new LoginThrottleProperties();
        assertThat(List.of(loginThrottleProperties.getAccountPerSource(), loginThrottleProperties.getPerSource(),
                loginThrottleProperties.getPerSourceRestricted())).isEqualTo(List.of(defaults.getAccountPerSource(),
                defaults.getPerSource(), defaults.getPerSourceRestricted()));
    }

    // ---------------------------------------------------------------- A4・A5

    @Test
    void 緊急の口座は第一要素だけでは何も使えず失敗回数も消えず第二要素の後に成立する() throws Exception {
        List<Long> active = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            active.add(insertActiveSession(BREAK_GLASS, i));
        }
        jdbc.update("UPDATE sys_user SET failed_count = 3 WHERE username = ?", BREAK_GLASS);

        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        assertThat(failedCount(BREAK_GLASS)).as("第一要素の成功だけでは消さない").isEqualTo(3);
        assertThat(activeSessions(BREAK_GLASS)).as("第一要素だけの login は、本人の session を押し出さない").containsExactlyInAnyOrderElementsOf(active);
        Map<String, Object> pendingRow = sessionRow(session);
        assertThat(pendingRow.get("SECOND_FACTOR_PENDING").toString()).isEqualTo("1");
        LocalDateTime expiresAt = ((java.sql.Timestamp) pendingRow.get("EXPIRES_AT")).toLocalDateTime();
        assertThat(Duration.between(LocalDateTime.now(CLOCK), expiresAt)).isBetween(Duration.ofMinutes(10).minusSeconds(1),
                Duration.ofMinutes(10).plusSeconds(1));
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(403);
        assertThat(status(get("/api/security/sessions"), session)).isEqualTo(403);
        assertThat(redirect(get("/engineer/list"), session)).as("登録の無い人は登録の画面へ").isEqualTo("/mfa/setup");

        String firstFactorId = session.getId();
        Object handle = session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE);
        enroll(session);

        assertThat(session.getId()).as("検証の後に session ID を替える").isNotEqualTo(firstFactorId);
        assertThat(session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE)).isEqualTo(handle);
        assertThat(failedCount(BREAK_GLASS)).isZero();
        assertThat(sessionRow(session).get("SECOND_FACTOR_PENDING").toString()).isEqualTo("0");
        assertThat(activeSessions(BREAK_GLASS)).as("第二要素の後に数え、上限を超えた古い1つを押し出す").hasSize(5)
                .doesNotContain(active.get(4));
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
        assertThat(auditCodes()).contains("BREAK_GLASS_LOGIN_SUCCESS", "BREAK_GLASS_MFA_ENABLED");
        // 済んだ session は10分で切れない
        CLOCK.advance(Duration.ofMinutes(11));
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
        // logout は替えた後の session の行を失効させ、同じ session は使えない
        mockMvc.perform(post("/logout").session(session).with(viaAlb()).with(csrf())).andReturn();
        assertThat(session.isInvalid()).isTrue();
        assertThat(jdbc.queryForObject("SELECT revoke_reason FROM t_user_session WHERE session_id_hash = ?", String.class, handle))
                .isEqualTo("LOGOUT");
    }

    @Test
    void 登録済みの緊急の口座は本物の確認コードで入り誤りや使い回しでは入れない() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(session, wrongCode(secret)).getStatus()).isEqualTo(401);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(403);
        String code = nextCode(secret);
        assertThat(verify(session, code).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);

        MockHttpSession replay = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(replay, code).getStatus()).as("同じ code の使い回し").isEqualTo(401);
        assertThat(status(get(BUSINESS_API), replay)).isEqualTo(403);
        assertThat(auditCodes()).contains("BREAK_GLASS_MFA_VERIFIED");
    }

    @Test
    void 第二要素の前のsessionは10分で切れ行も数えない() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        CLOCK.advance(Duration.ofMinutes(10).plusSeconds(1));
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();

        // 対照: 期限の内なら成立する
        MockHttpSession inTime = login(BREAK_GLASS, "/mfa/challenge");
        CLOCK.advance(Duration.ofMinutes(9));
        assertThat(verify(inTime, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), inTime)).isEqualTo(200);
    }

    @Test
    void 第一要素の後に失効させられたloginは第二要素を済ませても成立しない() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        // filter の後・完了の前に失効した（パスワードの変更・無効化・管理者の失効と並んだ）
        doAnswer(call -> {
            jdbc.update("UPDATE t_user_session SET revoked_at = ?, revoke_reason = 'PASSWORD_CHANGED' WHERE session_id_hash = ?",
                    LocalDateTime.now(CLOCK), session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE));
            return call.callRealMethod();
        }).when(persistentSessionService).completeSecondFactor(any(), any());

        MockHttpServletResponse response = verify(session, nextCode(secret));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(json(response).get("message").asText()).contains("もう一度ログインしてください");
        assertThat(session.isInvalid()).isTrue();
        // 対照: 失効していなければ同じ構成で成立する
        reset(persistentSessionService);
        MockHttpSession again = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(again, nextCode(secret)).getStatus()).isEqualTo(200);
    }

    @Test
    void csrfTokenは検証でsession_IDを替えた後もそのまま使える() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        Cookie token = new Cookie("XSRF-TOKEN", java.util.UUID.randomUUID().toString());
        MockHttpServletResponse setup = withToken(post("/api/security/mfa/setup"), session, token, "{}");
        String secret = json(setup).get("data").get("secret").asText();
        String before = session.getId();
        MockHttpServletResponse enabled = withToken(post("/api/security/mfa/enable"), session, token, body(nextCode(secret)));
        assertThat(enabled.getStatus()).isEqualTo(200);
        assertThat(session.getId()).isNotEqualTo(before);
        assertThat(enabled.getCookie("XSRF-TOKEN")).as("検証で token を替えない（画面の次の要求が 403 にならない）").isNull();
        assertThat(withToken(post("/api/security/sessions/revoke-others"), session, token, "{}").getStatus()).isEqualTo(200);
        // 対照: token が違えば拒否する
        assertThat(withToken(post("/api/security/sessions/revoke-others"), session, new Cookie("XSRF-TOKEN", "other"), token.getValue(),
                "{}").getStatus()).isEqualTo(403);
    }

    @Test
    void bootstrapはパスワードの変更の後に本物の確認コードで成立し入口だけを使える() throws Exception {
        jdbc.update("UPDATE sys_user SET password_change_required = 1, failed_count = 2 WHERE username = ?", BOOTSTRAP_ADMIN);
        MockHttpSession session = login(BOOTSTRAP_ADMIN, "/password/change");
        assertThat(status(post("/api/security/mfa/setup").with(csrf()), session)).isEqualTo(403);
        assertThat(mockMvc.perform(put("/api/profile/password").session(session).with(viaAlb()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Changed-Second-2026\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(status(get("/api/users"), session)).isEqualTo(403);
        assertThat(redirect(get("/user/list"), session)).isEqualTo("/mfa/setup");
        assertThat(failedCount(BOOTSTRAP_ADMIN)).as("第二要素の前は失敗回数を消さない").isEqualTo(2);

        enroll(session);

        assertThat(failedCount(BOOTSTRAP_ADMIN)).isZero();
        assertThat(status(get("/api/users"), session)).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).as("入口の外").isEqualTo(403);
        assertThat(auditCodes()).contains("BOOTSTRAP_LOGIN_SUCCESS", "BOOTSTRAP_MFA_ENABLED");
        // 同じ口座の次の login は登録済みの確認へ進む（失敗回数・session の登録は第二要素の後）
        jdbc.update("UPDATE sys_user SET failed_count = 1 WHERE username = ?", BOOTSTRAP_ADMIN);
        MockHttpSession next = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", BOOTSTRAP_ADMIN).param("password", "Changed-Second-2026").with(csrf()),
                next)).isEqualTo("/mfa/challenge");
        assertThat(failedCount(BOOTSTRAP_ADMIN)).isEqualTo(1);
    }

    @Test
    void 必須でない利用者のloginは従来どおり第一要素で成立し失敗回数を消す() throws Exception {
        jdbc.update("UPDATE sys_user SET failed_count = 2 WHERE username = ?", SALES);
        MockHttpSession session = login(SALES, "/");
        assertThat(failedCount(SALES)).isZero();
        assertThat(sessionRow(session).get("SECOND_FACTOR_PENDING").toString()).isEqualTo("0");
        assertThat(session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE)).isNull();
        assertThat(status(get("/api/notifications"), session)).isEqualTo(200);
        // 認証アプリの入口と安全の設定は開かない（到達できるのは今使える人だけ）
        assertThat(status(post("/api/security/mfa/setup").with(csrf()), session)).isEqualTo(403);
        assertThat(status(post("/api/security/step-up").contentType(MediaType.APPLICATION_JSON).content(body("000000")).with(csrf()),
                session)).isEqualTo(403);
        assertThat(status(get("/security/settings").accept(MediaType.TEXT_HTML), session)).isEqualTo(404);
    }

    /**
     * 次の batch（{@code LOGIN_MODE}）の形: 一般の local の利用者を必須にするのに要るのは、{@code MfaRequirementPolicy} の判定だけ。login・
     * filter・登録・確認・画面・安全の設定は、変えずに同じ流れで動く。
     */
    @Test
    void 必須かの判定だけを変えれば一般の利用者も同じ流れで二要素になる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        jdbc.update("UPDATE sys_user SET failed_count = 2 WHERE username = ?", SALES);

        MockHttpSession unenrolled = login(SALES, "/mfa/setup");
        assertThat(status(get(BUSINESS_API), unenrolled)).isEqualTo(403);
        assertThat(redirect(get("/engineer/list"), unenrolled)).isEqualTo("/mfa/setup");
        assertThat(failedCount(SALES)).isEqualTo(2);
        assertThat(sessionRow(unenrolled).get("SECOND_FACTOR_PENDING").toString()).isEqualTo("1");
        assertThat(auditCodes()).contains("LOGIN_FIRST_FACTOR").doesNotContain("LOGIN_SUCCESS");
        // パスワードだけで認証アプリを登録する道は無い（B5）。設定コードの画面で登録する
        assertThat(page("/mfa/setup", unenrolled)).contains("id=\"mfa-activation-required\"");
        for (String step : List.of("setup", "enable")) {
            MockHttpServletResponse refused = response(json(post("/api/security/mfa/" + step), body("123456")), unenrolled);
            assertThat(refused.getStatus()).isEqualTo(403);
            assertThat(json(refused).get("message").asText()).contains("設定コード");
        }
        String secret = enrolledSales();
        assertThat(status(get(BUSINESS_API), unenrolled)).as("設定の前の session は失効する").isEqualTo(401);
        MockHttpSession session = login(SALES, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
        assertThat(failedCount(SALES)).isZero();
        assertThat(auditCodes()).contains("MFA_VERIFIED", "LOGIN_SUCCESS").doesNotContain("BREAK_GLASS_MFA_ENABLED",
                "BOOTSTRAP_MFA_ENABLED");
        assertThat(page("/security/settings", session)).contains("id=\"security-sessions\"");
        assertThat(page("/engineer/list", session)).contains("href=\"/security/settings\"");

        MockHttpSession next = login(SALES, "/mfa/challenge");
        assertThat(verify(next, wrongCode(secret)).getStatus()).isEqualTo(401);
        assertThat(status(get(BUSINESS_API), next)).isEqualTo(403);
        assertRefused(during(get(BUSINESS_API), next, "completeSecondFactor", () -> verify(next, nextCode(secret))));
        assertThat(status(get(BUSINESS_API), next)).isEqualTo(200);
        assertThat(auditCodes()).contains("MFA_VERIFIED");
    }

    // ---------------------------------------------------------------- B・C

    @Test
    void 回復コードで入ると監査と通知が残り登録し直しだけができ同じcodeは使えない() throws Exception {
        MockHttpSession first = login(BREAK_GLASS, "/mfa/setup");
        List<String> codes = enroll(first);
        assertThat(codes).hasSize(10);
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");

        assertThat(verify(session, codes.get(3).toLowerCase()).getStatus()).isEqualTo(200);

        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(auditCodes()).contains("MFA_RECOVERY_CODE_USED");
        awaitNotifications();
        assertThat(jdbc.queryForList("SELECT message FROM t_notification WHERE recipient_user_id = ? AND type = 'ACCOUNT_SECURITY'",
                String.class, userId(BREAK_GLASS))).anySatisfy(message -> assertThat(message).contains("securityNotice.recoveryCodeUsed.message").contains("\"9\""));
        JsonNode state = json(response(get("/api/security/mfa/status"), session)).get("data");
        assertThat(state.get("method").asText()).isEqualTo("RECOVERY_CODE");
        assertThat(state.get("remainingRecoveryCodes").asInt()).isEqualTo(9);
        assertThat(state.get("reenrollRecommended").asBoolean()).isTrue();
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
        assertThat(status(post("/api/security/mfa/recovery-codes").with(csrf()), session)).isEqualTo(403);
        assertThat(status(json(post("/api/security/step-up"), body("000000")), session)).isEqualTo(403);

        MockHttpSession reuse = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(reuse, codes.get(3)).getStatus()).isEqualTo(401);

        // 登録し直せて、その session は回復コードで入ったまま。入り直せば TOTP の session になる
        enroll(session);
        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(reuse.isInvalid() || verify(reuse, codes.get(4)).getStatus() == 401).as("登録し直した session 以外は失効").isTrue();
        MockHttpSession after = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(after, codes.get(4)).getStatus()).as("前の回復コードは全て無効").isEqualTo(401);
    }

    @Test
    void 登録し直しの途中も今の認証アプリが使えstep_upは15分で切れる() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        MockHttpServletResponse setup = response(json(post("/api/security/mfa/setup"), "{}"), session);
        assertThat(setup.getStatus()).isEqualTo(200);
        assertThat(setup.getHeader("Cache-Control")).contains("no-store");
        String replacement = json(setup).get("data").get("secret").asText();

        MockHttpSession other = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(other, nextCode(replacement)).getStatus()).as("確認の前の新しい認証アプリ").isEqualTo(401);
        assertThat(verify(other, nextCode(secret)).getStatus()).as("今の認証アプリ").isEqualTo(200);

        CLOCK.advance(Duration.ofMinutes(15).plusSeconds(1));
        MockHttpServletResponse stepUp = response(json(post("/api/security/mfa/enable"), body(nextCode(replacement))), session);
        assertThat(stepUp.getStatus()).isEqualTo(403);
        assertThat(stepUp.getHeader("X-SES-Error-Code")).isEqualTo("STEP_UP_REQUIRED");
        assertThat(json(stepUp).get("data").asText()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(json(stepUp).get("message").asText()).contains("確認コード");
        String before = session.getId();
        assertThat(status(json(post("/api/security/step-up"), body(nextCode(secret))), session)).isEqualTo(200);
        assertThat(session.getId()).isNotEqualTo(before);
        assertThat(status(json(post("/api/security/mfa/enable"), body(nextCode(replacement))), session)).isEqualTo(200);

        MockHttpSession last = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(last, nextCode(secret)).getStatus()).as("切り替えた後の前の認証アプリ").isEqualTo(401);
        assertThat(verify(last, nextCode(replacement)).getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT encrypted_totp_secret FROM t_user_mfa WHERE user_id = ?", String.class,
                userId(BREAK_GLASS))).startsWith("a1:v1:").doesNotContain(replacement);
    }

    @Test
    void 確認コードの誤りが続くと確認が止まり本人へ通知される() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        for (int i = 0; i < 5; i++) {
            assertThat(verify(session, wrongCode(secret)).getStatus()).isEqualTo(401);
        }
        assertThat(verify(session, nextCode(secret)).getStatus()).as("止まっている間は正しい code も受けない").isEqualTo(429);
        awaitNotifications();
        assertThat(jdbc.queryForList("SELECT title FROM t_notification WHERE recipient_user_id = ?", String.class,
                userId(BREAK_GLASS))).filteredOn(title -> title.contains("securityNotice.secondFactorLocked.title")).hasSize(1);
    }

    // ---------------------------------------------------------------- D

    @Test
    void 第二要素の画面は独立のlayoutで4言語とnoStoreを持つ() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        Map<String, String> titles = Map.of("ja", bundle("messages.properties"), "en", bundle("messages_en.properties"),
                "ko", bundle("messages_ko.properties"), "zh-CN", bundle("messages_zh_CN.properties"));
        assertThat(titles.values()).as("言語ごとに別の文言").doesNotHaveDuplicates();
        for (Map.Entry<String, String> title : titles.entrySet()) {
            String html = page("/mfa/setup?lang=" + title.getKey(), session);
            assertThat(html).contains(title.getValue()).contains("id=\"mfa-qr\"").contains("id=\"recovery-codes-saved\"")
                    .contains("id=\"step-up-dialog\"").contains("?lang=ko").doesNotContain("/js/common.js")
                    .doesNotContain("id=\"notification-list\"").doesNotContain("??").doesNotContain("otpauth");
        }
        assertThat(page("/mfa/challenge?lang=en", session)).contains("Enter the confirmation code")
                .contains("id=\"mfa-recovery-code\"").doesNotContain("/js/common.js");
        MockHttpServletResponse response = response(get("/mfa/setup").accept(MediaType.TEXT_HTML), session);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        page("/mfa/setup?lang=ja", session);
    }

    @Test
    void 安全の設定は認証アプリを使える人だけに導線と画面を出す() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        assertThat(redirect(get("/security/settings").accept(MediaType.TEXT_HTML), session)).as("第二要素の前").isEqualTo("/mfa/setup");
        enroll(session);
        String settings = page("/security/settings", session);
        assertThat(settings).contains("セキュリティ設定").contains("id=\"security-sessions\"").contains("id=\"security-codes-reissue\"")
                .doesNotContain("/js/common.js");
        assertThat(page("/engineer/list", session)).contains("href=\"/security/settings\"");

        MockHttpSession sales = login(SALES, "/");
        assertThat(page("/engineer/list", sales)).doesNotContain("/security/settings");

        // 自分の session の一覧と失効
        JsonNode sessions = json(response(get("/api/security/sessions"), session)).get("data");
        assertThat(sessions).hasSize(1);
        long another = insertActiveSession(BREAK_GLASS, 1);
        assertThat(status(delete("/api/security/sessions/" + another).with(csrf()), session)).isEqualTo(200);
        assertThat(activeSessions(BREAK_GLASS)).doesNotContain(another);
    }

    // ---------------------------------------------------------------- A3 review N2（並行）

    @Test
    void logoutと並んだ要求は第二要素の前でも後でも業務の応答を得ない() throws Exception {
        MockHttpSession pending = login(BREAK_GLASS, "/mfa/setup");
        assertRefused(inFlight(get(BUSINESS_API), pending, () -> response(post("/logout").with(csrf()), pending)));
        assertThat(pending.isInvalid()).isTrue();

        MockHttpSession completed = login(BREAK_GLASS, "/mfa/setup");
        enroll(completed);
        assertThat(inFlight(get(BUSINESS_API), completed, () -> null).getStatus()).as("対照: 何も並ばなければ通る").isEqualTo(200);
        assertRefused(inFlight(get(BUSINESS_API), completed, () -> response(post("/logout").with(csrf()), completed)));
    }

    @Test
    void 全sessionの失効と並んだ要求は業務の応答を得ない() throws Exception {
        MockHttpSession completed = login(BREAK_GLASS, "/mfa/setup");
        enroll(completed);
        assertRefused(inFlight(get(BUSINESS_API), completed,
                () -> response(post("/api/security/sessions/revoke-all").with(csrf()), completed)));
        assertThat(completed.isInvalid()).isTrue();
    }

    @Test
    void 検証の完了の途中と並んだ要求は業務の応答を得ず完了の後は得る() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        assertRefused(during(get(BUSINESS_API), session, "completeSecondFactor", () -> verify(session, nextCode(secret))));
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
    }

    @Test
    void 別の利用者のsessionでの緊急の口座のloginの途中に始まった要求は業務の応答を得ない() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(SALES, "/");
        assertThat(status(get("/api/notifications"), session)).isEqualTo(200);
        // login の完了の途中（session には新しい認証があり、印・証拠はまだ無い）に始まった要求
        AtomicReference<Object> loginResult = new AtomicReference<>();
        MockHttpServletResponse during = startedDuring(get(BUSINESS_API), session, "register", () -> {
            try {
                loginResult.set(relogin(session, BREAK_GLASS));
            } catch (Exception sessionInvalidated) {
                loginResult.set(sessionInvalidated);
            }
            return loginResult.get();
        });
        assertRefused(during);
        // 途中の要求が session を壊したなら login も成立しない。どちらでも、第二要素の前に業務の応答は得られない
        assertThat(status(get(BUSINESS_API), session)).isIn(401, 403);

        // 対照: 並ばなければ、別の利用者の session からの login も第二要素で成立し、前の利用者の印を引き継がない
        MockHttpSession alone = login(SALES, "/");
        assertThat(relogin(alone, BREAK_GLASS)).isEqualTo("/mfa/challenge");
        assertThat(status(get(BUSINESS_API), alone)).isEqualTo(403);
        assertThat(verify(alone, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), alone)).isEqualTo(200);
        // 緊急の口座の session での再 login は incident の scope の外（login の処理の前に 403）。証拠も session も変わらない
        assertThat(status(post("/login").param("username", BREAK_GLASS).param("password", PASSWORD).with(csrf()), alone))
                .isEqualTo(403);
        assertThat(status(get(BUSINESS_API), alone)).isEqualTo(200);
    }

    @Test
    void bootstrapの再loginの途中と並んだ要求は入口の外も中も業務の応答を得ない() throws Exception {
        MockHttpSession session = login(BOOTSTRAP_ADMIN, "/mfa/setup");
        String secret = enrollAndReturnSecret(session);
        assertThat(status(get("/api/users"), session)).isEqualTo(200);
        for (String uri : List.of("/api/users", BUSINESS_API)) {
            assertRefused(during(get(uri), session, "register", () -> relogin(session, BOOTSTRAP_ADMIN)));
            assertRefused(startedDuring(get(uri), session, "register", () -> relogin(session, BOOTSTRAP_ADMIN)));
        }
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get("/api/users"), session)).isEqualTo(200);
        assertRefused(inFlight(get("/api/users"), session, () -> response(post("/logout").with(csrf()), session)));
    }

    // ---------------------------------------------------------------- ENT-AUTH-D2（独立 review の指摘）

    /** P3-15: 同じ session の2つの確認は、先に終わった方だけが成立し、後の方は session を壊さない。 */
    @Test
    void 同じsessionの2つの確認は片方だけが成立しsessionを壊さない() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        String first = nextCode(secret);
        String second = TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30 + 1, 6);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        Worker late = new Worker(json(post("/api/security/mfa/verify"), body(first)), session);
        doAnswer(call -> {
            if (Thread.currentThread() == late) {
                held.countDown();
                assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(persistentSessionService).completeSecondFactor(any(), any());
        late.start();
        assertThat(held.await(20, TimeUnit.SECONDS)).as("後の方の確認が、成立の直前に着く").isTrue();
        try {
            assertThat(verify(session, second).getStatus()).as("先に終わる方").isEqualTo(200);
        } finally {
            proceed.countDown();
        }
        assertThat(late.await().getStatus()).as("既に成立した login の確認").isEqualTo(409);

        assertThat(session.isInvalid()).isFalse();
        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.TOTP);
        assertThat(sessionRow(session).get("REVOKED_AT")).isNull();
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
    }

    /**
     * P3-2・P3-15: 先の利用者の確認の末尾と、同じ session での別の利用者の再 login が並んでも、後の login は「第二要素の前」の行のままで、
     * 先の利用者の確認は成立しない。
     */
    @Test
    void 確認の末尾と別の利用者の再loginが並んでも後のloginは第二要素の前のままになる() throws Exception {
        String secret = enrolledSecret();
        requireLocalUsers(LOCAL_USER);
        String salesSecret = enrolledSales();
        MockHttpSession session = login(SALES, "/mfa/challenge");
        CountDownLatch completed = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        Worker earlier = new Worker(json(post("/api/security/mfa/verify"), body(nextCode(salesSecret))), session);
        doAnswer(call -> {
            if (Thread.currentThread() == earlier) {
                completed.countDown();
                assertThat(finish.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(accountLockService).onLoginSuccess(any());
        CountDownLatch registering = new CountDownLatch(1);
        CountDownLatch register = new CountDownLatch(1);
        Worker later = new Worker(post("/login").param("username", BREAK_GLASS).param("password", PASSWORD).with(csrf()), session);
        onRegister(call -> {
            if (Thread.currentThread() == later) {
                registering.countDown();
                assertThat(register.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        });
        earlier.start();
        assertThat(completed.await(20, TimeUnit.SECONDS)).as("先の利用者の行は済み、印を消す前").isTrue();
        later.start();
        assertThat(registering.await(20, TimeUnit.SECONDS)).as("後の login が印を置き、登録の直前").isTrue();
        finish.countDown();
        MockHttpServletResponse earlierResponse = earlier.await();
        register.countDown();
        assertThat(later.await().getRedirectedUrl()).as(() -> auditCodes().toString()).endsWith("/mfa/challenge");
        reset(persistentSessionService);

        assertThat(sessionRow(session).get("USER_ID").toString()).isEqualTo(String.valueOf(userId(BREAK_GLASS)));
        assertThat(sessionRow(session).get("SECOND_FACTOR_PENDING").toString()).as("後の login は第二要素の前の行").isEqualTo("1");
        assertThat(earlierResponse.getStatus()).as("後の login に置き換わった確認は成立しない").isEqualTo(401);
        assertThat(earlierResponse.getHeader("X-SES-Error-Code")).isEqualTo("SESSION_EXPIRED");
        assertThat(evidence(session)).as("後の login の session に、先の利用者の証拠を置かない").isNull();
        assertThat(SecondFactorPending.of(session, userId(BREAK_GLASS))).isNotNull();
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(403);
        // 後の利用者は、締め出されずに自分の確認で成立する
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
    }

    /**
     * P3-1・B1: 第二要素の判定と初回の変更の判定の間に、同じ session の変更が済んでも、業務の応答を得ない（一般の利用者には
     * {@link BootstrapSessionFilter} の歯止めが無い）。
     */
    @Test
    void 初回の変更と並んだ業務の要求は2つの判定の間でも応答を得ない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        jdbc.update("UPDATE sys_user SET password_change_required = 1 WHERE username = ?", SALES);
        GapSession session = new GapSession();
        assertThat(redirect(post("/login").param("username", SALES).param("password", PASSWORD).with(csrf()), session))
                .isEqualTo("/password/change");
        Worker worker = new Worker(get(BUSINESS_API), session);
        session.holdBetweenTheChecksOf(worker);
        worker.start();
        session.awaitGapOrEnd(worker);
        assertThat(changePassword(session, PASSWORD, "Changed-Second-2026").getStatus()).isEqualTo(200);
        session.proceed.countDown();
        assertRefused(worker.await());

        // 第二要素の判定の前で止めた要求も、変更が済んだ後は登録を求めるだけで、業務の応答を得ない
        assertRefused(inFlight(get(BUSINESS_API), session,
                () -> changePassword(session, "Changed-Second-2026", "Changed-Third-2026")));
        assertThat(redirect(get("/engineer/list"), session)).isEqualTo("/mfa/setup");
        // 変更の後も、パスワードだけでは登録できない（B5）。設定コードで設定すれば使える
        assertThat(status(json(post("/api/security/mfa/setup"), "{}"), session)).isEqualTo(403);
        String secret = enrolledSales();
        MockHttpSession activated = login(SALES, "/mfa/challenge");
        assertThat(verify(activated, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), activated)).isEqualTo(200);
    }

    /** B2: 判定の部品だけを替えた時の順序。未登録の人は「変更 → 登録」、登録済みの人は「確認 → 変更」。 */
    @Test
    void 未登録の人はパスワードだけでは登録できず登録済みの人は確認の後に変更する() throws Exception {
        requireLocalUsers(LOCAL_USER);
        jdbc.update("UPDATE sys_user SET password_change_required = 1 WHERE username = ?", SALES);
        MockHttpSession session = login(SALES, "/password/change");
        assertThat(redirect(get("/engineer/list"), session)).isEqualTo("/password/change");
        assertThat(page("/password/change", session)).isNotBlank();
        for (MockHttpServletRequestBuilder refused : List.of(get(BUSINESS_API), json(post("/api/security/mfa/setup"), "{}"),
                json(post("/api/security/mfa/verify"), body("000000")), get("/api/security/sessions"))) {
            assertThat(status(refused, session)).isEqualTo(403);
        }
        assertThat(changePassword(session, PASSWORD, "Changed-Second-2026").getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(403);
        assertThat(redirect(get("/engineer/list"), session)).isEqualTo("/mfa/setup");
        assertThat(status(json(post("/api/security/mfa/setup"), "{}"), session)).as("変更の後も登録は設定コードだけ（B5）").isEqualTo(403);
        String secret = enrolledSales();

        // パスワードが別の値に設定し直され、次の login で変更が要る状態になった（次の login で変更が要る）。パスワードだけを知る人は、変更も登録もできない
        jdbc.update("UPDATE sys_user SET password = ?, password_change_required = 1 WHERE username = ?",
                new BCryptPasswordEncoder(4).encode(PASSWORD), SALES);
        MockHttpSession known = login(SALES, "/mfa/challenge");
        assertThat(changePassword(known, PASSWORD, "Attacker-Second-2026").getStatus()).isEqualTo(403);
        assertThat(redirect(get("/password/change"), known)).isEqualTo("/mfa/challenge");
        assertThat(status(json(post("/api/security/mfa/setup"), "{}"), known)).as("登録済みの登録の乗っ取り").isEqualTo(403);
        assertThat(verify(known, wrongCode(secret)).getStatus()).isEqualTo(401);
        // 本人は、確認 → 変更の順で使えるようになる
        assertThat(verify(known, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), known)).as("変更が済むまで業務を使わせない").isEqualTo(403);
        assertThat(redirect(get("/engineer/list"), known)).isEqualTo("/password/change");
        assertThat(changePassword(known, PASSWORD, "Changed-Third-2026").getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), known)).isEqualTo(200);
    }

    /** B8: 主体を確かめられない認証は、本番では「必須でない」としない。 */
    @Test
    void 本番では主体を確かめられない認証を必須でないとしない() {
        var unexpected = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                "someone", null, List.of());
        assertThat(secondFactorAccess.requirementFor(unexpected).required()).isTrue();
        assertThat(secondFactorAccess.requirementFor(new org.springframework.security.authentication.AnonymousAuthenticationToken(
                "key", "anonymous", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS"))))
                .required()).as("対照: 匿名").isFalse();
    }

    /** B4: 試行は照合の前に払う。並行しても、照合まで進めるのは上限の回数だけ。 */
    @Test
    void 並行の推測は上限の回数までしか照合に進めない() throws Exception {
        String secret = enrolledSecret();
        int parallel = 8;
        // 第二要素の前の session は本人ごとに5つまで（ENT-AUTH-E B9）なので、残りの要求は同じ session から並べる
        List<MockHttpSession> sessions = new ArrayList<>();
        for (int i = 0; i < parallel; i++) {
            sessions.add(i < 5 ? login(BREAK_GLASS, "/mfa/challenge") : sessions.get(i - 5));
        }
        String wrong = wrongCode(secret);
        CountDownLatch settled = new CountDownLatch(parallel);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicInteger checked = new AtomicInteger();
        doAnswer(call -> {
            checked.incrementAndGet();
            settled.countDown();
            assertThat(proceed.await(30, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).when(mfaService).authenticate(any(), any());
        List<Worker> workers = new ArrayList<>();
        for (MockHttpSession session : sessions) {
            Worker worker = new Worker(json(post("/api/security/mfa/verify"), body(wrong)), session);
            worker.onEnd = settled::countDown;
            workers.add(worker);
            worker.start();
        }
        assertThat(settled.await(30, TimeUnit.SECONDS)).as("全員が照合に着くか、その前に断られる").isTrue();
        proceed.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Worker worker : workers) {
            statuses.add(worker.await().getStatus());
        }
        assertThat(checked.get()).as("照合まで進めた数: %s", statuses).isEqualTo(5);
        assertThat(statuses).filteredOn(status -> status == 401).hasSize(5);
        assertThat(statuses).filteredOn(status -> status == 429).hasSize(3);
        reset(mfaService);
        assertThat(verify(sessions.get(0), nextCode(secret)).getStatus()).as("止まっている間は正しい code も受けない").isEqualTo(429);
        // 期限を過ぎれば、正しい code で成立し、払った分は戻る
        CLOCK.advance(Duration.ofSeconds(901));
        for (int round = 0; round < 2; round++) {
            MockHttpSession again = login(BREAK_GLASS, "/mfa/challenge");
            for (int i = 0; i < 4; i++) {
                assertThat(verify(again, wrongCode(secret)).getStatus()).isEqualTo(401);
            }
            assertThat(verify(again, nextCode(secret)).getStatus()).isEqualTo(200);
        }
    }

    /** P3-6: 済んだ session は回復コードを受けず（強さを下げない）、回復コードで入った時刻は login の時のまま延びない。 */
    @Test
    void 済んだsessionは回復コードを受けず回復コードの時刻は延びない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        Activated activated = activate(SALES);
        String secret = activated.secret();
        List<String> codes = activated.recoveryCodes();
        MockHttpSession totp = login(SALES, "/mfa/challenge");
        assertThat(verify(totp, nextCode(secret)).getStatus()).isEqualTo(200);
        CLOCK.advance(Duration.ofMinutes(16));
        assertThat(verify(totp, codes.get(0)).getStatus()).as("済んだ session の回復コード").isEqualTo(401);
        assertThat(evidence(totp).method()).isEqualTo(MfaEvidenceMethod.TOTP);
        assertThat(json(response(json(post("/api/security/mfa/setup"), "{}"), totp)).get("data").asText()).isEqualTo("STEP_UP_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_mfa_recovery_code WHERE used_at IS NOT NULL", Integer.class)).isZero();

        MockHttpSession recovery = login(SALES, "/mfa/challenge");
        assertThat(verify(recovery, codes.get(1)).getStatus()).isEqualTo(200);
        Instant provedAt = evidence(recovery).verifiedAt();
        CLOCK.advance(Duration.ofMinutes(14));
        assertThat(verify(recovery, codes.get(2)).getStatus()).isEqualTo(401);
        assertThat(verify(recovery, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(evidence(recovery).method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(evidence(recovery).verifiedAt()).as("login の時のまま").isEqualTo(provedAt);
        CLOCK.advance(Duration.ofMinutes(1));
        assertThat(status(json(post("/api/security/mfa/setup"), "{}"), recovery)).as("login から15分を過ぎた登録し直し").isEqualTo(403);
    }

    /** B3: 回復コードから登録し直した認証アプリは、24時間は step-up に使えず、画面の状態にも出る。 */
    @Test
    void 回復コードから登録し直した認証アプリは24時間step_upに使えない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        Activated activated = activate(SALES);
        List<String> codes = activated.recoveryCodes();
        assertThat(origin()).isEqualTo("INITIAL");
        MockHttpSession first = login(SALES, "/mfa/challenge");
        assertThat(verify(first, nextCode(activated.secret())).getStatus()).isEqualTo(200);
        JsonNode state = json(response(get("/api/security/mfa/status"), first)).get("data");
        assertThat(state.get("restrictedUntil").isNull()).isTrue();

        MockHttpSession recovery = login(SALES, "/mfa/challenge");
        assertThat(verify(recovery, codes.get(0)).getStatus()).isEqualTo(200);
        String secret = enrollAndReturnSecret(recovery);
        assertThat(origin()).isEqualTo("RECOVERY_CODE");
        LocalDateTime enrolledAt = LocalDateTime.now(CLOCK);
        MockHttpSession session = login(SALES, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(evidence(session).method()).isEqualTo(MfaEvidenceMethod.TOTP);
        assertThat(status(get(BUSINESS_API), session)).as("業務は使える").isEqualTo(200);
        for (MockHttpServletRequestBuilder sensitive : List.of(json(post("/api/security/step-up"), body(nextCode(secret))),
                json(post("/api/security/mfa/setup"), "{}"), json(post("/api/security/mfa/recovery-codes"), "{}"))) {
            MockHttpServletResponse refused = response(sensitive, session);
            assertThat(refused.getStatus()).isEqualTo(403);
            assertThat(json(refused).get("message").asText()).contains("24時間");
        }
        state = json(response(get("/api/security/mfa/status"), session)).get("data");
        assertThat(state.get("restrictedUntil").asText()).startsWith(enrolledAt.plusHours(24).toString().substring(0, 16));
        assertThat(page("/security/settings", session)).contains("id=\"security-restricted\"");

        // 対照: 24時間を過ぎれば使える
        CLOCK.advance(Duration.ofHours(24));
        MockHttpSession next = login(SALES, "/mfa/challenge");
        assertThat(verify(next, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(json(post("/api/security/step-up"), body(nextCode(secret))), next)).isEqualTo(200);
        assertThat(json(response(get("/api/security/mfa/status"), next)).get("data").get("restrictedUntil").isNull()).isTrue();
        // 認証アプリから登録し直した登録には制限が無い
        String replaced = enrollAndReturnSecret(next);
        assertThat(origin()).isEqualTo("TOTP");
        assertThat(status(json(post("/api/security/step-up"), body(nextCode(replaced))), next)).isEqualTo(200);
    }

    /** P3-3: 登録の切替えの必須の監査を書けなければ、切替えも回復コードの作り直しも起きない。 */
    @Test
    void 必須の監査を書けなければ登録も回復コードの作り直しも起きない() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        String secret = startSetup(session);
        failAudit("BREAK_GLASS_MFA_ENABLED");
        assertThat(status(json(post("/api/security/mfa/enable"), body(nextCode(secret))), session)).isEqualTo(500);
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM t_user_mfa WHERE user_id = ?", userId(BREAK_GLASS));
        assertThat(row.get("ENABLED_AT")).isNull();
        assertThat(row.get("PENDING_TOTP_SECRET")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_mfa_recovery_code", Integer.class)).isZero();
        reset(auditLogService);
        // 対照: 書ければ、同じ登録の途中からそのまま登録できる
        List<String> codes = codes(response(json(post("/api/security/mfa/enable"), body(nextCode(secret))), session));

        failAudit("MFA_RECOVERY_CODES_REISSUED");
        assertThat(status(json(post("/api/security/mfa/recovery-codes"), "{}"), session)).isEqualTo(500);
        reset(auditLogService);
        MockHttpSession recovery = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(recovery, codes.get(0)).getStatus()).as("前の回復コードがそのまま使える").isEqualTo(200);
    }

    /** P3-5: 登録済みの人の登録し直し・回復コードの作り直しが成功したら、他の session は使えなくなる。初めての登録では変えない。 */
    @Test
    void 登録し直しと回復コードの作り直しは他のsessionを失効させる() throws Exception {
        long untouched = insertActiveSession(BREAK_GLASS, 1);
        String secret = enrolledSecret();
        assertThat(activeSessions(BREAK_GLASS)).as("初めての登録は、他の session を失効させない").contains(untouched);
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        String replacement = enrollAndReturnSecret(session);
        assertThat(activeSessions(BREAK_GLASS)).as("登録し直した session だけが残る").hasSize(1).doesNotContain(untouched);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);

        MockHttpSession other = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(other, nextCode(replacement)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), other)).isEqualTo(200);
        assertThat(status(json(post("/api/security/mfa/recovery-codes"), "{}"), session)).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), other)).as("作り直した後の他の session").isEqualTo(401);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
    }

    /** P3-7: パスワードだけを知る人に、登録の日時・回復コードの残数・使用の有無を見せない。 */
    @Test
    void 第二要素の前の状態の照会は登録済みかどうかだけを返す() throws Exception {
        String secret = enrolledSecret();
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        JsonNode before = json(response(get("/api/security/mfa/status"), session)).get("data");
        assertThat(before.get("configured").asBoolean()).isTrue();
        assertThat(before.get("pending").asBoolean()).isTrue();
        assertThat(before.get("verified").asBoolean()).isFalse();
        for (String hidden : List.of("required", "method", "enabledAt", "remainingRecoveryCodes", "reenrollRecommended",
                "restrictedUntil")) {
            assertThat(before.get(hidden) == null || before.get(hidden).isNull()).as(hidden).isTrue();
        }
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        JsonNode verified = json(response(get("/api/security/mfa/status"), session)).get("data");
        assertThat(verified.get("required").asBoolean()).isTrue();
        assertThat(verified.get("remainingRecoveryCodes").asInt()).isEqualTo(10);
        assertThat(verified.get("enabledAt").isNull()).isFalse();
    }

    /** P3-4: 読んだ後に登録し直された・解除された行は、旧い secret の code で進めない。 */
    @Test
    void 読んだ後に登録が変わった行の確認は成立しない() throws Exception {
        for (String change : List.of("UPDATE t_user_mfa SET encrypted_totp_secret = 'a1:v1:changed:changed' WHERE user_id = ?",
                "UPDATE t_user_mfa SET enabled_at = NULL WHERE user_id = ?")) {
            jdbc.update("DELETE FROM t_user_mfa");
            String secret = enrolledSecret();
            Map<String, Object> row = jdbc.queryForMap("SELECT * FROM t_user_mfa WHERE user_id = ?", userId(BREAK_GLASS));
            long step = CLOCK.instant().getEpochSecond() / 30 + 5;
            Long id = ((Number) row.get("ID")).longValue();
            jdbc.update(change, userId(BREAK_GLASS));
            assertThat(advance(id, (String) row.get("ENCRYPTED_TOTP_SECRET"), step)).as(change).isZero();
            jdbc.update("UPDATE t_user_mfa SET encrypted_totp_secret = ?, enabled_at = ? WHERE user_id = ?",
                    row.get("ENCRYPTED_TOTP_SECRET"), row.get("ENABLED_AT"), userId(BREAK_GLASS));
            assertThat(advance(id, (String) row.get("ENCRYPTED_TOTP_SECRET"), step)).as("対照: 変わっていない").isEqualTo(1);
            assertThat(secret).isNotBlank();
        }
    }

    /** P3-11: 登録に使える分数は、QR の30分と第二要素の前の login の残りの短い方を、画面の言語で示す。 */
    @Test
    void 登録の画面は実際の期限の分数を示す() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        assertThat(page("/mfa/setup", session)).contains("あと約10分以内");
        CLOCK.advance(Duration.ofMinutes(6).plusSeconds(30));
        assertThat(page("/mfa/setup", session)).contains("あと約3分以内");
        assertThat(page("/mfa/setup?lang=en", session)).contains("within about 3 minutes");
        page("/mfa/setup?lang=ja", session);
        enroll(session);
        assertThat(page("/mfa/setup", session)).as("第二要素が済んだ session の登録し直し").contains("あと約30分以内");
    }

    /** P3-11: session が切れた 401 は、画面の言語の文言と、確認コードの誤りと区別できる code を返す。 */
    @Test
    void sessionが切れた401は画面の言語の文言と区別できるcodeを返す() throws Exception {
        String secret = enrolledSecret();
        Map<String, String> expected = Map.of("ja", "セッションが失効しました", "en", "Your session has expired",
                "ko", "세션이 만료되었습니다", "zh-CN", "会话已失效");
        for (Map.Entry<String, String> language : expected.entrySet()) {
            MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
            CLOCK.advance(Duration.ofMinutes(10).plusSeconds(1));
            MockHttpServletResponse expired = withToken(post("/api/security/mfa/verify")
                            .cookie(new Cookie("SES_LOCALE", language.getKey())), session, new Cookie("XSRF-TOKEN", CSRF_TOKEN),
                    body("000000"));
            assertThat(expired.getStatus()).isEqualTo(401);
            assertThat(expired.getHeader("X-SES-Error-Code")).isEqualTo("SESSION_EXPIRED");
            assertThat(json(expired).get("message").asText()).as(language.getKey()).contains(language.getValue());
        }
        // 対照: 確認コードの誤りの 401 には付かない
        MockHttpServletResponse wrong = verify(login(BREAK_GLASS, "/mfa/challenge"), wrongCode(secret));
        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(wrong.getHeader("X-SES-Error-Code")).isNull();
    }

    // ---------------------------------------------------------------- ENT-AUTH-E（節流・停止の分離）

    /** C1: 上限に達したら、正しいパスワードでも照合の前に断る。応答は誤りと同じで、存在しない名前も同じ回数で同じ応答になる。 */
    @Test
    void 送信元と口座の組の上限で照合の前に断り応答は誤りや存在しない名前と同じ() throws Exception {
        requireLocalUsers(LOCAL_USER);
        for (String username : List.of(SALES, "ent-auth-sf-nobody")) {
            for (int i = 0; i < 10; i++) {
                jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", SALES);
                assertThat(tryLogin(username, "wrong-password")).isEqualTo("/login?error");
            }
            jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", SALES);
            assertThat(tryLogin(username, PASSWORD)).as("上限の後は照合しない").isEqualTo("/login?error");
            assertThat(tryLogin(username.toUpperCase(), PASSWORD)).isEqualTo("/login?error");
        }
        assertThat(failedCount(SALES)).as("断った試行は口座の失敗に数えない").isZero();
        // 対照: 別の口座と、期限を過ぎた同じ口座は入れる
        login(BREAK_GLASS, "/mfa/setup");
        CLOCK.advance(Duration.ofMinutes(15));
        assertThat(tryLogin(SALES, PASSWORD)).isEqualTo("/mfa/setup");
    }

    /** B11: 他の送信元からの誤りで停止しても、以前にログインに成功した送信元の本人は入れる。緊急の口座は今のまま巻き込まれる。 */
    @Test
    void 知っている送信元の本人は他の送信元からの誤りによる停止に巻き込まれない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession known = login(SALES, "/mfa/challenge");
        assertThat(verify(known, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_known_source WHERE user_id = ?", Integer.class, userId(SALES)))
                .isEqualTo(1);
        LocalDateTime lockedUntil = LocalDateTime.now(CLOCK).plusMinutes(30);
        jdbc.update("UPDATE sys_user SET locked_until = ? WHERE username IN (?, ?)", lockedUntil, SALES, BREAK_GLASS);
        assertThat(tryLogin(SALES, PASSWORD)).as("知っている送信元").isEqualTo("/mfa/challenge");
        assertThat(tryLogin(BREAK_GLASS, PASSWORD)).as("緊急の口座").isEqualTo("/login?error");
        jdbc.update("UPDATE sys_user SET locked_until = ? WHERE username = ?", lockedUntil, SALES);
        jdbc.update("DELETE FROM t_login_known_source");
        assertThat(tryLogin(SALES, PASSWORD)).as("知らない送信元").isEqualTo("/login?error");
    }

    /** B16: 短い窓で止まらない速さの誤りも、24時間で20回で止まり、本人と管理者へ知らせる。 */
    @Test
    void 短い窓で止まらない誤りも1日の上限で止まり本人と管理者へ知らせる() throws Exception {
        String secret = enrolledSecret();
        for (int i = 0; i < 20; i++) {
            MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
            assertThat(verify(session, wrongCode(secret)).getStatus()).as("%d回目", i + 1).isEqualTo(401);
            CLOCK.advance(Duration.ofMinutes(5).plusSeconds(1));
        }
        MockHttpSession session = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).as("止まっている間は正しい code も受けない").isEqualTo(429);
        assertThat(notificationTitles(BREAK_GLASS)).anyMatch(title -> title.contains("securityNotice.secondFactorStopped.title"));
        assertThat(notificationTitles(BOOTSTRAP_ADMIN)).anyMatch(title -> title.contains("securityNotice.secondFactorStoppedAdmin.title"));
        CLOCK.advance(Duration.ofHours(24));
        renewIncident();
        MockHttpSession next = login(BREAK_GLASS, "/mfa/challenge");
        assertThat(verify(next, nextCode(secret)).getStatus()).isEqualTo(200);
    }

    /** B9・E3: 第二要素の前の行は5つまでで、古いものから失効する。本人の安全の設定に、件数と最近の出来事が出る（本人の分だけ）。 */
    @Test
    void 第二要素の前の行は5つまでで本人の安全の設定に件数と最近の出来事が出る() throws Exception {
        String secret = enrolledSecret();
        List<MockHttpSession> pending = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            pending.add(login(BREAK_GLASS, "/mfa/challenge"));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND second_factor_pending = 1 "
                + "AND revoked_at IS NULL", Integer.class, userId(BREAK_GLASS))).isEqualTo(5);
        assertThat(sessionRow(pending.get(0)).get("REVOKE_REASON")).isEqualTo("SECOND_FACTOR_LIMIT");
        assertThat(verify(pending.get(0), nextCode(secret)).getStatus()).as("追い出された login").isEqualTo(401);
        MockHttpSession session = pending.get(6);
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        tryLogin(SALES, "wrong-password");
        JsonNode activity = json(response(get("/api/security/activity"), session)).get("data");
        assertThat(activity.get("pendingLogins").asInt()).isEqualTo(4);
        List<String> kinds = new ArrayList<>();
        activity.get("events").forEach(event -> kinds.add(event.get("kind").asText()));
        assertThat(kinds).contains("SIGNED_IN", "PASSWORD_CONFIRMED", "AUTHENTICATOR_REGISTERED").as("他人の失敗は出ない")
                .doesNotContain("FAILED");
        assertThat(activity.toString()).as("監査の code・URI・送信元を出さない").doesNotContain("BREAK_GLASS", "/login", "127.0.0.1");
        String settings = page("/security/settings", session);
        for (com.ses.dto.security.AccountActivityResponse.Kind kind : com.ses.dto.security.AccountActivityResponse.Kind.values()) {
            assertThat(settings).contains("data-kind=\"" + kind + "\"");
        }
        assertThat(status(get("/api/security/activity"), pending.get(5))).as("第二要素の前には見せない").isEqualTo(403);
        CLOCK.advance(Duration.ofMinutes(10).plusSeconds(1));
        login(BREAK_GLASS, "/mfa/challenge");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE revoke_reason = 'SECOND_FACTOR_EXPIRED'",
                Integer.class)).isEqualTo(4);
    }

    /** #888: 確認コード・回復コードを間違えると、本人の「最近のログイン」に誤りの行が出る。 */
    @Test
    void 確認コードと回復コードの誤りが最近のログインに出る() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession session = login(SALES, "/mfa/challenge");
        assertThat(verify(session, wrongCode(secret)).getStatus()).isEqualTo(401);
        assertThat(verify(session, "ABCD-EFGH-IJKL-MNOP").getStatus()).isEqualTo(401);
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);

        JsonNode activity = json(response(get("/api/security/activity"), session)).get("data");
        List<String> kinds = new ArrayList<>();
        activity.get("events").forEach(event -> kinds.add(event.get("kind").asText()));
        assertThat(kinds).contains("SIGNED_IN", "CONFIRMATION_CODE_FAILED", "RECOVERY_CODE_FAILED");
        assertThat(page("/security/settings", session)).contains("確認コードが違っていました", "回復コードが違っていました");
    }

    /** B9: パスワードだけの login を繰り返しても、節流の上限で止まる（第二要素が済んだ時だけ戻す）。 */
    @Test
    void パスワードだけのloginの繰返しは節流で止まり第二要素が済めば戻る() throws Exception {
        String secret = enrolledSecret();
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 9; i++) {
                login(BREAK_GLASS, "/mfa/challenge");
            }
            assertThat(verify(login(BREAK_GLASS, "/mfa/challenge"), nextCode(secret)).getStatus()).as("10回目で済ませる").isEqualTo(200);
        }
        for (int i = 0; i < 10; i++) {
            login(BREAK_GLASS, "/mfa/challenge");
        }
        assertThat(tryLogin(BREAK_GLASS, PASSWORD)).as("上限の後").isEqualTo("/login?error");
    }

    // ---------------------------------------------------------------- ENT-AUTH-E A（設定コード）

    /** A1〜A3: 管理者が発行 → 本人がパスワードと認証アプリを設定 → ログイン。コードは1回だけで、DB・監査・log に出ない。 */
    @Test
    void 設定コードで本人がパスワードと認証アプリを設定してログインする() throws Exception {
        requireLocalUsers(LOCAL_USER);
        MockHttpSession admin = bootstrapAdministrator();
        MockHttpServletResponse issued = response(json(post("/api/users/" + userId(SALES) + "/security/activation"),
                "{\"purpose\":\"INITIAL\"}"), admin);
        assertThat(issued.getStatus()).as(issued.getContentAsString()).isEqualTo(200);
        assertThat(issued.getHeader("Cache-Control")).contains("no-store");
        String code = json(issued).get("data").get("code").asText();
        assertThat(code).matches("[A-Z2-7]{4}(-[A-Z2-7]{4}){7}");
        assertThat(json(issued).get("data").get("path").asText()).as("コードは fragment だけ").isEqualTo("/activate#" + code);
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM t_user_activation WHERE user_id = ?", userId(SALES));
        assertThat(row.values().stream().map(String::valueOf)).noneMatch(value -> value.contains(code) || value.contains(code.replace("-", "")));
        JsonNode state = json(response(get("/api/users/" + userId(SALES) + "/security"), admin)).get("data");
        assertThat(state.get("managed").asBoolean()).isTrue();
        assertThat(state.get("activations")).hasSize(1);
        assertThat(state.toString()).doesNotContain(code);

        JsonNode inspected = json(activation("inspect", Map.of("code", " " + code.toLowerCase().replace("-", " ")))).get("data");
        assertThat(inspected.get("purpose").asText()).isEqualTo("INITIAL");
        assertThat(inspected.get("needsNewPassword").asBoolean()).isTrue();
        assertThat(inspected.get("needsEnrollment").asBoolean()).isTrue();
        assertThat(inspected.get("needsCurrentPassword").asBoolean()).isFalse();
        String secret = prepare(code);
        // 規則に合わないパスワード・誤った確認コードでは、何も変わらず、コードも消費しない
        for (String weak : List.of("Short-2026x", "my-ent-auth-sf-sales-2026", "Password-is-2026-long", "aaaaaaaaaaaaaaaa", "\u3042".repeat(25))) {
            assertThat(complete(code, null, weak, nextCode(secret)).getStatus()).as(weak).isEqualTo(400);
        }
        assertThat(complete(code, null, "Correct-Horse-2026", wrongCode(secret)).getStatus()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE user_id = ? AND enabled_at IS NOT NULL", Integer.class,
                userId(SALES))).isZero();
        assertThat(tryLogin(SALES, PASSWORD)).as("前のパスワードのまま").isEqualTo("/mfa/setup");
        MockHttpServletResponse completed = complete(code, null, "Correct-Horse-2026", nextCode(secret));
        assertThat(codes(completed)).hasSize(10);
        assertThat(completed.getHeader("Cache-Control")).contains("no-store");
        assertThat(complete(code, null, "Another-Horse-2026", nextCode(secret)).getStatus()).as("2回目").isEqualTo(404);
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).isEqualTo(404);
        assertThat(tryLogin(SALES, PASSWORD)).as("前のパスワード").isEqualTo("/login?error");
        MockHttpSession session = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", SALES).param("password", "Correct-Horse-2026").with(csrf()), session))
                .isEqualTo("/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).isEqualTo(200);
        assertThat(auditCodes()).contains("ACCOUNT_ACTIVATION_ISSUED", "ACCOUNT_ACTIVATION_USED");
        assertThat(jdbc.queryForList("SELECT after_state FROM t_audit_log WHERE after_state IS NOT NULL", String.class))
                .noneMatch(value -> value.contains(code) || value.contains("Horse"));
        assertThat(page("/activate", new MockHttpSession())).contains("id=\"activation-code-form\"").doesNotContain("/js/common.js");
    }

    @Test
    void 再発行と取消しと期限とroleの変更と停止で前のコードは使えない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String first = issue(SALES, UserActivationPurpose.INITIAL);
        String second = issue(SALES, UserActivationPurpose.INITIAL);
        assertUnusable(first);
        assertUsable(second);
        assertThat(activationService.revoke(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), UserActivationPurpose.INITIAL)).isTrue();
        assertUnusable(second);
        assertThat(activationService.revoke(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), UserActivationPurpose.INITIAL)).isFalse();

        String expiring = issue(SALES, UserActivationPurpose.INITIAL);
        CLOCK.advance(Duration.ofHours(72).minusSeconds(1));
        assertUsable(expiring);
        CLOCK.advance(Duration.ofSeconds(1));
        assertUnusable(expiring);
        assertThat(activationService.expireDue()).isEqualTo(1);
        assertThat(activationService.expireDue()).isZero();
        assertThat(auditCodes()).contains("ACCOUNT_ACTIVATION_REISSUED", "ACCOUNT_ACTIVATION_REVOKED", "ACCOUNT_ACTIVATION_EXPIRED");

        for (String change : List.of("status = 0", "deleted_flag = 1", "tenant_id = 'other'")) {
            String code = issue(SALES, UserActivationPurpose.INITIAL);
            jdbc.update("UPDATE sys_user SET " + change + " WHERE username = ?", SALES);
            assertUnusable(code);
            assertThat(complete(code, null, "Correct-Horse-2026", "000000").getStatus()).as(change).isEqualTo(404);
            jdbc.update("UPDATE sys_user SET status = 1, deleted_flag = 0, tenant_id = 'default' WHERE username = ?", SALES);
            assertUsable(code);
        }
        // role を変えたら、前の role の時のコードで新しい role の口座を設定させない
        defaultGroups();
        String beforeRoleChange = issue(SALES, UserActivationPurpose.INITIAL);
        com.ses.entity.SysUser change = new com.ses.entity.SysUser();
        change.setRole("HR");
        change.setVersion(jdbc.queryForObject("SELECT version FROM sys_user WHERE username = ?",
                Integer.class, SALES));
        sysUserService.updateUser(userId(SALES), change, operator());
        assertUnusable(beforeRoleChange);
        String beforeDisable = issue(SALES, UserActivationPurpose.INITIAL);
        sysUserService.updateUserStatus(userId(SALES), 0, operator());
        sysUserService.updateUserStatus(userId(SALES), 1, operator());
        assertUnusable(beforeDisable);
        // 対照: 判定の部品が一般の利用者としない利用者（OIDC だけ・緊急の口座・初期管理者）には発行しない
        for (String username : List.of(BREAK_GLASS, BOOTSTRAP_ADMIN)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> issue(username, UserActivationPurpose.INITIAL))
                    .hasMessage("error.activation.notLocalUser");
        }
    }

    @Test
    void パスワードの再設定は登録済みの認証アプリを認証アプリの再設定は今のパスワードを求める() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> issue(SALES, UserActivationPurpose.INITIAL))
                .as("設定済みの人に、コードだけで両方を替えられる初期設定を出さない").hasMessage("error.activation.alreadyEnrolled");
        MockHttpSession active = login(SALES, "/mfa/challenge");
        assertThat(verify(active, nextCode(secret)).getStatus()).isEqualTo(200);
        jdbc.update("UPDATE sys_user SET locked_until = ?, failed_count = 3 WHERE username = ?",
                LocalDateTime.now(CLOCK).plusMinutes(30), SALES);

        String reset = issue(SALES, UserActivationPurpose.PASSWORD_RESET);
        JsonNode state = json(activation("inspect", Map.of("code", reset))).get("data");
        assertThat(state.get("needsConfirmationCode").asBoolean()).isTrue();
        assertThat(state.get("needsEnrollment").asBoolean()).isFalse();
        assertThat(activation("authenticator", Map.of("code", reset)).getStatus()).as("登録を替えさせない").isEqualTo(404);
        assertThat(complete(reset, null, PASSWORD, wrongCode(secret)).getStatus()).as("今と同じかを照合の前に答えない").isEqualTo(401);
        assertThat(complete(reset, null, "Reset-Horse-2026", wrongCode(secret)).getStatus()).isEqualTo(401);
        // 規則に合わないパスワードは、試行を払う前に断る。照合の後の入力の誤りでは、払った分を戻す
        assertThat(complete(reset, null, "short", wrongCode(secret)).getStatus()).isEqualTo(400);
        assertThat(paidAttempts(SALES)).isEqualTo(2);
        assertThat(complete(reset, null, PASSWORD, nextCode(secret)).getStatus()).as("今と同じパスワード").isEqualTo(400);
        assertThat(paidAttempts(SALES)).isEqualTo(2);
        assertThat(status(get(BUSINESS_API), active)).as("失敗では何も変わらない").isEqualTo(200);
        assertThat(complete(reset, null, "Reset-Horse-2026", nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), active)).as("成功で全ての session が失効する").isEqualTo(401);
        assertThat(complete(reset, null, "Again-Horse-2026", nextCode(secret)).getStatus()).as("2回目").isEqualTo(404);
        assertThat(failedCount(SALES)).isZero();
        assertThat(jdbc.queryForObject("SELECT locked_until FROM sys_user WHERE username = ?", LocalDateTime.class, SALES)).isNull();

        String mfaReset = issue(SALES, UserActivationPurpose.MFA_RESET);
        assertThat(json(activation("inspect", Map.of("code", mfaReset))).get("data").get("needsCurrentPassword").asBoolean()).isTrue();
        String replacement = prepare(mfaReset);
        assertThat(complete(mfaReset, "wrong-password", null, nextCode(replacement)).getStatus()).isEqualTo(400);
        // 今のパスワードの推測も、確認コードと同じ上限に数える（コードを持つ者が今のパスワードを当てられない）
        assertThat(paidAttempts(SALES)).isEqualTo(1);
        MockHttpSession unchanged = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", SALES).param("password", "Reset-Horse-2026").with(csrf()), unchanged))
                .isEqualTo("/mfa/challenge");
        assertThat(verify(unchanged, nextCode(secret)).getStatus()).as("今の認証アプリのまま").isEqualTo(200);
        assertThat(codes(complete(mfaReset, "Reset-Horse-2026", null, nextCode(replacement)))).hasSize(10);
        assertThat(origin()).isEqualTo("ADMIN_RESET");
        assertThat(activation("authenticator", Map.of("code", mfaReset)).getStatus()).as("2回目").isEqualTo(404);
        assertThat(complete(mfaReset, "Reset-Horse-2026", null, nextCode(replacement)).getStatus()).isEqualTo(404);
        MockHttpSession next = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", SALES).param("password", "Reset-Horse-2026").with(csrf()), next))
                .isEqualTo("/mfa/challenge");
        assertThat(verify(next, nextCode(secret)).getStatus()).as("前の認証アプリ").isEqualTo(401);
        assertThat(verify(next, nextCode(replacement)).getStatus()).isEqualTo(200);
    }

    /** 半端な状態を残さない: 最後の段（session の失効）で失敗したら、パスワード・認証アプリ・コードの消費が全て取り消される。 */
    @Test
    void 設定の途中の失敗は全て取り消されコードも残る() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        String secret = prepare(code);
        doThrow(new IllegalStateException("DB の切替え中")).when(persistentSessionService).revokeAllForUser(any(), any());
        assertThat(complete(code, null, "Correct-Horse-2026", nextCode(secret)).getStatus()).isEqualTo(500);
        reset(persistentSessionService);
        failAudit("ACCOUNT_ACTIVATION_USED");
        doThrow(new IllegalStateException("監査を書けない")).when(auditLogService).recordDomainEventRequired(any());
        assertThat(complete(code, null, "Correct-Horse-2026", nextCode(secret)).getStatus()).isEqualTo(500);
        reset(auditLogService);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE user_id = ? AND enabled_at IS NOT NULL", Integer.class,
                userId(SALES))).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_mfa_recovery_code WHERE user_id = ?", Integer.class, userId(SALES))).isZero();
        assertThat(tryLogin(SALES, "Correct-Horse-2026")).isEqualTo("/login?error");
        assertThat(codes(complete(code, null, "Correct-Horse-2026", nextCode(secret)))).hasSize(10);
    }

    /** 並行: 同じコードの二重使用・使用と取消し・使用と再発行は、利用者行の lock で1つずつになり、片方だけが成立する。 */
    @Test
    void コードの二重使用と使用と並ぶ取消しと再発行は片方だけが成立する() throws Exception {
        requireLocalUsers(LOCAL_USER);
        Long sales = userId(SALES);
        Long admin = userId(BOOTSTRAP_ADMIN);
        Map<String, Action> rivals = new java.util.LinkedHashMap<>();
        rivals.put("double", null);
        rivals.put("revoke", () -> activationService.revoke(admin, BOOTSTRAP_ADMIN, sales, UserActivationPurpose.INITIAL));
        rivals.put("reissue", () -> activationService.issue(admin, BOOTSTRAP_ADMIN, sales, UserActivationPurpose.INITIAL, false));
        for (Map.Entry<String, Action> rival : rivals.entrySet()) {
            jdbc.update("DELETE FROM t_user_mfa");
            jdbc.update("DELETE FROM t_mfa_recovery_code");
            jdbc.update("DELETE FROM t_user_activation");
            jdbc.update("DELETE FROM t_login_throttle");
            jdbc.update("UPDATE sys_user SET password = 'not-a-hash' WHERE id = ?", sales);
            String code = issue(SALES, UserActivationPurpose.INITIAL);
            String secret = prepare(code);
            String confirmation = nextCode(secret);
            AtomicReference<Object> other = new AtomicReference<>();
            Action action = rival.getValue() != null ? rival.getValue() : () -> complete(code, null, "Second-Horse-2026", confirmation).getStatus();
            Thread rivalThread = new Thread(() -> {
                try {
                    other.set(action.run());
                } catch (Exception e) {
                    other.set(e.getMessage());
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            rivalThread.setDaemon(true);
            AtomicInteger calls = new AtomicInteger();
            doAnswer(call -> {
                // 先の使用が利用者行を lock した後（コードの消費の前）に、後の操作を始め、行の lock を待つ所まで進める
                if (calls.getAndIncrement() == 0) {
                    rivalThread.start();
                    awaitWaiting(rivalThread);
                }
                return call.callRealMethod();
            }).when(mfaService).enrollFromActivation(any(), any(), any(), any());
            assertThat(complete(code, null, "First-Horse-2026", confirmation).getStatus()).as(rival.getKey()).isEqualTo(200);
            rivalThread.join(TimeUnit.SECONDS.toMillis(20));
            assertThat(rivalThread.isAlive()).isFalse();
            reset(mfaService);
            Object expected = switch (rival.getKey()) {
                case "double" -> 404;
                case "revoke" -> false;
                default -> "error.activation.alreadyEnrolled";
            };
            assertThat(other.get()).as(rival.getKey()).isEqualTo(expected);
            assertThat(tryLogin(SALES, "First-Horse-2026")).as(rival.getKey()).isEqualTo("/mfa/challenge");
            assertThat(tryLogin(SALES, "Second-Horse-2026")).isEqualTo("/login?error");
        }
    }

    @Test
    void 設定コードの入口は存在しないコードを送信元ごとに断り正しいコードは通る() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        for (int i = 0; i < 40; i++) {
            assertThat(activation("inspect", Map.of("code", code)).getStatus()).as("成功は数えない").isEqualTo(200);
        }
        for (int i = 0; i < 30; i++) {
            assertThat(activation("inspect", Map.of("code", "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-" + String.format("H%03d", i)
                    .replace('0', 'A').replace('1', 'B').replace('8', 'C').replace('9', 'D'))).getStatus()).isEqualTo(404);
        }
        assertThat(activation("inspect", Map.of("code", "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH")).getStatus())
                .as("存在しないコードは断る").isEqualTo(429);
        assertThat(activation("inspect", Map.of("code", code)).getStatus())
                .as("同じ送信元の他人が上限に達しても、正しいコードは通る").isEqualTo(200);
        CLOCK.advance(Duration.ofMinutes(15));
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).isEqualTo(200);
    }

    /** この browser に残っている session（第二要素の前・失効した session）に依らず、設定の画面と API は使える。 */
    @Test
    void 設定の画面は残っているsessionの状態で止まらない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        MockHttpSession pending = login(SALES, "/mfa/setup");
        assertThat(page("/activate", pending)).contains("id=\"activation-code-form\"");
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        assertThat(status(json(post("/api/auth/activation/inspect"), "{\"code\":\"" + code + "\"}"), pending)).isEqualTo(200);
        assertThat(status(get("/api/auth/activation/other"), pending)).as("他の path は従来どおり止まる").isIn(401, 403);
    }

    // ---------------------------------------------------------------- ENT-AUTH-E A5・B2・D

    @Test
    void 設定コードで管理する利用者のパスワードは管理者が決められない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        defaultGroups();
        MockHttpSession admin = bootstrapAdministrator();
        String created = "{\"username\":\"" + CREATED + "\",\"realName\":\"作成\",\"role\":\"営業\"";
        assertThat(status(json(post("/api/users"), created + ",\"password\":\"Admin-Chosen-2026\"}"), admin)).isEqualTo(400);
        assertThat(status(json(post("/api/users"), created + "}"), admin)).isEqualTo(200);
        MockHttpServletResponse refused = response(json(put("/api/users/" + userId(SALES)), "{\"username\":\"" + SALES
                + "\",\"role\":\"営業\",\"version\":" + jdbc.queryForObject(
                        "SELECT version FROM sys_user WHERE username = ?", Integer.class, SALES)
                + ",\"password\":\"Admin-Chosen-2026\"}"), admin);
        assertThat(refused.getStatus()).isEqualTo(400);
        assertThat(json(refused).get("message").asText()).contains("設定コード");
        assertThat(tryLogin(SALES, PASSWORD)).as("変わっていない").isEqualTo("/mfa/setup");
        // 作った利用者は、設定コードで設定するまで誰も知らないパスワードを持つ
        String secret = prepare(issueByAdministrator(admin, CREATED));
        assertThat(secret).isNotBlank();
        // 対照: 緊急の口座は今の手順のまま（管理者が設定できる）
        assertThat(status(json(put("/api/users/" + userId(BREAK_GLASS)), "{\"username\":\"" + BREAK_GLASS
                + "\",\"role\":\"管理者\",\"version\":" + jdbc.queryForObject(
                        "SELECT version FROM sys_user WHERE username = ?", Integer.class, BREAK_GLASS)
                + ",\"password\":\"Break-Glass-Chosen-2026\"}"), admin)).isEqualTo(200);
    }

    @Test
    void 停止の解除は理由を求めloginと確認の停止を消して記録と通知を残す() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        jdbc.update("UPDATE sys_user SET locked_until = ?, failed_count = 0 WHERE username = ?",
                LocalDateTime.now(CLOCK).plusMinutes(30), SALES);
        assertThat(tryLogin(SALES, PASSWORD)).isEqualTo("/login?error");
        MockHttpSession admin = bootstrapAdministrator();
        String path = "/api/users/" + userId(SALES) + "/security/login-stop/release";
        assertThat(status(json(post(path), "{\"reason\":\" \"}"), admin)).isEqualTo(400);
        assertThat(status(json(post(path), "{\"reason\":\"本人から連絡があった\"}"), admin)).isEqualTo(200);
        MockHttpSession session = login(SALES, "/mfa/challenge");
        for (int i = 0; i < 5; i++) {
            verify(session, wrongCode(secret));
        }
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(429);
        assertThat(json(response(get("/api/users/" + userId(SALES) + "/security"), admin)).get("data")
                .get("confirmationStoppedUntil").isNull()).isFalse();
        assertThat(status(json(post(path), "{\"reason\":\"本人から連絡があった\"}"), admin)).isEqualTo(200);
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        List<Map<String, Object>> events = jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ? "
                + "AND event_type <> 'ACTIVATION_COMPLETED'", userId(SALES));
        assertThat(events).hasSize(2).allSatisfy(event -> {
            assertThat(event.get("EVENT_TYPE")).isEqualTo("LOGIN_STOP_RELEASED");
            assertThat(event.get("OPERATOR_USER_ID")).isEqualTo(userId(BOOTSTRAP_ADMIN));
            assertThat(event.get("REASON")).isEqualTo("本人から連絡があった");
            assertThat(String.valueOf(event.get("BOOTSTRAP"))).isEqualTo("1");
        });
        assertThat(auditCodes()).contains("ACCOUNT_LOGIN_STOP_RELEASED");
        assertThat(notificationTitles(SALES)).anyMatch(title -> title.contains("securityNotice.loginStopReleased.title"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? AND menu_key IS NOT NULL",
                Integer.class, userId(SALES))).as("menu に結ばない").isZero();
        assertThat(response(get("/api/notifications"), session).getContentAsString()).contains("あなたのログインの停止を解除しました");
        assertThat(status(json(post("/api/users/" + userId(BOOTSTRAP_ADMIN) + "/security/login-stop/release"), "{\"reason\":\"自分\"}"),
                admin)).as("自分の停止は解除できない").isEqualTo(403);
    }

    /** D3・B7: 2つの緊急の口座の解除が並んでも、最後の1つは解除できない（後の解除は、先の commit の後の数で判定する）。 */
    @Test
    void 並行する2つの緊急の口座の解除は最後の1つを残す() throws Exception {
        String second = "ent-auth-sf-bg-2";
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'x', ?, '管理者', 1, 0, 0, 0)", second, second);
        for (String username : List.of(BREAK_GLASS, second)) {
            jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, deleted_flag) "
                    + "VALUES ('default', ?, 'a1:v1:x:x', 'v1', ?, 0)", userId(username), LocalDateTime.now(CLOCK));
        }
        org.mockito.Mockito.when(productionSecurityConfigurationValidator.checkAdministratorConditions()).thenAnswer(call -> {
            int count = jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE enabled_at IS NOT NULL", Integer.class);
            return List.of(AdministratorConditionCheck.evaluated(
                    AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, count, 2, count == 2));
        });
        Long operator = userId(BOOTSTRAP_ADMIN);
        AtomicReference<String> later = new AtomicReference<>();
        Thread rival = new Thread(() -> {
            try {
                mfaResetService.reset(operator, BOOTSTRAP_ADMIN, userId(second), "交代", 1);
                later.set("OK");
            } catch (Exception e) {
                later.set(e.getMessage());
            }
        });
        rival.setDaemon(true);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            Object result = call.callRealMethod();
            if (calls.getAndIncrement() == 0) {
                rival.start();
                awaitWaiting(rival);
            }
            return result;
        }).when(mfaService).reset(any(), any());
        mfaResetService.reset(operator, BOOTSTRAP_ADMIN, userId(BREAK_GLASS), "交代", 1);
        rival.join(TimeUnit.SECONDS.toMillis(20));
        assertThat(rival.isAlive()).isFalse();
        assertThat(later.get()).isEqualTo("error.mfaReset.lastBreakGlass");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_mfa WHERE enabled_at IS NOT NULL", Integer.class)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- ENT-AUTH-E2

    /** P1-2: 1人が確認コードを誤り続けても、同じ送信元（社内の NAT）の他の人の確認は止まらない。 */
    @Test
    void 確認コードの誤りは同じ送信元の他の人の確認を止めない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        String attackerSecret = enrolledSecret();
        loginThrottleProperties.setPerSource(20);
        MockHttpSession victim = login(SALES, "/mfa/challenge");
        MockHttpSession attacker = login(BREAK_GLASS, "/mfa/challenge");
        for (int i = 0; i < 25; i++) {
            verify(attacker, wrongCode(attackerSecret));
        }
        assertThat(verify(victim, nextCode(secret)).getStatus()).isEqualTo(200);
    }

    /** P1-2: 緊急の口座と初期管理者は、送信元の合計では止まらない（口座×送信元だけで数える）。 */
    @Test
    void 緊急の口座は同じ送信元の他の名前の誤りでは止まらず自分の名前の誤りで止まる() throws Exception {
        loginThrottleProperties.setPerSource(20);
        for (int i = 0; i < 25; i++) {
            assertThat(tryLogin("ent-auth-sf-nobody-" + i, "wrong-password")).isEqualTo("/login?error");
        }
        assertThat(tryLogin(BREAK_GLASS, PASSWORD)).isEqualTo("/mfa/setup");
        for (int i = 0; i < 10; i++) {
            jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", BREAK_GLASS);
            tryLogin(BREAK_GLASS, "wrong-password");
        }
        jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", BREAK_GLASS);
        assertThat(tryLogin(BREAK_GLASS, PASSWORD)).isEqualTo("/login?error");
    }

    /** P1-2: 両方の要素を済ませた browser は、別の人が同じ送信元から起こした停止・口座の停止に巻き込まれない。 */
    @Test
    void 両方の要素を済ませたbrowserは同じ送信元の誤りと口座の停止に巻き込まれない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        Cookie device = deviceCookie(secret);
        assertThat(device.isHttpOnly()).isTrue();
        assertThat(device.getSecure()).isTrue();
        assertThat(device.getPath()).isEqualTo("/login");
        assertThat(device.getAttribute("SameSite")).isEqualTo("Lax");
        assertThat(device.getMaxAge()).isEqualTo((int) Duration.ofDays(90).toSeconds());
        assertThat(device.getValue()).doesNotContain(SALES).doesNotContain(String.valueOf(userId(SALES)) + ".");
        loginThrottleProperties.setPerSource(20);
        for (int i = 0; i < 25; i++) {
            tryLogin("ent-auth-sf-nobody-" + i, "wrong-password");
        }
        assertThat(tryLogin(SALES, PASSWORD)).as("cookie の無い browser").isEqualTo("/login?error");
        assertThat(tryLogin(SALES, PASSWORD, device)).isEqualTo("/mfa/challenge");
        // 口座の停止（他の browser の誤り）にも巻き込まれない
        jdbc.update("DELETE FROM t_login_known_source");
        jdbc.update("UPDATE sys_user SET locked_until = ? WHERE username = ?", LocalDateTime.now(CLOCK).plusMinutes(30), SALES);
        assertThat(tryLogin(SALES, PASSWORD, device)).isEqualTo("/mfa/challenge");
        // この browser からの誤りは、この browser の枠（10回）で止まり、口座の停止には数えない
        for (int i = 0; i < 10; i++) {
            assertThat(tryLogin(SALES, "wrong-password", device)).isEqualTo("/login?error");
        }
        assertThat(tryLogin(SALES, PASSWORD, device)).as("cookie の枠の上限").isEqualTo("/login?error");
        assertThat(failedCount(SALES)).isZero();
    }

    /** P1-2: cookie は別の利用者・改ざん・期限切れ・password の変更・他の端末のログアウトの後では効かない。緊急の口座には出さない。 */
    @Test
    void 端末のcookieは利用者と版に結び付き失効できる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        Cookie device = deviceCookie(secret);
        loginThrottleProperties.setPerSource(5);
        for (int i = 0; i < 6; i++) {
            tryLogin("ent-auth-sf-nobody-" + i, "wrong-password");
        }
        assertThat(tryLogin(SALES, PASSWORD, device)).isEqualTo("/mfa/challenge");
        Cookie tampered = (Cookie) device.clone();
        tampered.setValue(device.getValue().substring(0, device.getValue().length() - 2) + "AA");
        assertThat(tryLogin(SALES, PASSWORD, tampered)).as("改ざん").isEqualTo("/login?error");
        for (String broken : List.of("", "x", "v1.v1.x.y", "v1..", device.getValue() + "." + device.getValue())) {
            assertThat(tryLogin(SALES, PASSWORD, new Cookie("SES_DEVICE", broken))).as(broken).isEqualTo("/login?error");
        }
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, ?, '別人', '営業', 1, 0, 0, 0)", CREATED,
                new BCryptPasswordEncoder(4).encode(PASSWORD));
        assertThat(tryLogin(CREATED, PASSWORD, device)).as("別の利用者").isEqualTo("/login?error");
        MockHttpServletResponse emergency = verify(login(BREAK_GLASS, "/mfa/setup"), "000000");
        assertThat(emergency.getCookie("SES_DEVICE")).as("緊急の口座には出さない").isNull();

        // 本人が他の端末を全てログアウトしたら、それまでの cookie は効かない
        MockHttpSession session = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", SALES).param("password", PASSWORD).cookie(device).with(csrf()), session))
                .isEqualTo("/mfa/challenge");
        MockHttpServletResponse again = verify(session, nextCode(secret));
        Cookie renewed = again.getCookie("SES_DEVICE");
        assertThat(renewed).isNotNull();
        assertThat(status(post("/api/security/sessions/revoke-others").with(csrf()), session)).isEqualTo(200);
        assertThat(tryLogin(SALES, PASSWORD, renewed)).as("他の端末のログアウトの後").isEqualTo("/login?error");
    }

    /** 第二要素まで済んだ login は、払った端末の枠へ戻す（cookie を持つ人が普通に使うだけで止まらない）。 */
    @Test
    void 端末の枠で払った試行は第二要素が済めば戻る() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        Cookie device = deviceCookie(secret);
        for (int i = 0; i < 12; i++) {
            MockHttpSession session = new MockHttpSession();
            assertThat(redirect(post("/login").param("username", SALES).param("password", PASSWORD).cookie(device).with(csrf()), session))
                    .as("%d回目", i + 1).isEqualTo("/mfa/challenge");
            assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(attempt_count), 0) FROM t_login_throttle", Integer.class)).isZero();
    }

    @Test
    void 端末のcookieは90日で効かなくなる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        Cookie device = deviceCookie(enrolledSales());
        loginThrottleProperties.setPerSource(5);
        CLOCK.advance(Duration.ofDays(90).minusSeconds(60));
        for (int i = 0; i < 6; i++) {
            tryLogin("ent-auth-sf-nobody-" + i, "wrong-password");
        }
        assertThat(tryLogin(SALES, PASSWORD, device)).isEqualTo("/mfa/challenge");
        CLOCK.advance(Duration.ofSeconds(60));
        assertThat(tryLogin(SALES, PASSWORD, device)).isEqualTo("/login?error");
    }

    /** P2-4・P2-5・P3-18: 設定コードを使った時から24時間は、その管理者は申請者にも承認者にもなれない。本人と全管理者へ知らせる。 */
    @Test
    void 設定コードの使用は冷却の始まりになり本人と全ての管理者へ知らせる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        jdbc.update("UPDATE sys_user SET role = '管理者' WHERE username = ?", SALES);
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        CLOCK.advance(Duration.ofHours(25));
        String secret = prepare(code);
        assertThat(complete(code, null, "Correct-Horse-2026", nextCode(secret)).getStatus()).isEqualTo(200);
        List<Map<String, Object>> events = jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ? "
                + "AND event_type = 'ACTIVATION_COMPLETED'", userId(SALES));
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.get("OPERATOR_USER_ID")).as("発行した管理者").isEqualTo(userId(BOOTSTRAP_ADMIN));
            assertThat(String.valueOf(event.get("BOOTSTRAP"))).isEqualTo("0");
        });
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sensitiveActorPolicy.requireSettled(userId(SALES)))
                .hasMessage("error.sensitiveActor.cooling");
        // 関わる人のどちらが冷却の間でも止まる（申請者が冷却の間・承認者が冷却の間）
        sensitiveActorPolicy.requireSettled(userId(BREAK_GLASS));
        assertThat(notificationTitles(SALES)).anyMatch(title -> title.contains("securityNotice.activationCompleted.title"));
        assertThat(notificationTitles(BREAK_GLASS)).anyMatch(title -> title.contains("securityNotice.accountChangedAdmin.title"));
        CLOCK.advance(Duration.ofHours(24).plusSeconds(1));
        sensitiveActorPolicy.requireSettled(userId(SALES));
    }

    /** P2-6: 認証アプリの解除で、発行済みの設定コードは全て使えなくなる。設定の完了で、他の目的のコードも使えなくなる。 */
    @Test
    void 認証アプリの解除と設定の完了は残っている設定コードを使えなくする() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        String reset = issue(SALES, UserActivationPurpose.PASSWORD_RESET);
        mfaResetService.reset(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), "紛失", null);
        assertUnusable(reset);
        assertThat(auditCodes()).contains("ACCOUNT_ACTIVATION_REVOKED");

        String initial = issue(SALES, UserActivationPurpose.INITIAL);
        String other = issue(SALES, UserActivationPurpose.PASSWORD_RESET);
        String replacement = prepare(initial);
        assertThat(complete(initial, null, "Correct-Horse-2026", nextCode(replacement)).getStatus()).isEqualTo(200);
        assertUnusable(other);
        assertThat(secret).isNotEqualTo(replacement);
    }

    /** P2-7: 入力の誤り（弱い password・確認コードの誤り・前と同じ）は、設定コードの入口の節流に数えない。 */
    @Test
    void 設定コードの入力の誤りは節流に数えず存在しないコードだけを数える() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        String secret = prepare(code);
        for (int i = 0; i < 20; i++) {
            assertThat(complete(code, null, "short", nextCode(secret)).getStatus()).isEqualTo(400);
            assertThat(complete(code, null, "Correct-Horse-2026", wrongCode(secret)).getStatus()).isEqualTo(400);
        }
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).isEqualTo(200);
        for (int i = 0; i < 30; i++) {
            assertThat(activation("inspect", Map.of("code", "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH")).getStatus()).isEqualTo(404);
        }
        assertThat(activation("inspect", Map.of("code", "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH")).getStatus()).isEqualTo(429);
        assertThat(complete(code, null, "Correct-Horse-2026", nextCode(secret)).getStatus()).as("正しいコードは通る").isEqualTo(200);
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).as("使ったコードは存在しないコードと同じ").isEqualTo(429);
    }

    /** P2-8: 失効した session が残っている browser でも、設定の画面と API は使える。login の画面は fragment を消す。 */
    @Test
    void 失効したsessionが残っているbrowserでも設定の画面が使える() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession session = login(SALES, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        mfaResetService.reset(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), "紛失", null);
        String code = issue(SALES, UserActivationPurpose.INITIAL);
        assertThat(page("/activate", session)).contains("id=\"activation-code-form\"");
        assertThat(status(json(post("/api/auth/activation/inspect"), "{\"code\":\"" + code + "\"}"), session)).isEqualTo(200);
        assertThat(status(json(post("/api/auth/activation/authenticator"), "{\"code\":\"" + code + "\"}"), session)).isEqualTo(200);
        assertThat(status(get(BUSINESS_API), session)).as("他の入口は従来どおり失効").isEqualTo(401);
        assertThat(page("/login", new MockHttpSession())).contains("history.replaceState");
    }

    /** P1-1: 対象が管理者の外部 ID の登記も、記録・冷却・通知を通る。 */
    @Test
    void 管理者の外部IDの登記は記録と通知と冷却を通る() throws Exception {
        MockHttpSession admin = bootstrapAdministrator();
        jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag) "
                + "VALUES ('default', 'OIDC', 'https://idp.invalid/ent-auth-e2', 'ent-auth-e2', 1, 0)");
        Long provider = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE client_id = 'ent-auth-e2'", Long.class);
        try {
            MockHttpServletResponse linked = response(json(post("/api/identity-providers/" + provider + "/external-identities"),
                    "{\"userId\":" + userId(BREAK_GLASS) + ",\"subject\":\"sub-ent-auth-e2\",\"operationReason\":\"初期の登録\"}"), admin);
            assertThat(linked.getStatus()).as(linked.getContentAsString()).isEqualTo(200);
            assertThat(jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ?", userId(BREAK_GLASS)))
                    .singleElement().satisfies(event -> {
                        assertThat(event.get("EVENT_TYPE")).isEqualTo("EXTERNAL_IDENTITY_LINKED");
                        assertThat(event.get("REASON")).isEqualTo("初期の登録");
                        assertThat(String.valueOf(event.get("BOOTSTRAP"))).as("初回の bootstrap は冷却に数えない").isEqualTo("1");
                    });
            assertThat(notificationTitles(BREAK_GLASS)).anyMatch(title -> title.contains("securityNotice.accountChanged.title"));
            // 対照: 管理者でない利用者の登記は、この記録の対象ではない
            assertThat(status(json(post("/api/identity-providers/" + provider + "/external-identities"),
                    "{\"userId\":" + userId(SALES) + ",\"subject\":\"sub-ent-auth-e2-sales\"}"), admin)).isEqualTo(200);
            assertThat(jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ?", userId(SALES))).isEmpty();
        } finally {
            jdbc.update("DELETE FROM t_user_external_identity WHERE subject LIKE 'sub-ent-auth-e2%'");
            jdbc.update("DELETE FROM m_identity_provider WHERE client_id = 'ent-auth-e2'");
        }
    }

    /** P3-2: 起動時の鍵の照合は、無効・削除済みの利用者の登録と、1行だけの破損では止めない。 */
    @Test
    void 鍵の照合は無効と削除済みの利用者の登録と一行だけの破損では止めない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        enrolledSales();
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, 'x', '無効', '営業', 0, 0, 0, 0)", CREATED);
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, deleted_flag) "
                + "VALUES ('default', ?, 'a1:v9:x:x', 'v9', ?, 0)", userId(CREATED), LocalDateTime.now(CLOCK));
        jdbc.update("INSERT INTO t_mfa_recovery_code (tenant_id, user_id, code_hash, hash_algorithm, hash_key_version, deleted_flag) "
                + "VALUES ('default', ?, 'x', 'HMAC-SHA256', 'v8', 0)", userId(CREATED));
        assertThat(mfaKeyInventory.problems()).isEmpty();
        jdbc.update("UPDATE sys_user SET status = 1 WHERE username = ?", CREATED);
        assertThat(mfaKeyInventory.problems()).as("有効な利用者の登録の鍵は必要").hasSize(2);
        jdbc.update("UPDATE t_user_mfa SET secret_key_version = 'v1', encrypted_totp_secret = 'a1:v1:broken:broken' WHERE user_id = ?",
                userId(CREATED));
        jdbc.update("UPDATE t_mfa_recovery_code SET hash_key_version = 'v1' WHERE user_id = ?", userId(CREATED));
        assertThat(mfaKeyInventory.problems()).as("1行だけの破損").isEmpty();
    }

    /** P3-15: 前に別の人が使っていた名前の記録を、今その名前の人へ見せない。 */
    @Test
    void 名前を引き継いだ人に前の人の記録を見せない() {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag, created_at) VALUES ('default', ?, 'x', '引継ぎ', '営業', 1, 0, 0, 0, ?)",
                CREATED, LocalDateTime.now(CLOCK).minusDays(30));
        jdbc.update("INSERT INTO t_audit_log (username, method, uri, status, application_code, success_flag, created_at) "
                + "VALUES (?, 'AUTH', '/login', 401, 'LOGIN_FAILURE', FALSE, ?)", SALES, LocalDateTime.now(CLOCK).minusDays(1));
        Long successor = userId(CREATED);
        com.ses.entity.SysUser rename = new com.ses.entity.SysUser();
        rename.setUsername("ent-auth-sf-former");
        rename.setVersion(jdbc.queryForObject("SELECT version FROM sys_user WHERE username = ?",
                Integer.class, SALES));
        sysUserService.updateUser(userId(SALES), rename, operator());
        rename = new com.ses.entity.SysUser();
        rename.setUsername(SALES);
        rename.setVersion(jdbc.queryForObject("SELECT version FROM sys_user WHERE id = ?",
                Integer.class, successor));
        sysUserService.updateUser(successor, rename, operator());
        assertThat(accountActivityService.activity(successor).events()).extracting(event -> event.kind().name())
                .doesNotContain("FAILED");
        assertThat(auditCodes()).as("出来事の記録を消した後も監査に残る（E3 P3-11）")
                .filteredOn("ACCOUNT_USERNAME_CHANGED"::equals).hasSize(2);
        jdbc.update("INSERT INTO t_audit_log (username, method, uri, status, application_code, success_flag, created_at) "
                + "VALUES (?, 'AUTH', '/login', 401, 'LOGIN_FAILURE', FALSE, ?)", SALES, LocalDateTime.now(CLOCK).plusSeconds(1));
        assertThat(accountActivityService.activity(successor).events()).extracting(event -> event.kind().name()).contains("FAILED");
    }

    /** P3-17: 本人の password の変更・無効化・認証アプリの解除で、それまでの送信元を「知らない」に戻す。 */
    @Test
    void 資格情報の変更と停止と解除はそれまでの送信元を忘れる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        defaultGroups();
        String secret = enrolledSales();
        MockHttpSession session = login(SALES, "/mfa/challenge");
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(knownSources(SALES)).isEqualTo(1);
        assertThat(changePassword(session, PASSWORD, "Changed-Second-2026").getStatus()).isEqualTo(200);
        assertThat(knownSources(SALES)).as("本人の変更").isZero();
        for (Action action : List.<Action>of(() -> {
            sysUserService.updateUserStatus(userId(SALES), 0, operator());
            return null;
        }, () -> {
            mfaResetService.reset(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), "紛失", null);
            return null;
        })) {
            jdbc.update("UPDATE t_login_known_source SET last_success_at = ?", LocalDateTime.now(CLOCK));
            assertThat(knownSources(SALES)).isEqualTo(1);
            action.run();
            assertThat(knownSources(SALES)).isZero();
        }
    }

    /** P3-16・P3-23: 節流の停止は監査に残る（回数は1回）。取り消すものが無い取消しは記録しない。 */
    @Test
    void 節流の停止は監査に残り取り消すものの無い取消しは記録しない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        for (int i = 0; i < 15; i++) {
            tryLogin("ent-auth-sf-nobody", "wrong-password");
        }
        List<Map<String, Object>> throttled = jdbc.queryForList("SELECT * FROM t_audit_log WHERE application_code = 'LOGIN_THROTTLED'");
        assertThat(throttled).singleElement().satisfies(row -> {
            assertThat(row.get("USERNAME")).isEqualTo("ent-auth-sf-nobody");
            assertThat(String.valueOf(row.get("STATUS"))).isEqualTo("429");
            assertThat(String.valueOf(row.get("URI"))).contains("kind=LOGIN").contains("scope=ACCOUNT").contains("source=");
        });
        MockHttpSession admin = bootstrapAdministrator();
        assertThat(status(json(delete("/api/users/" + userId(SALES) + "/security/activation?purpose=INITIAL"), ""), admin)).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ?", userId(SALES))).isEmpty();
        issue(SALES, UserActivationPurpose.INITIAL);
        assertThat(status(json(delete("/api/users/" + userId(SALES) + "/security/activation?purpose=INITIAL"), ""), admin)).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ?", userId(SALES))).hasSize(1);
    }

    /** P3-12: 冷却の照会を DB で確かめる（本人の操作・bootstrap・冷却でない種類・24時間より前は数えない）。 */
    @Test
    void 冷却の照会は他人による24時間以内の冷却の種類だけを数える() {
        Long target = userId(SALES);
        Object[][] rows = {{"LOGIN_STOP_RELEASED", userId(BOOTSTRAP_ADMIN), 0, 1}, {"ACTIVATION_REVOKED", userId(BOOTSTRAP_ADMIN), 0, 1},
                {"ROLE_CHANGED", target, 0, 1}, {"ROLE_CHANGED", userId(BOOTSTRAP_ADMIN), 1, 1},
                {"ROLE_CHANGED", userId(BOOTSTRAP_ADMIN), 0, 24 * 3600 + 1}};
        for (Object[] row : rows) {
            insertEvent(target, (String) row[0], (Long) row[1], (Integer) row[2], (Integer) row[3]);
        }
        sensitiveActorPolicy.requireSettled(target);
        for (Long operator : new Long[]{userId(BOOTSTRAP_ADMIN), null}) {
            insertEvent(target, "ROLE_CHANGED", operator, 0, 24 * 3600 - 1);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> sensitiveActorPolicy.requireSettled(target))
                    .as("operator=%s", operator).hasMessage("error.sensitiveActor.cooling");
            jdbc.update("DELETE FROM t_account_security_event WHERE occurred_at > ?", LocalDateTime.now(CLOCK).minusDays(1));
            jdbc.update("DELETE FROM t_account_security_event");
        }
    }

    /** 保存期間を過ぎた記録だけを消す（有効な設定コードと、期間の内の記録は残す）。 */
    @Test
    void 口座の安全の記録は保存期間を過ぎた行だけを消す() {
        requireLocalUsers(LOCAL_USER);
        Long target = userId(SALES);
        insertEvent(target, "ROLE_CHANGED", null, 0, 400 * 24 * 3600 + 60);
        insertEvent(target, "ROLE_CHANGED", null, 0, 400 * 24 * 3600 - 60);
        for (int days : new int[]{401, 399}) {
            jdbc.update("INSERT INTO t_login_known_source (tenant_id, user_id, source_hash, last_success_at) VALUES ('default', ?, ?, ?)",
                    target, String.valueOf(days).repeat(21).substring(0, 63) + "x", LocalDateTime.now(CLOCK).minusDays(days));
            issue(SALES, UserActivationPurpose.INITIAL);
            activationService.revoke(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, target, UserActivationPurpose.INITIAL);
            jdbc.update("UPDATE t_user_activation SET closed_at = ? WHERE id = (SELECT MAX(id) FROM t_user_activation)",
                    LocalDateTime.now(CLOCK).minusDays(days));
            jdbc.update("INSERT INTO t_login_throttle (tenant_id, kind, account_hash, source_hash, attempt_count, touched_at) "
                    + "VALUES ('default', 'LOGIN', ?, ?, 1, ?)", "a".repeat(64), String.valueOf(days).repeat(21).substring(0, 63) + "y",
                    LocalDateTime.now(CLOCK).minusDays(days == 401 ? 2 : 0));
        }
        issue(SALES, UserActivationPurpose.INITIAL);
        cleanupScheduler.cleanup();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_account_security_event", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_known_source", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation", Integer.class)).as("終わった1行と有効な1行").isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_throttle", Integer.class)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- ENT-AUTH-E3

    /** P2-A: IPv6 の確認コードの上限も、知っている送信元と同じ /64 で数える（/128 を変えるだけで上限を外せない）。 */
    @Test
    void 同じ64の送信元を変えても確認コードの上限に達して本人へ知らせる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession known = login(SALES, "/mfa/challenge", "2001:db8:1:2::1");
        assertThat(verify(known, nextCode(secret), "2001:db8:1:2::1").getStatus()).isEqualTo(200);
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            jdbc.update("UPDATE t_login_throttle SET attempt_count = 0, blocked_until = NULL");
            String source = "2001:db8:1:2::" + Integer.toHexString(0x100 + i);
            statuses.add(verify(login(SALES, "/mfa/challenge", source), wrongCode(secret), source).getStatus());
        }
        assertThat(statuses).isEqualTo(List.of(401, 401, 401, 401, 401, 429));
        assertThat(notificationTitles(SALES)).anyMatch(title -> title.contains("securityNotice.secondFactorLocked.title"));
        // 対照: 別の /64（知らない送信元）の行は別に数える
        jdbc.update("UPDATE t_login_throttle SET attempt_count = 0, blocked_until = NULL");
        assertThat(verify(login(SALES, "/mfa/challenge", "2001:db8:1:3::1"), nextCode(secret), "2001:db8:1:3::1").getStatus())
                .isEqualTo(200);
    }

    /** P3-1: bootstrap の間に発行した設定コードも、初回の bootstrap が終わった後に使えば冷却する。 */
    @Test
    void 初回のbootstrapで発行したコードも終わった後に使えば冷却する() throws Exception {
        requireLocalUsers(LOCAL_USER);
        jdbc.update("UPDATE sys_user SET role = '管理者' WHERE username = ?", SALES);
        MockHttpSession admin = bootstrapAdministrator();
        String within = issueByAdministrator(admin, SALES);
        String secret = prepare(within);
        assertThat(complete(within, null, "Correct-Horse-2026", nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(completedBootstrap()).as("対照: 初回の bootstrap の間の使用は免除").isEqualTo("1");
        sensitiveActorPolicy.requireSettled(userId(SALES));

        mfaResetService.reset(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(SALES), "やり直し", null);
        jdbc.update("DELETE FROM t_account_security_event");
        String kept = issueByAdministrator(admin, SALES);
        CLOCK.advance(Duration.ofHours(21));
        assertThat(productionBootstrapMode.isActive()).isFalse();
        secret = prepare(kept);
        assertThat(complete(kept, null, "Correct-Horse-2027", nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(completedBootstrap()).isEqualTo("0");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sensitiveActorPolicy.requireSettled(userId(SALES)))
                .hasMessage("error.sensitiveActor.cooling");
    }

    private String completedBootstrap() {
        return jdbc.queryForObject("SELECT CAST(bootstrap AS VARCHAR) FROM t_account_security_event "
                + "WHERE event_type = 'ACTIVATION_COMPLETED'", String.class);
    }

    /** P3-2: 既に承認済みの外部 ID をもう一度登記しても、記録も通知も冷却もしない（他の管理者の確認を止める手段にしない）。 */
    @Test
    void 変化の無い外部IDの再登記は記録も通知も冷却もしない() throws Exception {
        MockHttpSession admin = bootstrapAdministrator();
        jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag) "
                + "VALUES ('default', 'OIDC', 'https://idp.invalid/ent-auth-e2', 'ent-auth-e2', 1, 0)");
        Long provider = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE client_id = 'ent-auth-e2'", Long.class);
        try {
            for (int i = 0; i < 2; i++) {
                MockHttpServletResponse linked = response(json(post("/api/identity-providers/" + provider + "/external-identities"),
                        "{\"userId\":" + userId(BREAK_GLASS) + ",\"subject\":\"sub-ent-auth-e2\",\"operationReason\":\"登録\"}"), admin);
                assertThat(linked.getStatus()).as(linked.getContentAsString()).isEqualTo(200);
            }
            assertThat(jdbc.queryForList("SELECT * FROM t_account_security_event WHERE user_id = ?", userId(BREAK_GLASS))).hasSize(1);
            assertThat(notificationTitles(BREAK_GLASS)).hasSize(1);
        } finally {
            jdbc.update("DELETE FROM t_user_external_identity WHERE subject LIKE 'sub-ent-auth-e2%'");
            jdbc.update("DELETE FROM m_identity_provider WHERE client_id = 'ent-auth-e2'");
        }
    }

    /** P3-6: 以前に login した送信元・端末の優遇は、後から緊急の口座に指定された口座には効かない。 */
    @Test
    void 緊急の口座に指定された後は以前の送信元と端末を数えない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        Cookie device = deviceCookie(secret);
        assertThat(knownSources(SALES)).isEqualTo(1);
        tryLogin(SALES, "wrong-password", device);
        assertThat(failedCount(SALES)).as("対照: 一般の利用者は、知っている送信元の誤りを口座に数えない").isZero();
        java.util.Set<String> names = oidcSecurityProperties.getBreakGlassUsernames();
        oidcSecurityProperties.setBreakGlassUsernames(new java.util.LinkedHashSet<>(List.of(BREAK_GLASS, SALES)));
        try {
            renewIncident();
            tryLogin(SALES, "wrong-password", device);
            assertThat(failedCount(SALES)).isEqualTo(1);
            jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = ? WHERE username = ?",
                    LocalDateTime.now(CLOCK).plusMinutes(30), SALES);
            assertThat(tryLogin(SALES, PASSWORD, device)).as("停止も効く").isEqualTo("/login?error");
            jdbc.update("UPDATE sys_user SET locked_until = NULL WHERE username = ?", SALES);
            MockHttpSession session = login(SALES, "/mfa/challenge");
            assertThat(verify(session, wrongCode(secret)).getStatus()).isEqualTo(401);
            assertThat(jdbc.queryForList("SELECT source_hash FROM t_mfa_attempt_guard WHERE user_id = ? AND long_failed_count > 0",
                    String.class, userId(SALES))).as("確認コードの主の行は、送信元を問わない1行")
                    .containsExactly(com.ses.common.util.SecurityHashUtil.sha256(
                            "test-production-session-hash-key-0001:mfa-attempt:ANY_SOURCE"));
        } finally {
            oidcSecurityProperties.setBreakGlassUsernames(names);
        }
    }

    /** P3-7: 上限の回が成功したら停止の監査を残さない。断った最初の1回だけを残す。 */
    @Test
    void 上限の回の成功は停止の監査を残さず断った最初だけを残す() throws Exception {
        for (int i = 0; i < 9; i++) {
            jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", BREAK_GLASS);
            tryLogin(BREAK_GLASS, "wrong-password");
        }
        jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE username = ?", BREAK_GLASS);
        String secret = enrolledSecret();
        assertThat(secret).isNotBlank();
        assertThat(auditCodes()).doesNotContain("LOGIN_THROTTLED");
        for (int i = 0; i < 13; i++) {
            tryLogin("ent-auth-sf-nobody", "wrong-password");
        }
        assertThat(auditCodes()).filteredOn("LOGIN_THROTTLED"::equals).hasSize(1);
    }

    /** P3-7: 送信元の合計の停止は、管理者が確認・理由・監査つきで解除できる。 */
    @Test
    void 送信元の合計の停止は管理者が解除でき監査に残る() throws Exception {
        requireLocalUsers(LOCAL_USER);
        enrolledSales();
        MockHttpSession admin = bootstrapAdministrator();
        loginThrottleProperties.setPerSource(20);
        for (int i = 0; i < 22; i++) {
            tryLogin("ent-auth-sf-nobody-" + i, "wrong-password");
        }
        assertThat(tryLogin(SALES, PASSWORD)).isEqualTo("/login?error");
        assertThat(status(json(post("/api/users/login-sources/release"), "{\"reason\":\"\"}"), admin)).isEqualTo(400);
        assertThat(tryLogin(SALES, PASSWORD)).as("理由が無ければ解除しない").isEqualTo("/login?error");
        MockHttpServletResponse released = response(json(post("/api/users/login-sources/release"),
                "{\"reason\":\"社内の全員が入れない\"}"), admin);
        assertThat(released.getStatus()).as(released.getContentAsString()).isEqualTo(200);
        assertThat(tryLogin(SALES, PASSWORD)).isEqualTo("/mfa/challenge");
        assertThat(jdbc.queryForList("SELECT after_state FROM t_audit_log WHERE application_code = 'ACCOUNT_LOGIN_SOURCES_RELEASED'",
                String.class)).singleElement().satisfies(state -> assertThat(state).contains("社内の全員が入れない"));
    }

    /** P3-8: 同じ名前の別の cookie が先にあっても、本人の端末の cookie を使う。 */
    @Test
    void 同じ名前のcookieが先にあっても本人の端末として扱う() throws Exception {
        requireLocalUsers(LOCAL_USER);
        Cookie device = deviceCookie(enrolledSales());
        loginThrottleProperties.setPerSource(5);
        for (int i = 0; i < 6; i++) {
            tryLogin("ent-auth-sf-nobody-" + i, "wrong-password");
        }
        MockHttpServletRequestBuilder login = post("/login").param("username", SALES).param("password", PASSWORD)
                .cookie(new Cookie("SES_DEVICE", "x"), new Cookie("SES_DEVICE", "d1.v1.AAAA.AAAA"), device).with(csrf());
        assertThat(redirect(login, new MockHttpSession())).isEqualTo("/mfa/challenge");
        Cookie[] many = java.util.stream.Stream.concat(java.util.stream.IntStream.range(0, 20)
                .mapToObj(i -> new Cookie("SES_DEVICE", "x" + i)), java.util.stream.Stream.of(device)).toArray(Cookie[]::new);
        assertThat(redirect(post("/login").param("username", SALES).param("password", PASSWORD).cookie(many).with(csrf()),
                new MockHttpSession())).as("調べる数には上限がある").isEqualTo("/login?error");
    }

    /** P3-9: 1つの session の失効・回復コードの作り直し・登録し直しの後は、それまでの端末の cookie が効かない。 */
    @Test
    void sessionの失効と回復コードの作り直しと登録し直しで端末を忘れる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession session = new MockHttpSession();
        for (int step = 0; step < 3; step++) {
            session = login(SALES, "/mfa/challenge");
            Cookie device = verify(session, nextCode(secret)).getCookie("SES_DEVICE");
            assertThat(device).isNotNull();
            jdbc.update("INSERT INTO t_login_known_source (tenant_id, user_id, source_hash, last_success_at) VALUES ('default', ?, ?, ?)",
                    userId(SALES), String.valueOf(step).repeat(64), LocalDateTime.now(CLOCK));
            int known = knownSources(SALES);
            switch (step) {
                case 0 -> {
                    long other = insertActiveSession(SALES, 1);
                    assertThat(status(delete("/api/security/sessions/" + other).with(csrf()), session)).isEqualTo(200);
                }
                case 1 -> assertThat(status(json(post("/api/security/mfa/recovery-codes"), "{}"), session)).isEqualTo(200);
                default -> {
                    secret = startSetup(session);
                    assertThat(status(json(post("/api/security/mfa/enable"), body(nextCode(secret))), session)).isEqualTo(200);
                    assertThat(known).isEqualTo(2);
                    assertThat(knownSources(SALES)).as("登録し直しでは送信元も忘れる（次の login で覚え直す）").isZero();
                }
            }
            jdbc.update("UPDATE sys_user SET locked_until = ? WHERE username = ?", LocalDateTime.now(CLOCK).plusMinutes(30), SALES);
            jdbc.update("DELETE FROM t_login_known_source");
            assertThat(tryLogin(SALES, PASSWORD, device)).as("段 %d の後の端末の cookie", step).isEqualTo("/login?error");
            jdbc.update("UPDATE sys_user SET locked_until = NULL, failed_count = 0 WHERE username = ?", SALES);
        }
    }

    /** P3-15: 通知を書けない時は savepoint へ戻し、操作・記録・監査は成立する（通知だけの半端な行も残らない）。 */
    @Test
    void 通知を書けない時はsavepointへ戻し操作は成立する() throws Exception {
        MockHttpSession admin = bootstrapAdministrator();
        defaultGroups();
        // 管理者の変更の後の評価・通知（taskExecutor の thread）が spy を呼んでいる間に stub すると、stub をその thread に取られる
        // （main の AdministratorChangeReevaluator との合流。ENT-AUTH-E5）。終わるのを待ってから stub する
        awaitNotifications();
        doThrow(new IllegalStateException("outbox を書けない")).when(notificationOutboxService).enqueue(any());
        MockHttpServletResponse created = response(json(post("/api/users"), "{\"username\":\"" + CREATED
                + "\",\"password\":\"Created-Admin-2026\",\"realName\":\"作成\",\"role\":\"管理者\"}"), admin);
        assertThat(created.getStatus()).as(created.getContentAsString()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT event_type FROM t_account_security_event WHERE user_id = ?", String.class, userId(CREATED)))
                .containsExactly("ROLE_CHANGED");
        assertThat(auditCodes()).contains("ACCOUNT_ROLE_CHANGED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_notification WHERE type = 'ACCOUNT_SECURITY' AND dedupe_key LIKE "
                + "'SECURITY:ACCOUNT_%ROLE_CHANGED%'", Integer.class)).as("savepoint へ戻した通知は残らない").isZero();
    }

    private MockHttpSession login(String username, String expectedRedirect, String source) throws Exception {
        MockHttpSession session = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", username).param("password", PASSWORD).header("X-Forwarded-For", source)
                .with(csrf()), session)).isEqualTo(expectedRedirect);
        return session;
    }

    private MockHttpServletResponse verify(MockHttpSession session, String code, String source) throws Exception {
        return response(json(post("/api/security/mfa/verify"), body(code)).header("X-Forwarded-For", source), session);
    }

    private void insertEvent(Long userId, String type, Long operator, int bootstrap, int secondsAgo) {
        jdbc.update("INSERT INTO t_account_security_event (tenant_id, user_id, event_type, operator_user_id, bootstrap, occurred_at) "
                + "VALUES ('default', ?, ?, ?, ?, ?)", userId, type, operator, bootstrap, LocalDateTime.now(CLOCK).minusSeconds(secondsAgo));
    }

    private int knownSources(String username) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_login_known_source WHERE user_id = ? AND last_success_at > ?", Integer.class,
                userId(username), LocalDateTime.now(CLOCK).minusDays(90));
    }

    /** 両方の要素を済ませて、端末の cookie を受け取る。 */
    private Cookie deviceCookie(String secret) throws Exception {
        MockHttpServletResponse done = verify(login(SALES, "/mfa/challenge"), nextCode(secret));
        assertThat(done.getStatus()).isEqualTo(200);
        Cookie device = done.getCookie("SES_DEVICE");
        assertThat(device).as("両方の要素を済ませた browser の cookie").isNotNull();
        return device;
    }

    private String tryLogin(String username, String password, Cookie device) throws Exception {
        return redirect(post("/login").param("username", username).param("password", password).cookie(device).with(csrf()),
                new MockHttpSession());
    }

    private MockHttpSession bootstrapAdministrator() throws Exception {
        MockHttpSession session = login(BOOTSTRAP_ADMIN, "/mfa/setup");
        enroll(session);
        return session;
    }

    private String issueByAdministrator(MockHttpSession admin, String username) throws Exception {
        MockHttpServletResponse issued = response(json(post("/api/users/" + userId(username) + "/security/activation"),
                "{\"purpose\":\"INITIAL\"}"), admin);
        assertThat(issued.getStatus()).as(issued.getContentAsString()).isEqualTo(200);
        return json(issued).get("data").get("code").asText();
    }

    private void assertUsable(String code) throws Exception {
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).isEqualTo(200);
    }

    private void assertUnusable(String code) throws Exception {
        assertThat(activation("inspect", Map.of("code", code)).getStatus()).isEqualTo(404);
    }

    private org.springframework.security.core.Authentication operator() {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(userId(BOOTSTRAP_ADMIN));
        user.setUsername(BOOTSTRAP_ADMIN);
        user.setPassword("");
        user.setRole("管理者");
        List<org.springframework.security.core.authority.SimpleGrantedAuthority> authorities =
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者"));
        org.springframework.security.core.Authentication operator = org.springframework.security.authentication
                .UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, authorities, "default"), null, authorities);
        SecurityContextHolder.getContext().setAuthentication(operator);
        return operator;
    }

    /** role の既定の権限 group（H2 の既定の data には無い）。cleanup で消す。 */
    private void defaultGroups() {
        for (String key : List.of("role-sales", "role-hr", "role-admin")) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM m_permission_group WHERE tenant_id = 'default' AND group_key = ?",
                    Integer.class, key) == 0) {
                jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                        + "VALUES ('default', ?, 'ENT-AUTH-E', 1, 0)", key);
            }
        }
    }

    /** 別の thread が（行の lock を）待つ所まで進むのを待つ。 */
    private static void awaitWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(700);
        int seen = 0;
        while (seen < 20 && thread.isAlive() && System.nanoTime() < deadline) {
            Thread.State state = thread.getState();
            seen = state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING || state == Thread.State.BLOCKED ? seen + 1 : 0;
            thread.join(5);
        }
    }

    // ---------------------------------------------------------------- ENT-AUTH-E4

    /**
     * 通知は要求と別の thread で登録だけを行い、配信は outbox の job に任せる。配信をその thread で行うと、commit の後（tenant の文脈の外）の
     * 失敗を登録の失敗と取り違え、誤った WARN を残す。
     */
    @Test
    void 非同期の通知は登録だけを行い配信をoutboxのjobに任せる() throws Exception {
        requireLocalUsers(LOCAL_USER);
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                com.ses.service.security.SecurityNotifier.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> logged =
                new ch.qos.logback.core.read.ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        List<String> threads = new java.util.concurrent.CopyOnWriteArrayList<>();
        doAnswer(call -> {
            threads.add(Thread.currentThread().getName());
            return call.callRealMethod();
        }).when(notificationOutboxService).enqueue(any());
        try {
            enrolledSales();
            awaitNotifications();
        } finally {
            logger.detachAppender(logged);
        }
        assertThat(threads).isNotEmpty().allMatch(name -> name.startsWith("async-"));
        org.mockito.Mockito.verify(notificationOutboxService, org.mockito.Mockito.never()).dispatchOneAsync(any());
        assertThat(logged.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage).isEmpty();
        List<Map<String, Object>> notices = jdbc.queryForList("SELECT id FROM t_notification WHERE recipient_user_id = ? "
                + "AND dedupe_key LIKE 'SECURITY:ACTIVATION_COMPLETED:%'", userId(SALES));
        assertThat(notices).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_notification_outbox WHERE notification_id = ?", Integer.class,
                notices.get(0).get("ID"))).isEqualTo(1);
    }

    /** P3-3: 通知の savepoint の中の transaction の例外は、実際の transaction でも操作全体を失敗させる（409。何も残らない）。 */
    @Test
    void 通知の途中のtransactionの例外は操作全体を失敗させる() throws Exception {
        MockHttpSession admin = bootstrapAdministrator();
        defaultGroups();
        doThrow(new org.springframework.transaction.TransactionSystemException("savepoint が無い")).when(notificationOutboxService)
                .enqueue(any());
        MockHttpServletResponse refused = response(json(post("/api/users"), "{\"username\":\"" + CREATED
                + "\",\"password\":\"Created-Admin-2026\",\"realName\":\"作成\",\"role\":\"管理者\"}"), admin);
        assertThat(refused.getStatus()).as(refused.getContentAsString()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ?", Integer.class, CREATED)).isZero();
        assertThat(auditCodes()).doesNotContain("ACCOUNT_ROLE_CHANGED");
    }

    /** P2-2: 利用者名「*」（全角は NFKC で同じ）の誤りは、その名前の枠だけで止まり、送信元の合計の停止にならない。 */
    @Test
    void 利用者名のアスタリスクは送信元の合計を止めない() throws Exception {
        requireLocalUsers(LOCAL_USER);
        enrolledSales();
        for (String name : List.of("*", "\uFF0A")) {
            for (int i = 0; i < 20; i++) {
                tryLogin(name, "wrong-password");
            }
        }
        assertThat(tryLogin(SALES, PASSWORD)).as("同じ送信元の別の人").isEqualTo("/mfa/challenge");
        MockHttpSession admin = bootstrapAdministrator();
        int stopped = jdbc.queryForObject("SELECT COUNT(*) FROM t_login_throttle WHERE blocked_until IS NOT NULL", Integer.class);
        assertThat(stopped).as("止まっているのは「*」の口座の行だけ").isEqualTo(1);
        assertThat(response(json(post("/api/users/login-sources/release"), "{\"reason\":\"確認\"}"), admin).getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_login_throttle WHERE blocked_until IS NOT NULL", Integer.class))
                .as("送信元の合計の解除は、口座の行に触れない").isEqualTo(1);
    }

    /** P3-1: 送信元・端末の記録（優遇だけ）が書けなくても、login は成立する。 */
    @Test
    void 送信元と端末を記録できなくてもloginは成立する() throws Exception {
        requireLocalUsers(LOCAL_USER);
        String secret = enrolledSales();
        MockHttpSession session = login(SALES, "/mfa/challenge");
        doThrow(new org.springframework.dao.CannotAcquireLockException("1213")).when(loginThrottle).rememberSource(any(), any());
        doThrow(new org.springframework.dao.CannotAcquireLockException("1213")).when(loginThrottle).trustDevice(any(), any(), any());
        assertThat(verify(session, nextCode(secret)).getStatus()).isEqualTo(200);
        assertThat(status(get("/api/security/sessions"), session)).isEqualTo(200);
        assertThat(auditCodes()).contains("LOGIN_SUCCESS");
    }

    /** P3-2: 管理者でない role の変更と並んだ昇格を、記録なしに戻さない（行の lock の下で、操作の前に見た role と比べる）。 */
    @Test
    void 並んだ昇格を役割の変更が記録なしに戻さない() {
        defaultGroups();
        com.ses.entity.SysUser change = new com.ses.entity.SysUser();
        change.setRole("HR");
        change.setExpectedRole("営業");
        jdbc.update("UPDATE sys_user SET role = '管理者' WHERE username = ?", SALES);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sysUserService.updateUser(userId(SALES), change, operator()))
                .hasMessage("error.common.optimisticLock");
        assertThat(jdbc.queryForObject("SELECT role FROM sys_user WHERE username = ?", String.class, SALES)).isEqualTo("管理者");
        jdbc.update("UPDATE sys_user SET role = '営業' WHERE username = ?", SALES);
        change.setVersion(jdbc.queryForObject("SELECT version FROM sys_user WHERE username = ?",
                Integer.class, SALES));
        sysUserService.updateUser(userId(SALES), change, operator());
        assertThat(jdbc.queryForObject("SELECT role FROM sys_user WHERE username = ?", String.class, SALES)).isEqualTo("HR");
    }

    /** 利用者の作成の画面の案内は、server が password を求める条件と同じ（設定コードで管理する構成では、必須の印を出さない）。 */
    @Test
    void 利用者の作成の案内はpasswordを求める条件と同じになる() throws Exception {
        MockHttpSession admin = bootstrapAdministrator();
        defaultGroups();
        String body = "{\"username\":\"" + CREATED + "\",\"realName\":\"作成\",\"role\":\"営業\"}";
        assertThat(page("/user/list", admin)).contains("id=\"user-password-required\"").doesNotContain("user-password-create-hint\"");
        assertThat(status(json(post("/api/users"), body), admin)).as("password が要る構成").isEqualTo(400);

        doAnswer(call -> BOOTSTRAP_ADMIN.equals(((org.springframework.security.core.Authentication) call.getArgument(0)).getName())
                ? call.callRealMethod() : LOCAL_USER).when(requirementPolicy).requirementFor(any());
        assertThat(page("/user/list", admin)).doesNotContain("id=\"user-password-required\"").contains("id=\"user-password-create-hint\"")
                .contains("アカウントの安全");
        assertThat(status(json(post("/api/users"), body), admin)).as("password が無くても作れる").isEqualTo(200);
        reset(requirementPolicy);

        oidcSecurityProperties.setLocalLoginEnabled(false);
        try {
            assertThat(page("/user/list", admin)).doesNotContain("id=\"user-password-required\"").contains("SSO でログインする利用者");
        } finally {
            oidcSecurityProperties.setLocalLoginEnabled(true);
        }
    }

    /** 引数を省いた default の overload は、CGLIB の proxy を通らず transaction も行の lock も効かない（実 MySQL の並行の試験で見つかった）。 */
    @Test
    void 設定コードの部品はtransactionを通らないdefaultの入口を持たない() {
        assertThat(java.util.Arrays.stream(UserActivationService.class.getMethods()).filter(java.lang.reflect.Method::isDefault)).isEmpty();
    }

    // ---------------------------------------------------------------- helper（並行）

    private interface Action {
        Object run() throws Exception;
    }

    /** 要求を第二要素の判定の前で止め、その間に action を終えてから続ける。 */
    private MockHttpServletResponse inFlight(MockHttpServletRequestBuilder request, MockHttpSession session, Action action)
            throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        Worker worker = new Worker(request, session);
        holdAtAuthorization(worker, reached, proceed);
        worker.start();
        assertThat(reached.await(20, TimeUnit.SECONDS)).as("要求が第二要素の判定の前に着く").isTrue();
        try {
            action.run();
        } finally {
            proceed.countDown();
        }
        MockHttpServletResponse response = worker.await();
        reset(authorizationService);
        return response;
    }

    /** 要求を第二要素の判定の前で止め、action の途中（{@code method} に入った所）で要求を終わらせてから action を続ける。 */
    private MockHttpServletResponse during(MockHttpServletRequestBuilder request, MockHttpSession session, String method,
                                           Action action) throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        Worker worker = new Worker(request, session);
        holdAtAuthorization(worker, reached, proceed);
        worker.start();
        assertThat(reached.await(20, TimeUnit.SECONDS)).as("要求が第二要素の判定の前に着く").isTrue();
        AtomicInteger entered = new AtomicInteger();
        at(method, () -> {
            entered.incrementAndGet();
            proceed.countDown();
            worker.await();
            return null;
        });
        Object result;
        try {
            result = action.run();
        } finally {
            proceed.countDown();
        }
        assertThat(entered.get()).as("%s の途中で要求を終わらせた（結果 %s、監査 %s）", method, result, auditCodes()).isEqualTo(1);
        reset(authorizationService, persistentSessionService);
        return worker.await();
    }

    /** action の途中（{@code method} に入った所）で、別の thread の要求を始めて終わらせてから action を続ける。 */
    private MockHttpServletResponse startedDuring(MockHttpServletRequestBuilder request, MockHttpSession session, String method,
                                                  Action action) throws Exception {
        Worker worker = new Worker(request, session);
        AtomicInteger entered = new AtomicInteger();
        at(method, () -> {
            entered.incrementAndGet();
            worker.start();
            worker.await();
            return null;
        });
        Object result = action.run();
        assertThat(entered.get()).as("%s の途中で要求を始めた（結果 %s、監査 %s）", method, result, auditCodes()).isEqualTo(1);
        reset(persistentSessionService);
        return worker.await();
    }

    private void at(String method, Action hook) {
        AtomicInteger calls = new AtomicInteger();
        org.mockito.stubbing.Answer<Object> answer = call -> {
            if (calls.getAndIncrement() == 0) {
                hook.run();
            }
            return call.callRealMethod();
        };
        if (method.equals("register")) {
            onRegister(answer);
        } else {
            doAnswer(answer).when(persistentSessionService).completeSecondFactor(any(), any());
        }
    }

    /** action 権限の判定（永続 session の検査の後・第二要素の判定の前）で、指定の thread だけを止める。 */
    private void holdAtAuthorization(Thread worker, CountDownLatch reached, CountDownLatch proceed) {
        AtomicInteger calls = new AtomicInteger();
        doAnswer(call -> {
            if (Thread.currentThread() == worker && calls.getAndIncrement() == 0) {
                reached.countDown();
                assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return call.callRealMethod();
        }).when(authorizationService).isAllowed(any(), any());
    }

    private final class Worker extends Thread {

        private final MockHttpServletRequestBuilder request;
        private final MockHttpSession session;
        private final AtomicReference<MockHttpServletResponse> response = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private Runnable onEnd = () -> { };

        Worker(MockHttpServletRequestBuilder request, MockHttpSession session) {
            this.request = request;
            this.session = session;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                response.set(mockMvc.perform(request.session(session).with(viaAlb())).andReturn().getResponse());
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                SecurityContextHolder.clearContext();
                onEnd.run();
            }
        }

        MockHttpServletResponse await() throws InterruptedException {
            join(TimeUnit.SECONDS.toMillis(30));
            assertThat(isAlive()).as("並行の要求が終わらない").isFalse();
            assertThat(failure.get()).isNull();
            assertThat(response.get()).as("並行の要求の応答").isNotNull();
            return response.get();
        }
    }

    /** 指定の thread の「初回の変更の判定」の読取りを、第二要素の判定の後で止める session。 */
    private static final class GapSession extends MockHttpSession {

        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch proceed = new CountDownLatch(1);
        private volatile Thread worker;

        void holdBetweenTheChecksOf(Thread thread) {
            worker = thread;
        }

        /** 2つの判定の間に着くか、その前に止められて終わるまで待つ。 */
        void awaitGapOrEnd(Worker thread) throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (reached.getCount() > 0 && thread.isAlive() && System.nanoTime() < deadline) {
                thread.join(10);
            }
            assertThat(reached.getCount() == 0 || !thread.isAlive()).as("2つの判定の間に着くか、終わる").isTrue();
        }

        @Override
        public Object getAttribute(String name) {
            if (Thread.currentThread() == worker && reached.getCount() > 0
                    && PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE.equals(name)
                    && betweenTheChecks()) {
                reached.countDown();
                try {
                    assertThat(proceed.await(20, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return super.getAttribute(name);
        }

        private static boolean betweenTheChecks() {
            List<String> frames = StackWalker.getInstance().walk(stack -> stack
                    .map(frame -> frame.getClassName() + "#" + frame.getMethodName()).toList());
            return frames.contains(PasswordChangeEnforcementFilter.class.getName() + "#doFilterInternal")
                    && frames.stream().noneMatch(frame -> frame.equals(MfaEnforcementFilter.class.getName() + "#decide"));
        }
    }

    private static void assertRefused(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as("業務の応答を得ない: %s", response.getContentAsString()).isIn(401, 403);
    }

    // ---------------------------------------------------------------- helper

    private MockHttpSession login(String username, String expectedRedirect) throws Exception {
        MockHttpSession session = new MockHttpSession();
        assertThat(redirect(post("/login").param("username", username).param("password", PASSWORD).with(csrf()), session))
                .isEqualTo(expectedRedirect);
        return session;
    }

    private String tryLogin(String username, String password) throws Exception {
        return redirect(post("/login").param("username", username).param("password", password).with(csrf()), new MockHttpSession());
    }

    /** 通知は別の thread で送る。送り終えるまで待つ（queue から取り出す途中の隙間を見落とさないよう、続けて2回空であることを確かめる）。 */
    private void awaitNotifications() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        int idle = 0;
        while (idle < 2 && System.nanoTime() < deadline) {
            idle = taskExecutor.getActiveCount() > 0 || taskExecutor.getQueueSize() > 0 ? 0 : idle + 1;
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
        }
    }

    /** DBの題名はkey形式で保存される（#1230）。日本語文言は表示時に解決される。 */
    private List<String> notificationTitles(String username) {
        awaitNotifications();
        return jdbc.queryForList("SELECT title FROM t_notification WHERE recipient_user_id = ?", String.class, userId(username));
    }

    /** 緊急の口座の incident を、今の時刻で有効にする。 */
    private void renewIncident() {
        LocalDateTime now = LocalDateTime.now(CLOCK);
        jdbc.update("UPDATE t_break_glass_incident SET enabled_from = ?, enabled_until = ?", now.minusMinutes(1), now.plusHours(2));
    }

    /** 次の batch の形: 一般の local の利用者を必須にする。替えるのは「必須か」の判定だけ（本番の部品ではなく、試験の差替え）。 */
    private void requireLocalUsers(MfaRequirementPolicy.Requirement requirement) {
        doAnswer(call -> LOCAL_NAMES.contains(((org.springframework.security.core.Authentication) call.getArgument(0)).getName())
                ? requirement : call.callRealMethod()).when(requirementPolicy).requirementFor(any());
    }

    /** 設定コードで設定した結果。 */
    private record Activated(String secret, List<String> recoveryCodes) {
    }

    /** 一般の利用者を、設定コード（初期設定）で設定して secret を返す。 */
    private String enrolledSales() throws Exception {
        return activate(SALES).secret();
    }

    private Activated activate(String username) throws Exception {
        // 作ったばかりの利用者のパスワードは、誰も知らない乱数
        jdbc.update("UPDATE sys_user SET password = 'not-a-hash' WHERE username = ?", username);
        String code = issue(username, UserActivationPurpose.INITIAL);
        String secret = prepare(code);
        MockHttpServletResponse completed = complete(code, null, PASSWORD, nextCode(secret));
        return new Activated(secret, codes(completed));
    }

    private String issue(String username, UserActivationPurpose purpose) {
        return activationService.issue(userId(BOOTSTRAP_ADMIN), BOOTSTRAP_ADMIN, userId(username), purpose, false).code();
    }

    private String prepare(String code) throws Exception {
        MockHttpServletResponse response = activation("authenticator", Map.of("code", code));
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        return json(response).get("data").get("secret").asText();
    }

    private MockHttpServletResponse complete(String code, String currentPassword, String newPassword, String confirmation)
            throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("code", code);
        body.put("currentPassword", currentPassword);
        body.put("newPassword", newPassword);
        body.put("confirmationCode", confirmation);
        return activation("complete", body);
    }

    private MockHttpServletResponse activation(String step, Map<String, ?> body) throws Exception {
        return response(json(post("/api/auth/activation/" + step), objectMapper.writeValueAsString(body)), new MockHttpSession());
    }

    private void onRegister(org.mockito.stubbing.Answer<Object> answer) {
        doAnswer(answer).when(persistentSessionService).register(any(), any());
        doAnswer(answer).when(persistentSessionService).register(any(), any(), any());
    }

    private void failAudit(String applicationCode) {
        doThrow(new IllegalStateException("監査を書けない")).when(auditLogService).recordRequired(any(), any(), any(), anyInt(),
                eq(applicationCode), anyBoolean());
    }

    private MockHttpServletResponse changePassword(MockHttpSession session, String current, String next) throws Exception {
        return response(json(put("/api/profile/password"),
                "{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}"), session);
    }

    private List<String> codes(MockHttpServletResponse enabled) throws Exception {
        assertThat(enabled.getStatus()).as(enabled.getContentAsString()).isEqualTo(200);
        List<String> codes = new ArrayList<>();
        json(enabled).get("data").get("recoveryCodes").forEach(code -> codes.add(code.asText()));
        return codes;
    }

    /** 長い窓で払った確認の試行。 */
    private int paidAttempts(String username) {
        Integer failed = jdbc.queryForObject("SELECT MAX(long_failed_count) FROM t_mfa_attempt_guard WHERE user_id = ?", Integer.class,
                userId(username));
        return failed == null ? 0 : failed;
    }

    private String origin() {
        return jdbc.queryForObject("SELECT enrollment_origin FROM t_user_mfa WHERE user_id = ?", String.class, userId(SALES));
    }

    @Autowired
    private com.ses.mapper.UserMfaMapper userMfaMapper;

    private int advance(Long id, String secret, long step) {
        return userMfaMapper.advanceLastUsedStep(id, secret, step);
    }

    private Object relogin(MockHttpSession session, String username) throws Exception {
        return redirect(post("/login").param("username", username).param("password", PASSWORD).with(csrf()), session);
    }

    /** 認証アプリを登録し（登録し直し）、回復コードを返す。 */
    private List<String> enroll(MockHttpSession session) throws Exception {
        String secret = startSetup(session);
        return codes(response(json(post("/api/security/mfa/enable"), body(nextCode(secret))), session));
    }

    private String enrollAndReturnSecret(MockHttpSession session) throws Exception {
        String secret = startSetup(session);
        assertThat(status(json(post("/api/security/mfa/enable"), body(nextCode(secret))), session)).isEqualTo(200);
        return secret;
    }

    private String startSetup(MockHttpSession session) throws Exception {
        MockHttpServletResponse setup = response(json(post("/api/security/mfa/setup"), "{}"), session);
        assertThat(setup.getStatus()).as(setup.getContentAsString()).isEqualTo(200);
        JsonNode data = json(setup).get("data");
        assertThat(data.get("qrSvg").asText()).startsWith("<svg ").doesNotContain(data.get("secret").asText());
        assertThat(data.has("otpauthUri")).isFalse();
        return data.get("secret").asText();
    }

    /** 緊急の口座の認証アプリを登録し、その session を終えて secret を返す。 */
    private String enrolledSecret() throws Exception {
        MockHttpSession session = login(BREAK_GLASS, "/mfa/setup");
        String secret = enrollAndReturnSecret(session);
        response(post("/logout").with(csrf()), session);
        return secret;
    }

    /** 時計を1区切り進め、その区切りの本物の code を返す（前に使った区切りと重ならない）。 */
    private static String nextCode(String secret) {
        CLOCK.advance(Duration.ofSeconds(30));
        return TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    /** どの許容の区切りとも一致しない6桁。 */
    private static String wrongCode(String secret) {
        long step = CLOCK.instant().getEpochSecond() / 30;
        for (int candidate = 0; candidate < 1000; candidate++) {
            String code = String.format("%06d", candidate);
            if (java.util.stream.LongStream.rangeClosed(step - 2, step + 2)
                    .noneMatch(value -> TotpUtil.code(secret, value, 6).equals(code))) {
                return code;
            }
        }
        throw new AssertionError();
    }

    private MockHttpServletResponse verify(MockHttpSession session, String code) throws Exception {
        return response(json(post("/api/security/mfa/verify"), body(code)), session);
    }

    private static MfaSessionEvidence evidence(MockHttpSession session) {
        return (MfaSessionEvidence) session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE);
    }

    private static String body(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body).with(csrf());
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private MockHttpServletResponse response(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        MvcResult result = mockMvc.perform(request.session(session).with(viaAlb())).andReturn();
        SecurityContextHolder.clearContext();
        return result.getResponse();
    }

    private int status(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        return response(request, session).getStatus();
    }

    private String redirect(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        String redirect = response(request, session).getRedirectedUrl();
        return redirect == null ? null : redirect.replaceFirst("^https://localhost", "");
    }

    private static String bundle(String file) throws Exception {
        java.util.Properties properties = new java.util.Properties();
        try (java.io.Reader reader = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources", file))) {
            properties.load(reader);
        }
        return properties.getProperty("mfaSetup.title");
    }

    private String page(String uri, MockHttpSession session) throws Exception {
        MockHttpServletResponse response = response(get(uri).accept(MediaType.TEXT_HTML), session);
        assertThat(response.getStatus()).as(uri).isEqualTo(200);
        return response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private MockHttpServletResponse withToken(MockHttpServletRequestBuilder request, MockHttpSession session, Cookie cookie,
                                              String body) throws Exception {
        return withToken(request, session, cookie, cookie.getValue(), body);
    }

    private MockHttpServletResponse withToken(MockHttpServletRequestBuilder request, MockHttpSession session, Cookie cookie,
                                              String header, String body) throws Exception {
        return response(request.cookie(cookie).header("X-XSRF-TOKEN", header).contentType(MediaType.APPLICATION_JSON)
                .content(body), session);
    }

    private long insertActiveSession(String username, int minutesAgo) {
        LocalDateTime now = LocalDateTime.now(CLOCK);
        String hash = "ent-auth-sf-" + username + "-" + minutesAgo + "-" + System.nanoTime();
        jdbc.update("INSERT INTO t_user_session (tenant_id, session_id_hash, user_id, issued_at, last_seen_at, idle_expires_at, "
                + "expires_at, second_factor_pending, deleted_flag) VALUES ('default', ?, ?, ?, ?, ?, ?, 0, 0)", hash,
                userId(username), now.minusMinutes(minutesAgo + 1), now, now.plusMinutes(30), now.plusHours(1));
        Long id = jdbc.queryForObject("SELECT id FROM t_user_session WHERE session_id_hash = ?", Long.class, hash);
        return id == null ? -1 : id;
    }

    private List<Long> activeSessions(String username) {
        return jdbc.queryForList("SELECT id FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL "
                + "AND second_factor_pending = 0", Long.class, userId(username));
    }

    private Map<String, Object> sessionRow(MockHttpSession session) {
        return jdbc.queryForMap("SELECT * FROM t_user_session WHERE session_id_hash = ?",
                session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE));
    }

    private List<String> auditCodes() {
        return jdbc.queryForList("SELECT application_code FROM t_audit_log", String.class);
    }

    private int failedCount(String username) {
        Integer count = jdbc.queryForObject("SELECT COALESCE(failed_count, 0) FROM sys_user WHERE username = ?", Integer.class,
                username);
        return count == null ? -1 : count;
    }

    private Long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    /**
     * 本番と同じ、cookie の token を header へ写す方式（試験用の {@code csrf()} は chain の repository を session 方式へ替えてしまい、
     * 本番の方式を確かめられないため使わない）。
     */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor csrf() {
        return request -> {
            List<Cookie> cookies = new ArrayList<>(request.getCookies() == null ? List.of() : List.of(request.getCookies()));
            cookies.add(new Cookie("XSRF-TOKEN", CSRF_TOKEN));
            request.setCookies(cookies.toArray(new Cookie[0]));
            request.addHeader("X-XSRF-TOKEN", CSRF_TOKEN);
            return request;
        };
    }

    /**
     * ALB（信頼する proxy）経由の HTTPS の要求。session は cookie で届いた有効なものとして扱う（実の container と同じく、login の
     * session 固定の保護が ID を替える）。Spring 7.1 の mock は、要求の session ID を持たない要求の session を「無効」と答え、
     * login で ID を替えなくなったため、6.2 までの mock の既定（有効）をここで明示する。
     */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor viaAlb() {
        return request -> {
            request.setRemoteAddr("10.0.0.5");
            request.addHeader("X-Forwarded-Proto", "https");
            request.setRequestedSessionIdValid(true);
            return request;
        };
    }
}
