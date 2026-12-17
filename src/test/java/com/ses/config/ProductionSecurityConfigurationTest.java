package com.ses.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 本番環境のHTTPS、HSTS、Cookieセキュリティ設定を検証する。 */
@SpringBootTest(properties = {
    // prod 単独で起動するため、H2/スキーマは test 設定を import（REV-B2-P1-003: prod+test 併用禁止）
    "spring.config.import=optional:classpath:application-test.yml",
    // 機能スイッチは全 profile で設定の値（既定は全てON）。prod でも app.features.* を読む。
    "spring.flyway.enabled=false",
    "spring.flyway.locations=classpath:db/migration,classpath:db/migration-prod",
    // NF01 二者確認が ON のまま、証跡種別が許可値の外の行がある状態から起動する（sql/production-security-nf01-dual-evidence-h2.sql）
    "spring.sql.init.data-locations=classpath:sql/dummy.sql,classpath:sql/production-security-users-h2.sql,"
            + "classpath:sql/production-security-nf01-dual-evidence-h2.sql",
    "app.security.oidc.break-glass-usernames=admin,breakglass2",
    "app.security.mfa.encryption-key=test-production-mfa-encryption-key-0001",
    "app.security.session.hash-key=test-production-session-hash-key-0001"
    // FWD-SANITIZE: 本番は信頼プロキシ必須（private IPv4のALB subnetだけ）。loopbackは信頼しない。
    // ALB経由の要求は接続元を10.0.0.5にして再現し、MockMvc既定の127.0.0.1は「task内のhealth check」扱いになる。
    ,"app.security.trusted-proxies=10.0.0.0/24"
    ,"app.security.oidc.issuer-uri=https://idp.invalid/tenant/v2.0"
    ,"app.security.oidc.authorization-uri=https://idp.invalid/authorize"
    ,"app.security.oidc.token-uri=https://idp.invalid/token"
    ,"app.security.oidc.jwk-set-uri=https://idp.invalid/jwks"
    ,"app.security.oidc.user-info-uri=https://idp.invalid/userinfo"
    ,"app.security.oidc.client-id=test-client"
    ,"app.security.oidc.client-secret=test-secret"
    ,"app.batch.token-secret=test-batch-token-hmac-secret"
    // prod 単独起動時は compliance gate と certification crypto の fail-fast を満たすテスト鍵が必要
    ,"compliance.gate.credential-crypto.current-key-version=v1"
    ,"compliance.gate.credential-crypto.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE"
    ,"compliance.gate.fingerprint-keys.default.current-key-version=v1"
    ,"compliance.gate.fingerprint-keys.default.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE"
    ,"certification.number-crypto.current-key-version=v1"
    ,"certification.number-crypto.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE"
    // 機能スイッチは指定しない（本番の既定は全てON。FeatureSwitchDefaultsTest が application.yml の既定を確かめる）
    // prod の profile では backup の書込み静止が停止口（DISABLED）で instance を登録し、heartbeat・要求の読取り・保存期間の
    // 削除の thread を動かす。共有の testdb へ書かないよう class 専用の H2 にし、class の後に context を閉じて thread を止める
    // （RB-QUIESCE 2a review P3-5。BackupQuiesceTestContextInventoryTest が固定する）。
    ,"spring.datasource.url=jdbc:h2:mem:prod_security_configuration;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL"
    // importしたapplication-test.ymlと同じ値を明示する（BWQ-007: 全ての@SpringBootTestがtest profileか静止の有効・無効の
    // 明示を持つ）。prodのticketの無いenabled=falseは起動時検査が止めるため、下のvalidatorを@MockBeanにする
    ,"app.backup-quiesce.enabled=false"
})
@AutoConfigureMockMvc
@ActiveProfiles("prod")
@Transactional
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class ProductionSecurityConfigurationTest {

    @MockitoBean
    private ClientRegistrationRepository clientRegistrationRepository;

    // Cookie/HSTS context試験ではDB依存validatorを単体・fixture試験へ分離する。
    @MockitoBean
    private ProductionSecurityConfigurationValidator productionSecurityConfigurationValidator;

    // H2（Flyway無し・flyway_schema_history無し）で起動するため、起動時schema guardは
    // ProductionSchemaVersionGuardTest / FlywayProdFreshInstallMySqlTest へ分離する。
    @MockitoBean
    private ProductionSchemaVersionGuard productionSchemaVersionGuard;

    // backup の書込み静止の prod の起動時検査（停止口の ticket。BackupQuiesceProductionValidatorTest が単体で検証する）。
    // この context は application-test.yml の enabled=false を ticket 無しで使うため置き換える（design.md §12.2）
    @MockitoBean
    private com.ses.backup.quiesce.BackupQuiesceProductionValidator backupQuiesceProductionValidator;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private Environment environment;

    @Autowired
    private com.ses.service.FreeeIntegrationService freeeIntegrationService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private com.ses.privacy.production.PrivacyProductionConfigurationValidator privacyProductionConfigurationValidator;

    @Autowired
    private com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier privacyJournalStartupVerifier;

    @Autowired
    private com.ses.privacy.production.retention.trust.PrivacyTrustStructureState privacyTrustStructureState;

    @Autowired
    private com.ses.config.feature.FeatureSwitches featureSwitches;

    /**
     * 機能スイッチは prod でも設定の値（既定は全てON）。NF01 二者確認の証跡種別が許可値の外にあっても、NF07 保持・保全の条件
     * （privacy-admin・Journal・鍵）を満たさなくても、prod の完全な context は起動する（NF07 の3つの起動時検査 validator・Journal・
     * trust は起動を止めない）。seed は {@code sql/production-security-nf01-dual-evidence-h2.sql}。
     */
    @Test
    void 機能スイッチが既定で全てONのprodは条件を満たさなくても起動する() {
        for (com.ses.config.feature.Feature feature : com.ses.config.feature.Feature.values()) {
            org.assertj.core.api.Assertions.assertThat(featureSwitches.isEnabled(feature)).as(feature.name()).isTrue();
        }
        org.assertj.core.api.Assertions.assertThatCode(privacyProductionConfigurationValidator::validate)
                .doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThat(privacyProductionConfigurationValidator.report().satisfied()).isFalse();
        org.assertj.core.api.Assertions.assertThat(privacyJournalStartupVerifier.protectionResult().availability())
                .isEqualTo(com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier.Availability.NOT_CONFIGURED);
        org.assertj.core.api.Assertions.assertThat(privacyTrustStructureState.sound()).isTrue();
    }

    @Test
    void freee連携を使わない既定のprodはclient設定が無くても起動しMISCONFIGUREDになる() {
        // FINAL-FIX: freeeのprod検査は有効profileも見るため、この@ActiveProfiles("prod")のcontextでも走る。
        // 既定（freee.enabled=false）ならclient設定一式（deploy-runbook §1.0 の27〜30）が無くても起動する。
        // 有効で欠けた場合に起動しないことは FreeeProductionStartupTest が確かめる
        org.assertj.core.api.Assertions.assertThat(environment.getProperty("freee.enabled", Boolean.class)).isFalse();
        org.assertj.core.api.Assertions.assertThat(environment.getProperty("freee.client-id", "")).isEmpty();
        org.assertj.core.api.Assertions.assertThat(environment.getProperty("freee.client-secret", "")).isEmpty();
        org.assertj.core.api.Assertions.assertThat(freeeIntegrationService.connectionStatus().getStatus())
                .isEqualTo("MISCONFIGURED");
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 非HTTPSリクエストはHTTPSへリダイレクトされる() throws Exception {
        mockMvc.perform(get("/login").secure(false))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.LOCATION, "https://localhost/login"));
    }

    @Test
    @com.ses.test.DisableDefaultTenantTestContext
    void XForwardedProtoがHTTPSならログインページへアクセスできる() throws Exception {
        mockMvc.perform(get("/login").header("X-Forwarded-Proto", "https").with(peer(ALB_NODE)))
            .andExpect(status().isOk())
            .andExpect(header().string("Strict-Transport-Security",
                containsString("max-age=31536000")));
    }

    @Test
    @com.ses.test.DisableDefaultTenantTestContext
    void 信頼しない接続元のXForwardedProtoではHTTPSと扱わずリダイレクトする() throws Exception {
        for (String untrusted : new String[]{"127.0.0.1", "203.0.113.5", "10.0.1.5"}) {
            mockMvc.perform(get("/login").header("X-Forwarded-Proto", "https").with(peer(untrusted)))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "https://localhost/login"))
                .andExpect(header().doesNotExist("Strict-Transport-Security"));
        }
    }

    @Test
    @com.ses.test.DisableDefaultTenantTestContext
    void health系3pathはloopbackからのHTTPでもリダイレクトせず状態だけを返す() throws Exception {
        // FWD-SANITIZE P2-1: ECS container health check（task内の127.0.0.1・X-Forwarded-Protoなし）を再現する。
        for (String probe : new String[]{"/actuator/health/liveness", "/actuator/health/readiness"}) {
            mockMvc.perform(get(probe).secure(false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist())
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION));
        }
        // 集約healthはindicator次第で200/503（ALBはreadinessだけを見る）。302にはならない。
        mockMvc.perform(get("/actuator/health").secure(false))
            .andExpect(status().is(org.hamcrest.Matchers.anyOf(
                org.hamcrest.Matchers.is(200), org.hamcrest.Matchers.is(503))))
            .andExpect(jsonPath("$.status").exists())
            .andExpect(jsonPath("$.components").doesNotExist())
            .andExpect(jsonPath("$.details").doesNotExist());
    }

    @Test
    @com.ses.test.DisableDefaultTenantTestContext
    void health以外のactuatorと通常画面はHTTPならHTTPSへリダイレクトする() throws Exception {
        for (String path : new String[]{"/actuator/prometheus", "/actuator/env", "/actuator/health/db",
                "/actuator/health/liveness/extra", "/actuator/health/", "/login", "/dashboard", "/api/engineers"}) {
            mockMvc.perform(get(path).secure(false))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "https://localhost" + path));
        }
        // health probeでもGET以外はHTTPS強制のまま
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/actuator/health/liveness").secure(false))
            .andExpect(status().is3xxRedirection());
    }

    private static final String ALB_NODE = "10.0.0.5";

    private static org.springframework.test.web.servlet.request.RequestPostProcessor peer(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    @Test
    void 本番Cookie設定が有効になっている() {
        org.junit.jupiter.api.Assertions.assertEquals("true",
            environment.getProperty("app.security.require-https"));
        org.junit.jupiter.api.Assertions.assertEquals("true",
            environment.getProperty("server.servlet.session.cookie.secure"));
        org.junit.jupiter.api.Assertions.assertEquals("lax",
            environment.getProperty("server.servlet.session.cookie.same-site"));
    }
}
