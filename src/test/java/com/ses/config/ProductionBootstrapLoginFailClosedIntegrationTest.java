package com.ses.config;

import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.exception.BusinessException;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.PersistentSessionService;
import com.ses.test.DisableDefaultTenantTestContext;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A3（micro review N1）: {@code prod} profile の bootstrap の最中に、本物の {@code POST /login} の完了の処理が例外で終わった時、
 * 同じ cookie（session）の次の要求が 401 になること。以前は、初期パスワードを知る者の login がたまたま DB の失敗で 500 になると、
 * bootstrap・初回変更・MFA の印が無い追跡済みの session が残り、パスワードの変更も MFA も無い無制限の管理者の session になった。
 *
 * <p>認証の形を決める値は全て明示し（import した {@code application-test.yml} が {@code application-prod.yml} より優先されるため）、
 * パスワードの種は BCrypt、永続 session・監査・MFA・filter の鎖は実物を使う。
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:ent_auth_prod_bootstrap_login;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        "app.security.oidc.enabled=true",
        "app.security.oidc.local-login-enabled=false",
        "app.security.oidc.break-glass-login-enabled=true",
        "app.security.oidc.require-mfa-assurance=true",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.issuer-uri=https://idp.invalid/ent-auth-bootstrap",
        "app.security.oidc.authorization-uri=https://idp.invalid/ent-auth-bootstrap/authorize",
        "app.security.oidc.token-uri=https://idp.invalid/ent-auth-bootstrap/token",
        "app.security.oidc.jwk-set-uri=https://idp.invalid/ent-auth-bootstrap/jwks",
        "app.security.oidc.user-info-uri=https://idp.invalid/ent-auth-bootstrap/userinfo",
        "app.security.oidc.client-id=ent-auth-bootstrap-client",
        "app.security.oidc.client-secret=ent-auth-bootstrap-secret",
        "app.security.oidc.break-glass-usernames=",
        "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
        "app.security.session.enabled=true",
        "app.security.session.allow-untracked-sessions=false",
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
@Transactional
@DisableDefaultTenantTestContext
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(ProductionBootstrapLoginFailClosedIntegrationTest.BootstrapModeConfiguration.class)
class ProductionBootstrapLoginFailClosedIntegrationTest {

    private static final String ADMIN = ProductionBootstrapMode.BOOTSTRAP_USERNAME;
    private static final String PASSWORD = "Bootstrap-Password-2026";
    private static final String ALB_NODE = "10.0.0.5";
    private static final String ADMIN_API = "/api/users";

    @TestConfiguration
    static class BootstrapModeConfiguration {

        /** 期限内の初回 bootstrap（完了 marker 無し）。prod の判定を明示する。 */
        @Bean
        @Primary
        ProductionBootstrapMode activeProductionBootstrapMode() {
            ProductionBootstrapProperties properties = new ProductionBootstrapProperties();
            properties.setEnabled(true);
            properties.setExpiresAt("2026-11-23T12:00:00+09:00");
            return new ProductionBootstrapMode(properties, true,
                    Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC),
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
    @MockitoSpyBean
    private AccountLockService accountLockService;
    @MockitoSpyBean
    private PersistentSessionService persistentSessionService;
    @MockitoSpyBean
    private com.ses.service.security.MfaService mfaService;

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

    @BeforeEach
    void seed() {
        // V2 の初期管理者を、配備 job が立てる初回変更要求の状態にする
        assertThat(jdbc.update("UPDATE sys_user SET password = ?, password_change_required = 1, failed_count = 0, "
                + "locked_until = NULL, status = 1, tenant_id = 'default' WHERE username = ?",
                new BCryptPasswordEncoder(4).encode(PASSWORD), ADMIN)).isEqualTo(1);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void prodの構成はbootstrapの最中でlocal_loginは無効である() {
        assertThat(environment.acceptsProfiles(Profiles.of("prod"))).isTrue();
        assertThat(oidcSecurityProperties.isEnabled()).isTrue();
        assertThat(oidcSecurityProperties.isLocalLoginEnabled()).isFalse();
        assertThat(oidcSecurityProperties.isBreakGlassUsername(ADMIN)).isFalse();
        assertThat(persistentSessionProperties.isEnabled()).isTrue();
        assertThat(persistentSessionProperties.isAllowUntrackedSessions()).isFalse();
        assertThat(productionBootstrapMode.isActive()).isTrue();
    }

    @Test
    void 登録の後の処理が例外になったloginのsessionは次の要求で使えない() throws Exception {
        // 失敗回数の消去は第二要素の後になった（ENT-AUTH-D A4）ため、登録の後に残る DB の参照（登録の状態の確認）を失敗させる
        jdbc.update("UPDATE sys_user SET password_change_required = 0 WHERE username = ?", ADMIN);
        MockHttpSession session = new MockHttpSession();
        doThrow(new IllegalStateException("DB の切替え中")).when(mfaService).isConfigured(any());

        Throwable thrown = catchThrowable(() -> login(session));

        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessageContaining("DB の切替え中");
        assertUnusable(session);
        assertThat(jdbc.queryForList("SELECT revoke_reason FROM t_user_session s JOIN sys_user u ON u.id = s.user_id "
                + "WHERE u.username = ?", String.class, ADMIN)).as("登録も取り消す").containsExactly("LOGIN_ABORTED");

        // 対照: 例外が無ければ同じ構成で login でき、制限つきの bootstrap session になる。第一要素だけでは失敗回数を消さない
        reset(mfaService);
        jdbc.update("UPDATE sys_user SET password_change_required = 1 WHERE username = ?", ADMIN);
        org.mockito.Mockito.verify(accountLockService, org.mockito.Mockito.never()).onLoginSuccess(any());
        assertRestrictedBootstrapLogin(new MockHttpSession());
    }

    @Test
    void 同じbrowserの再loginで登録が例外になれば前のsessionも使えない() throws Exception {
        MockHttpSession session = new MockHttpSession();
        assertRestrictedBootstrapLogin(session);
        doThrow(new BusinessException("session上限を確認できないためsessionを発行できません")).when(persistentSessionService)
                .register(any(), any(), any());

        Throwable thrown = catchThrowable(() -> login(session));

        assertThat(thrown).isInstanceOf(BusinessException.class).hasMessageContaining("session上限を確認できない");
        assertUnusable(session);

        // 対照: 例外が無ければ、同じ browser の再 login は制限つきの bootstrap session になる
        reset(persistentSessionService);
        MockHttpSession again = new MockHttpSession();
        assertRestrictedBootstrapLogin(again);
        assertRestrictedBootstrapLogin(again);
    }

    // ---------------------------------------------------------------- helper

    private void assertRestrictedBootstrapLogin(MockHttpSession session) throws Exception {
        login(session);
        assertThat(session.isInvalid()).isFalse();
        assertThat(session.getAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        mockMvc.perform(get(ADMIN_API).session(session).with(viaAlb()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("パスワードの変更が必要です"));
    }

    /** 同じ session の次の要求は、API が 401・画面が login へ戻る（管理者の session として使えない）。 */
    private void assertUnusable(MockHttpSession session) throws Exception {
        mockMvc.perform(get(ADMIN_API).session(session).with(viaAlb())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/user/list").accept(MediaType.TEXT_HTML).session(session).with(viaAlb()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrlPattern("**/login"));
        assertThat(session.isInvalid()).isTrue();
    }

    private void login(MockHttpSession session) throws Exception {
        try {
            mockMvc.perform(post("/login").param("username", ADMIN).param("password", PASSWORD).session(session)
                            .with(viaAlb()).with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrlPattern("**" + PasswordChangeEnforcementFilter.CHANGE_PAGE));
        } finally {
            SecurityContextHolder.clearContext();
        }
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
