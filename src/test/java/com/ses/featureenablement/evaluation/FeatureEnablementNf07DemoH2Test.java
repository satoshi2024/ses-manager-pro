package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.backup.quiesce.BackupQuiesceProductionValidator;
import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.LoginUser;
import com.ses.config.ProductionSchemaVersionGuard;
import com.ses.config.ProductionSecurityConfigurationValidator;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureRuntimeCondition;
import com.ses.config.feature.FeatureSwitches;
import com.ses.entity.SysUser;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementActors;
import com.ses.featureenablement.service.FeatureEnablementOpenResult;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.featureenablement.service.FeatureEnablementSettingChangeService;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.mapper.SysUserMapper;
import com.ses.privacy.production.dsar.PrivacyDsarDecisions;
import com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.service.security.PermissionGroupManagementService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * NF07 の開閉の通し（FE-C05・ENT-FE-C3。feature-enablement-console design §8.5・§14）: {@code prod} の profile の試験の構成で、署名を1件も
 * 登録せずに、privacy-admin の管理者1名が画面の設定（請求への回答の日数・開示する資料を保存する期間・本人確認の手順書の名称と版）を入れ、
 * 保持・保全（{@code NF07_RETENTION}）と本人請求（{@code NF07_DSAR}）を開き、以下を一続きに確かめる。
 *
 * <ul>
 *   <li>開いた直後に実効値（{@code FeatureSwitches}）も OPEN になる（決定の期間の実行時条件が残っていない）。</li>
 *   <li>設定が無い・DB を直接変えて使えない値になった時は開けず、開いていれば定期の評価で本人請求だけが閉じる。</li>
 *   <li>閉じて開き直しても手順書の名称は変わらない。</li>
 *   <li>技術の条件（Journal・privacy-admin 2名以上・group 外の許可行）は1つも外れていない。</li>
 *   <li>{@code AdministratorContinuityGuard} が、開いている間に {@code privacy-admin} を 2 名未満にする解除を拒否する。</li>
 * </ul>
 *
 * <p>「{@code prod} の profile の試験の構成」の範囲（独立再確認 pr134-136 P3-135-3）: 実物なのは NF07 の評価器・継続性の guard・
 * 組の更新・開放の遷移と、{@code prod} の profile で有効になる bean の組立て。次は実物ではない。
 * <ul>
 *   <li>{@code ProductionSecurityConfigurationValidator}・{@code ProductionSchemaVersionGuard}・
 *       {@code BackupQuiesceProductionValidator}・{@code PrivacyJournalStartupVerifier}・{@code FileScanner} は mock
 *       （H2 で起動し、Journal と ClamAV を持たないため。管理者の条件の検査の結果は試験が与える）。</li>
 *   <li>import した {@code application-test.yml} は {@code application-prod.yml} より優先され、OIDC を無効・local login を有効にする
 *       （認証の経路は本試験の対象外。prod の認証の経路は {@code FeatureEnablementProductionSessionIntegrationTest} が確かめる）。</li>
 *   <li>NF07 の旧い開閉の設定（{@code privacy.retention.enabled}・{@code privacy.dsar.enabled}）は与えない: DB の源では読まず、
 *       本番の配備の設定に有れば起動を中止する値のため（import した設定の値は開閉に効かない）。</li>
 * </ul>
 */
@SpringBootTest(properties = {
        "spring.config.import=optional:classpath:application-test.yml",
        "spring.flyway.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:fe_nf07_prod_demo;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL",
        "app.backup-quiesce.enabled=false",
        "app.security.oidc.tenant-id=default",
        "app.security.oidc.issuer-uri=https://idp.invalid/fe-nf07-demo",
        "app.security.oidc.authorization-uri=https://idp.invalid/authorize",
        "app.security.oidc.token-uri=https://idp.invalid/token",
        "app.security.oidc.jwk-set-uri=https://idp.invalid/jwks",
        "app.security.oidc.user-info-uri=https://idp.invalid/userinfo",
        "app.security.oidc.client-id=fe-nf07-demo-client",
        "app.security.oidc.client-secret=fe-nf07-demo-secret",
        "app.security.oidc.break-glass-usernames=admin,breakglass2",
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
        "certification.number-crypto.keys.v1=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE",
        "privacy.journal.datasource.url=jdbc:mysql://journal.invalid:3306/privacy_journal",
        "privacy.journal.datasource.username=nf07_journal_appender",
        "privacy.journal.datasource.password=synthetic-test-only-journal-password",
        "privacy.journal.journal-id=synthetic-journal-001"
})
@ActiveProfiles("prod")
@Import(FeatureEnablementTestConfiguration.class)
@org.springframework.test.context.jdbc.Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional(isolation = Isolation.READ_COMMITTED)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class FeatureEnablementNf07DemoH2Test {

    private static final String TENANT = FeatureEnablementH2Fixture.TENANT;
    private static final String ISSUER = "https://idp.invalid/fe-nf07-demo";
    private static final String RULE = "本人確認手順書 第3版";
    private static final Path UPLOAD_DIR = createTempUploadDir();

    @DynamicPropertySource
    static void registerUploadPath(DynamicPropertyRegistry registry) {
        registry.add("app.upload.base-path", () -> UPLOAD_DIR.toAbsolutePath().toString());
    }

    @MockBean
    private ClientRegistrationRepository clientRegistrationRepository;
    @MockBean
    private ProductionSecurityConfigurationValidator productionSecurityConfigurationValidator;
    @MockBean
    private ProductionSchemaVersionGuard productionSchemaVersionGuard;
    @MockBean
    private BackupQuiesceProductionValidator backupQuiesceProductionValidator;
    @MockBean
    private PrivacyJournalStartupVerifier journalVerifier;
    @MockBean
    private FileScanner fileScanner;

    @Autowired
    private org.springframework.context.ApplicationContext context;
    @Autowired
    private FeatureEnablementSettingChangeService settings;
    @Autowired
    private PrivacyDsarDecisions dsarDecisions;
    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private FeatureEnablementEvaluationService evaluation;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;
    @Autowired
    private FeatureSwitches switches;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private PermissionGroupManagementService permissionGroupManagementService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    private FeatureEnablementH2Fixture fixture;
    private long providerId;
    private long roleAdminGroupId;
    private long privacyAdminGroupId;
    private FeatureEnablementActor first;
    private FeatureEnablementActor second;

    @BeforeEach
    void setUp() {
        clock.reset();
        PrivacyJournalStartupVerifier.Result available = new PrivacyJournalStartupVerifier.Result(
                PrivacyJournalStartupVerifier.Availability.AVAILABLE, List.of());
        when(journalVerifier.reverify()).thenReturn(available);
        when(journalVerifier.enablementResult()).thenReturn(available);
        when(journalVerifier.protectionResult()).thenReturn(available);
        when(fileScanner.scan(any(), any())).thenReturn(FileScanResult.clean("synthetic-clean"));
        when(productionSecurityConfigurationValidator.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.notEvaluated(AdministratorConditionCheck.Condition.OIDC_ADMINISTRATORS, 3),
                AdministratorConditionCheck.notEvaluated(
                        AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, 2)));

        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, "
                + "deleted_flag) VALUES (?, 'OIDC', ?, 'fe-nf07-demo-client', 1, 0)", TENANT, ISSUER);
        providerId = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                Long.class, TENANT, ISSUER);
        roleAdminGroupId = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = 'role-admin'",
                Long.class, TENANT);
        privacyAdminGroupId = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = 'privacy-admin'",
                Long.class, TENANT);

        first = linkedPrivacyAdmin("fe-nf07-pa-1");
        second = linkedPrivacyAdmin("fe-nf07-pa-2");
        AccountingTenantContextHolder.setTenantId(TENANT);
        SecurityContextHolder.getContext().setAuthentication(authentication(first));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @AfterTransaction
    void restoreSharedState() {
        jdbc.update("DELETE FROM t_audit_log WHERE application_code = ?",
                AdministratorContinuityGuard.AUDIT_APPLICATION_CODE);
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        overlay.clearAll(FeatureEnablementOverlay.EVALUATION_UNVERIFIABLE);
        clock.reset();
        holder.reload();
    }

    @AfterAll
    static void cleanTempUploadDir() {
        if (!Files.exists(UPLOAD_DIR)) {
            return;
        }
        try (var paths = Files.walk(UPLOAD_DIR)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception ignored) {
                    // best effort
                }
            });
        } catch (Exception ignored) {
            // best effort
        }
    }

    @Test
    void prod構成で署名を登録せずに1名が設定を入れてNF07の2件を開き閉じ継続性guardを確かめる() {
        // 0. NF07 が閉じている間は、privacy-admin 1 名の解除を継続性 guard が止めない（戻してから本編へ進む）
        Authentication secondAuth = authentication(second);
        SecurityContextHolder.getContext().setAuthentication(secondAuth);
        permissionGroupManagementService.replaceAssignments(first.userId(), Set.of(roleAdminGroupId), secondAuth);
        permissionGroupManagementService.replaceAssignments(first.userId(), Set.of(privacyAdminGroupId), secondAuth);
        SecurityContextHolder.getContext().setAuthentication(authentication(first));

        // 1. 保持・保全は署名なしで開き、開いた直後に実効値も OPEN になる。本人請求は設定が無い間は開けない
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_sign_off", Long.class)).isZero();
        open(Feature.NF07_RETENTION);
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("OPEN");
        assertThat(switches.isEnabled(Feature.NF07_RETENTION)).isTrue();
        assertThat(codes(Feature.NF07_DSAR)).containsExactlyInAnyOrder("dsar.dueDaysUnset", "dsar.packageMaxAgeUnset",
                "dsar.identityRuleUnset");

        // 2. 管理者1名が画面の設定を入れると、その1名が開ける
        settings.change(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30", -1, "社内の手順に合わせるため", true, first);
        settings.change(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, "30", -1, "社内の手順に合わせるため", true, first);
        assertThat(codes(Feature.NF07_DSAR)).containsExactly("dsar.identityRuleUnset");
        settings.change(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, RULE, -1, "社内の手順に合わせるため", true, first);
        assertThat(codes(Feature.NF07_DSAR)).isEmpty();
        open(Feature.NF07_DSAR);
        assertThat(switches.isEnabled(Feature.NF07_DSAR)).isTrue();
        assertThat(dsarDecisions.evaluate().identityRuleRef()).isEqualTo(RULE);
        assertThat(dsarDecisions.evaluate().dueDays()).isEqualTo(30);

        // 3. 閉じて開き直しても、進行中の請求が照合する手順書の名称は変わらない
        service.close(Feature.NF07_DSAR, fixture.stateVersion(Feature.NF07_DSAR), "MANUAL_VERIFICATION", null, second);
        FeatureEnablementH2Fixture.runAfterCommit();
        holder.reload();
        assertThat(switches.isEnabled(Feature.NF07_DSAR)).isFalse();
        assertThat(dsarDecisions.evaluate().identityRuleRef()).isEqualTo(RULE);
        open(Feature.NF07_DSAR);
        assertThat(dsarDecisions.evaluate().identityRuleRef()).isEqualTo(RULE);

        // 4. 期日が過ぎても閉じない（署名の期間を持たない）。設定が使えない値になれば、定期の評価で本人請求だけが閉じる
        clock.advance(Duration.ofDays(400));
        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
        holder.reload();
        assertThat(switches.isEnabled(Feature.NF07_RETENTION)).isTrue();
        assertThat(switches.isEnabled(Feature.NF07_DSAR)).isTrue();
        jdbc.update("UPDATE t_feature_enablement_setting SET setting_value = '手順書 TBD' WHERE setting_key = ?",
                FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE);
        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
        holder.reload();
        assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF07_DSAR)).isEqualTo("dsar.identityRuleUnset");
        assertThat(fixture.state(Feature.NF07_RETENTION)).as("保持・保全は開いたまま").isEqualTo("OPEN");
        jdbc.update("UPDATE t_feature_enablement_setting SET setting_value = ? WHERE setting_key = ?", RULE,
                FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE);
        open(Feature.NF07_DSAR);

        // 5. 技術の条件は外れていない: Journal を使えなければ保持・保全だけが閉じる
        PrivacyJournalStartupVerifier.Result unavailable = new PrivacyJournalStartupVerifier.Result(
                PrivacyJournalStartupVerifier.Availability.UNAVAILABLE, List.of("privilege.missing:pj_head.INSERT"));
        when(journalVerifier.reverify()).thenReturn(unavailable);
        when(journalVerifier.enablementResult()).thenReturn(unavailable);
        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
        holder.reload();
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("OPEN");
        assertThat(codes(Feature.NF07_RETENTION)).containsExactly("journal.privilege.missing:pj_head.INSERT");
        PrivacyJournalStartupVerifier.Result available = new PrivacyJournalStartupVerifier.Result(
                PrivacyJournalStartupVerifier.Availability.AVAILABLE, List.of());
        when(journalVerifier.reverify()).thenReturn(available);
        when(journalVerifier.enablementResult()).thenReturn(available);
        open(Feature.NF07_RETENTION);

        // 6. NF07 が OPEN の間は、別の管理者による privacy-admin 1 名の解除を AdministratorContinuityGuard が拒否する
        // （guard が外側の試験 transaction を rollback-only にするため最後に確かめる）
        SecurityContextHolder.getContext().setAuthentication(secondAuth);
        BusinessException continuityRejected = catchThrowableOfType(
                () -> permissionGroupManagementService.replaceAssignments(first.userId(), Set.of(roleAdminGroupId),
                        secondAuth),
                BusinessException.class);
        assertThat(continuityRejected).isNotNull();
        assertThat(continuityRejected.getCode()).isEqualTo(400);
        assertThat(continuityRejected.getMessageKey()).isEqualTo("error.user.adminContinuity.privacyAdministrators");
        assertThat(continuityRejected.getArgs()).containsExactly(1, 2);
    }

    /** 業務の二人の確認の前提（privacy-admin 2名以上・privacy-admin 以外の許可行なし）は、署名を無くした後も開く条件のまま。 */
    @Test
    void privacy_adminが1名だけなら開けず2名になれば1名で開ける() {
        jdbc.update("UPDATE t_user_permission_group SET deleted_flag = 1 WHERE user_id = ? AND group_id = ?",
                second.userId(), privacyAdminGroupId);
        assertThat(codes(Feature.NF07_RETENTION)).containsExactly("privacyAdmins.insufficient[current=1;required=2]");
        FeatureEnablementOpenResult rejected = FeatureEnablementOpening.attempt(previews, service, Feature.NF07_RETENTION,
                first);
        assertThat(rejected.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("CLOSED");

        jdbc.update("UPDATE t_user_permission_group SET deleted_flag = 0 WHERE user_id = ? AND group_id = ?",
                second.userId(), privacyAdminGroupId);
        open(Feature.NF07_RETENTION);
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("OPEN");
    }

    /**
     * 署名を無くした後も、技術の条件はどれが1つ欠けても開く操作を止める（起動時の検査だけでなく、開く操作が使う評価器で確かめる）: privacy-admin
     * 以外の group の許可行、privacy-admin の group の拒否行、ログインの provider、Journal の設定・接続・検査の部品。
     */
    @Test
    void 技術の条件はどれが1つ欠けても開けない() {
        settings.change(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30", -1, "社内の手順に合わせるため", true, first);
        settings.change(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, "30", -1, "社内の手順に合わせるため", true, first);
        settings.change(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, RULE, -1, "社内の手順に合わせるため", true, first);
        assertThat(codes(Feature.NF07_RETENTION)).isEmpty();
        assertThat(codes(Feature.NF07_DSAR)).isEmpty();

        jdbc.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                + "VALUES (?, 2, 'privacy.hold.view', 0, 0)", TENANT);
        assertBlocked("privacyAllow.outsidePrivacyAdmin[role-sales]");
        jdbc.update("DELETE FROM t_permission_group_action WHERE group_id = 2 AND action_key = 'privacy.hold.view'");

        assertThat(jdbc.update("UPDATE t_permission_group_action SET deny_flag = 1 WHERE group_id = ? "
                + "AND action_key = 'privacy.*' AND deleted_flag = 0", privacyAdminGroupId)).isEqualTo(1);
        for (Feature feature : List.of(Feature.NF07_RETENTION, Feature.NF07_DSAR)) {
            assertThat(evaluatedCodes(feature)).as(feature.name()).contains("privacyAdminGroup.notGrantingPrivacy");
        }
        jdbc.update("UPDATE t_permission_group_action SET deny_flag = 0 WHERE group_id = ? AND action_key = 'privacy.*'",
                privacyAdminGroupId);

        jdbc.update("UPDATE m_identity_provider SET enabled = 0 WHERE id = ?", providerId);
        assertBlocked("privacyAdmins.oidcProviderUnavailable");
        jdbc.update("UPDATE m_identity_provider SET enabled = 1 WHERE id = ?", providerId);

        // Journal は保持・保全だけの条件（本人請求は開ける）。未設定・違反の記録の無い異常・検査の結果が無い時も開かない
        for (PrivacyJournalStartupVerifier.Result result : new PrivacyJournalStartupVerifier.Result[]{
                new PrivacyJournalStartupVerifier.Result(PrivacyJournalStartupVerifier.Availability.NOT_CONFIGURED, List.of()),
                new PrivacyJournalStartupVerifier.Result(PrivacyJournalStartupVerifier.Availability.UNAVAILABLE, List.of()),
                new PrivacyJournalStartupVerifier.Result(PrivacyJournalStartupVerifier.Availability.UNAVAILABLE,
                        List.of("unreachable")), null}) {
            when(journalVerifier.reverify()).thenReturn(result);
            when(journalVerifier.enablementResult()).thenReturn(result);
            assertThat(codes(Feature.NF07_RETENTION)).as(String.valueOf(result)).hasSize(1)
                    .allMatch(code -> code.startsWith("journal."));
            assertThat(FeatureEnablementOpening.attempt(previews, service, Feature.NF07_RETENTION, first).outcome())
                    .isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
            assertThat(codes(Feature.NF07_DSAR)).isEmpty();
        }
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("CLOSED");
        assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("CLOSED");
    }

    /**
     * ENT-UI-D（FE review の P3-12）: 管理者を含む変更の commit の後に、定期の評価を待たずに評価し直す。2名を保つ変更では開いたまま、guard を
     * 経ない減員（外部の認証の取消し）の後は、次の管理者の変更の commit で閉じる。
     */
    @Test
    void 管理者を含む変更のcommitの後に定期の評価を待たずにNF07を閉じる() {
        FeatureEnablementActor third = linkedPrivacyAdmin("fe-nf07-pa-3");
        open(Feature.NF07_RETENTION);
        Authentication secondAuth = authentication(second);
        SecurityContextHolder.getContext().setAuthentication(secondAuth);

        permissionGroupManagementService.replaceAssignments(third.userId(), Set.of(roleAdminGroupId), secondAuth);
        assertThat(administratorChangeCommitted()).as("解除の commit の後の通知").isEqualTo(1);
        assertThat(fixture.state(Feature.NF07_RETENTION)).as("2名いる間は開いたまま").isEqualTo("OPEN");

        jdbc.update("UPDATE t_user_external_identity SET review_status = 'REVOKED' WHERE user_id = ?", first.userId());
        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("OPEN");
        permissionGroupManagementService.replaceAssignments(third.userId(), Set.of(roleAdminGroupId), secondAuth);
        assertThat(administratorChangeCommitted()).isEqualTo(1);

        assertThat(fixture.state(Feature.NF07_RETENTION)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF07_RETENTION)).isEqualTo("privacyAdmins.insufficient[current=1;required=2]");
        assertThat(switches.isEnabled(Feature.NF07_RETENTION)).isFalse();
    }

    /**
     * 継続性 guard が登録した commit の後の通知を実行し（試験の transaction は commit しない）、評価を同じ thread・試験の transaction の中で行う
     * （実物は別の thread。{@code AdministratorChangeReevaluatorTest}）。実行した通知の件数を返す。
     */
    private int administratorChangeCommitted() {
        AdministratorChangeReevaluator reevaluator = context.getBean(AdministratorChangeReevaluator.class);
        org.springframework.test.util.ReflectionTestUtils.setField(reevaluator, "executor",
                (java.util.concurrent.Executor) Runnable::run);
        org.springframework.test.util.ReflectionTestUtils.setField(reevaluator, "outsideTransaction",
                org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        int count = 0;
        for (org.springframework.transaction.support.TransactionSynchronization synchronization
                : org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof AdministratorContinuityGuard.CommittedNotice && invoked.add(synchronization)) {
                synchronization.afterCommit();
                count++;
            }
        }
        return count;
    }

    private final Set<Object> invoked = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** 2つの機能のどちらも、この1つの条件だけで開けない。 */
    private void assertBlocked(String code) {
        for (Feature feature : List.of(Feature.NF07_RETENTION, Feature.NF07_DSAR)) {
            assertThat(codes(feature)).as(feature.name()).containsExactly(code);
            assertThat(FeatureEnablementOpening.attempt(previews, service, feature, first).outcome()).as(feature.name())
                    .isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
            assertThat(fixture.state(feature)).as(feature.name()).isEqualTo("CLOSED");
        }
    }

    /** 行為者の判定を通さない評価（privacy-admin の拒否行は、開く操作の行為者も privacy-admin でなくすため）。 */
    private List<String> evaluatedCodes(Feature feature) {
        return context.getBean(com.ses.featureenablement.condition.FeatureConditionRegistry.class).evaluate(feature,
                        new FeatureEvaluationContext(TENANT, FeatureEvaluationContext.businessDate(clock), clock, holder.get(),
                                FeatureEvaluationContext.Purpose.OPEN, java.util.EnumSet.of(feature), false)).checks().stream()
                .filter(check -> !check.passing()).map(check -> check.code()).toList();
    }

    /** 開く前の確認画面は、条件に加えて、個人情報の管理者の人数・保存期間の規則の件数・設定の値・副入口の状態を業務の言葉で出せる。 */
    @Test
    void 確認画面は人数と規則の件数と設定の値と副入口の状態を出す() {
        settings.change(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30", -1, "社内の手順に合わせるため", true, first);
        FeatureEnablementOpenPreviewService.Preview retention = previews.preview(Feature.NF07_RETENTION, first);
        assertThat(retention.information()).extracting(item -> item.key() + item.args())
                .containsExactly("privacyAdministrators[2, 2]", "retentionPolicies[0]");
        assertThat(retention.subgates()).extracting(subgate -> subgate.code()).containsExactlyInAnyOrder("HOLD_START", "REL",
                "REG");
        assertThat(retention.subgates()).as("trust の登録が無ければ解除と規則の登録は使えない").filteredOn(
                subgate -> !"HOLD_START".equals(subgate.code())).allMatch(subgate -> !subgate.ready());
        FeatureEnablementOpenPreviewService.Preview dsar = previews.preview(Feature.NF07_DSAR, first);
        assertThat(dsar.information()).extracting(item -> item.key()).containsExactly("privacyAdministrators");
        assertThat(dsar.subgates()).isEmpty();
        assertThat(dsar.settings()).filteredOn(value -> value.key().equals(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS))
                .singleElement().satisfies(value -> {
                    assertThat(value.value()).isEqualTo("30");
                    assertThat(value.restricted()).isFalse();
                });
        // 今の状態は操作の指紋に含めない（人数が変わっても、条件が成り立つ限り同じ内容）
        String fingerprint = retention.operationFingerprint();
        linkedPrivacyAdmin("fe-nf07-pa-3");
        FeatureEnablementOpenPreviewService.Preview more = previews.preview(Feature.NF07_RETENTION, first);
        assertThat(more.information().get(0).args()).containsExactly("3", "2");
        assertThat(more.operationFingerprint()).isEqualTo(fingerprint);
    }

    /** 決定の期間の監視（実行時条件）と署名の部品が context に残っていない（残ると DB が OPEN でも実効値が閉になる）。 */
    @Test
    void NF07の実行時条件と署名の部品は残っていない() {
        assertThat(context.getBeansOfType(FeatureRuntimeCondition.class).values())
                .noneMatch(condition -> condition.feature() == Feature.NF07_RETENTION
                        || condition.feature() == Feature.NF07_DSAR);
        assertThat(context.getBeanDefinitionNames()).noneMatch(name -> name.contains("DecisionWindow")
                || name.contains("ApprovalSource") || name.contains("SubgateSignOffs")
                || name.contains("DecisionBindingConsistency"));
        assertThat(context.getBeansOfType(SubgateMonitor.Condition.class).values())
                .extracting(SubgateMonitor.Condition::subgateCode).containsExactlyInAnyOrder("HOLD_START", "REL", "REG");
    }

    /** 今、開く操作を妨げている条件の code。 */
    private List<String> codes(Feature feature) {
        return previews.preview(feature, first).evaluation().checks().stream()
                .filter(check -> !"SATISFIED".equals(check.status()) && !"NOT_APPLICABLE".equals(check.status()))
                .filter(check -> !"ADVISORY".equals(check.category()))
                .map(check -> check.code()).toList();
    }

    private void open(Feature feature) {
        FeatureEnablementOpening.open(previews, service, feature, first);
        FeatureEnablementH2Fixture.runAfterCommit();
        holder.reload();
    }

    private FeatureEnablementActor linkedPrivacyAdmin(String username) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES (?, ?, 'unused', ?, '管理者', 1, 0, 0)", TENANT, username, username);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", TENANT, id, privacyAdminGroupId);
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, "
                        + "reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, 'APPROVED', ?, 1, 0)",
                TENANT, id, providerId, "sub-" + username, LocalDateTime.of(2026, 11, 1, 10, 0));
        return FeatureEnablementActors.of(id, username);
    }

    private Authentication authentication(FeatureEnablementActor actor) {
        SysUser user = sysUserMapper.selectById(actor.userId());
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_管理者")), TENANT);
        return new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities());
    }

    private static Path createTempUploadDir() {
        try {
            return Files.createTempDirectory("fe-nf07-demo-uploads-");
        } catch (Exception e) {
            throw new IllegalStateException("一時 upload directory を作成できません", e);
        }
    }
}
