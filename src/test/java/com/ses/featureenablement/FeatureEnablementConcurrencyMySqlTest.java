package com.ses.featureenablement;

import com.ses.featureenablement.service.FeatureEnablementSettingChangeService;
import com.ses.featureenablement.service.FeatureEnablementOpenResult;
import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.service.FeatureEnablementOpenCommand;
import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A05（design §5.1・§11.4）・ENT-FE-C1: 実 MySQL 8.4 の READ COMMITTED と行 lock で、機能の開放の書込みの並行を確かめる。
 *
 * <ul>
 *   <li>同じ内容を確かめた2人が同時に開いても1件だけ成功し、もう1人は 409（世代の行の lock で直列になり、後の側は開いた状態を読む）。</li>
 *   <li>子を開く操作と親の閉鎖の並行は、どちらの順でも「親は手動で閉じ、子は開いていない」に落ち着く。</li>
 *   <li>開く × 閉じる、開く × 自動閉鎖、開く × 設定の変更、開く × 署名の取消し・差替えの並行で、確かめた内容と違う状態では開かない。</li>
 *   <li>監査に失敗した開く操作は、開放状態・履歴・世代を残さず rollback する（実 commit の経路）。</li>
 *   <li>混ぜた並行で deadlock も lock 待ちの timeout も起きない（世代の行を最初に lock する順のため）。</li>
 * </ul>
 * <p>各 test は別の開放単位を使うか、前の状態を整えてから始める。commit した行は class 専用の container DB に残る。</p>
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Tag("mysql")
@Testcontainers
class FeatureEnablementConcurrencyMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_feature_enablement_concurrency")
            .withUsername("root")
            .withPassword("ses");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private FeatureEnablementSettingChangeService settingChanges;
    /** {@code FeatureEnablementTestConfiguration} の spy（試験ごとに reset される）。 */
    @Autowired
    private com.ses.service.AuditLogService auditLogService;
    @Autowired
    private com.ses.featureenablement.evaluation.FeatureEnablementEvaluationService evaluation;
    @Autowired
    private com.ses.featureenablement.evaluation.FeatureEnablementEvaluationWriter evaluationWriter;
    @Autowired
    private com.ses.featureenablement.state.FeatureEnablementSnapshotLoader loader;
    @Autowired
    private com.ses.featureenablement.state.FeatureEnablementSnapshotHolder holder;
    @Autowired
    private com.ses.config.feature.FeatureSwitches switches;
    @Autowired
    private com.ses.mapper.FeatureEnablementGenerationMapper generationMapper;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired
    private com.ses.featureenablement.service.FeatureEnablementWriteSupport write;
    @Autowired
    private com.ses.featureenablement.service.FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private com.ses.mapper.FeatureEnablementStateMapper stateMapper;
    @Autowired
    private com.ses.featureenablement.state.FeatureEnablementStateSource stateSource;
    @Autowired
    private com.ses.featureenablement.config.FeatureEnablementProperties featureProperties;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    private FeatureEnablementH2Fixture fixture;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
    }

    @Test
    void 同じ内容を確かめた2人が同時に開いても1件だけ成功しもう1人は409() throws Exception {
        FeatureEnablementActor first = fixture.admin();
        FeatureEnablementActor second = fixture.admin();
        ensureClosed(Feature.NF01, first);
        long before = openedEvents(Feature.NF01);
        FeatureEnablementOpenCommand firstCommand = FeatureEnablementOpening.command(previews.preview(Feature.NF01, first));
        FeatureEnablementOpenCommand secondCommand = FeatureEnablementOpening.command(previews.preview(Feature.NF01, second));
        assertThat(firstCommand.operationFingerprint()).isEqualTo(secondCommand.operationFingerprint());

        List<Object> outcomes = race(
                () -> service.open(Feature.NF01, firstCommand, first),
                () -> service.open(Feature.NF01, secondCommand, second));

        assertNoLockFailure(outcomes);
        assertThat(outcomes.stream().filter(outcome -> outcome instanceof FeatureEnablementOpenResult result
                && result.opened()).count()).as("開くのは1件だけ").isEqualTo(1);
        assertThat(outcomes.stream().filter(outcome -> outcome instanceof BusinessException failure
                && "error.featureEnablement.stateNotOpenable".equals(failure.getMessageKey())).count())
                .as("もう1人は既に開いているという 409").isEqualTo(1);
        assertThat(fixture.state(Feature.NF01)).isEqualTo("OPEN");
        assertThat(openedEvents(Feature.NF01)).as("開いた履歴は1行").isEqualTo(before + 1);
    }

    @Test
    void 子を開く操作と親の閉鎖の並行はどちらの順でも親が閉じ子は開いていない() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor closer = fixture.admin();
        ensureOpen(Feature.NF03, opener);
        ensureClosed(Feature.NF03_CERTIFICATION_PII, closer);
        FeatureEnablementOpenCommand child = FeatureEnablementOpening.command(
                previews.preview(Feature.NF03_CERTIFICATION_PII, opener));
        int parentVersion = fixture.stateVersion(Feature.NF03);

        List<Object> outcomes = race(
                () -> service.open(Feature.NF03_CERTIFICATION_PII, child, opener),
                () -> {
                    service.close(Feature.NF03, parentVersion, "MANUAL_OWNER_DECISION", null, closer);
                    return "closed";
                });

        assertNoLockFailure(outcomes);
        assertThat(outcomes.get(1)).as("親の閉鎖は必ず成功する").isEqualTo("closed");
        assertThat(fixture.state(Feature.NF03)).isEqualTo("MANUALLY_CLOSED");
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).as("子は開いていない")
                .isIn("CLOSED", "AUTO_CLOSED", "MANUALLY_CLOSED");
        FeatureEnablementOpenResult result = (FeatureEnablementOpenResult) outcomes.get(0);
        if (result.opened()) {
            assertThat(fixture.closedReason(Feature.NF03_CERTIFICATION_PII)).as("子が先なら親の閉鎖が閉じる")
                    .isEqualTo("PARENT_CLOSED");
        } else {
            assertThat(result.outcome()).as("閉鎖が先なら、確かめた内容（親の状態）と違う")
                    .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        }
    }

    /** 開く × 閉じる: 閉鎖は確かめた版だけを閉じる。どちらの順でも矛盾しない状態に落ち着き、閉じた後の開き直しは新しい確認が要る。 */
    @Test
    void 開く操作と閉鎖の並行は確かめた版だけを閉じ確かめた内容だけを開く() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor closer = fixture.admin();
        ensureClosed(Feature.NF10, closer);
        FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(previews.preview(Feature.NF10, opener));
        int closedVersion = fixture.stateVersion(Feature.NF10);

        List<Object> outcomes = race(
                () -> service.open(Feature.NF10, command, opener),
                () -> {
                    service.close(Feature.NF10, closedVersion + 1, "MANUAL_OPERATION_ERROR", null, closer);
                    return "closed";
                });

        assertNoLockFailure(outcomes);
        FeatureEnablementOpenResult opened = (FeatureEnablementOpenResult) outcomes.get(0);
        assertThat(opened.opened()).as("閉鎖は開いていない間は何も変えない").isTrue();
        if ("closed".equals(outcomes.get(1))) {
            assertThat(fixture.state(Feature.NF10)).isEqualTo("MANUALLY_CLOSED");
        } else {
            assertThat(((BusinessException) outcomes.get(1)).getMessageKey())
                    .isEqualTo("error.featureEnablement.stateNotOpen");
            assertThat(fixture.state(Feature.NF10)).isEqualTo("OPEN");
        }
        // 古い確認の内容では開き直せない
        ensureClosed(Feature.NF10, closer);
        assertThat(service.open(Feature.NF10, command, opener).outcome())
                .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        assertThat(fixture.state(Feature.NF10)).isEqualTo("MANUALLY_CLOSED");
    }

    /**
     * ENT-FE-C4（c1 P3-16・c12b P3-12）: 同じ開放単位を開く操作 × 開く前の判定による自動閉鎖。世代の行で直列になり、自動閉鎖が後なら閉じる側に
     * 倒れる（開いたままの取りこぼしも、閉じた後の二重の遷移も無い）。自動閉鎖が先なら何も変えず、確かめた版のまま開く。
     */
    @Test
    void 同じ開放単位を開く操作と古い判定の自動閉鎖の並行は直列になり後の操作の状態に落ち着く() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor closer = fixture.admin();
        for (int round = 0; round < 10; round++) {
            ensureClosed(Feature.NF10, closer);
            FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(previews.preview(Feature.NF10, opener));
            int version = fixture.stateVersion(Feature.NF10);
            long openedBefore = openedEvents(Feature.NF10);

            List<Object> outcomes = race(
                    () -> service.open(Feature.NF10, command, opener),
                    () -> service.autoClose(Feature.NF10, "TEST_STALE_JUDGEMENT", false));

            assertNoLockFailure(outcomes);
            assertThat(((FeatureEnablementOpenResult) outcomes.get(0)).opened()).as("round %d", round).isTrue();
            assertThat(openedEvents(Feature.NF10)).isEqualTo(openedBefore + 1);
            if (Boolean.TRUE.equals(outcomes.get(1))) {
                assertThat(fixture.state(Feature.NF10)).isEqualTo("AUTO_CLOSED");
                assertThat(fixture.closedReason(Feature.NF10)).isEqualTo("TEST_STALE_JUDGEMENT");
                assertThat(fixture.stateVersion(Feature.NF10)).isEqualTo(version + 2);
            } else {
                assertThat(outcomes.get(1)).isEqualTo(Boolean.FALSE);
                assertThat(fixture.state(Feature.NF10)).isEqualTo("OPEN");
                assertThat(fixture.stateVersion(Feature.NF10)).isEqualTo(version + 1);
            }
        }
    }

    @Test
    void 開く操作と閉鎖と自動閉鎖と評価の記録を混ぜた並行でdeadlockもlock待ちのtimeoutも起きない() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor closer = fixture.admin();
        ensureOpen(Feature.NF10, opener);
        ensureClosed(Feature.NF01, closer);
        FeatureEnablementOpenCommand nf01 = FeatureEnablementOpening.command(previews.preview(Feature.NF01, opener));
        int nf10Version = fixture.stateVersion(Feature.NF10);

        List<Object> outcomes = race(
                () -> service.open(Feature.NF01, nf01, opener),
                () -> {
                    service.close(Feature.NF10, nf10Version, "MANUAL_OWNER_DECISION", null, closer);
                    return "closed";
                },
                // 先に閉じられていれば、評価の記録は何も書かずに null を返す（他の操作の結果の null は、今までどおり失敗にする）
                () -> {
                    java.time.LocalDateTime since =
                            evaluationWriter.markUnverifiable(Feature.NF10, "journal.unreachable", false, null);
                    return since == null ? NOT_OPEN_ANY_MORE : since;
                },
                () -> service.autoClose(Feature.NF10, "TEST_RACE", false));

        assertNoLockFailure(outcomes);
        assertThat(outcomes.get(2)).as("評価の記録は、始まりの時刻を書くか、閉じた後で何も書かないかのどちらかで、失敗しない")
                .satisfiesAnyOf(outcome -> assertThat(outcome).isInstanceOf(java.time.LocalDateTime.class),
                        outcome -> assertThat(outcome).isEqualTo(NOT_OPEN_ANY_MORE));
        assertThat(fixture.state(Feature.NF01)).isEqualTo("OPEN");
        assertThat(fixture.state(Feature.NF10)).isIn("MANUALLY_CLOSED", "AUTO_CLOSED");
    }

    /** 開く × 設定の変更: 顧客ポータルは、確かめた公開範囲と違う値になった後には開かない（操作の指紋に値を含む）。 */
    @Test
    void 開く操作と設定の変更の並行は確かめた値と違えば開かない() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor changer = fixture.admin();
        // 暦に依らず NF02 を開いた状態から始める（この class 専用の DB）
        if (!"OPEN".equals(fixture.state(Feature.NF02))) {
            fixture.openDirectly(Feature.NF02, opener);
        }
        ensureClosed(Feature.NF02_CUSTOMER_PORTAL, changer);
        FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(
                previews.preview(Feature.NF02_CUSTOMER_PORTAL, opener));
        String key = FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE;
        int settingVersion = settingChanges.settings(changer).get(0).version();

        List<Object> outcomes = race(
                () -> service.open(Feature.NF02_CUSTOMER_PORTAL, command, opener),
                () -> settingChanges.change(key, "2027-04-01T00:00:00+09:00", settingVersion, "並行の試験のため", true, changer));

        assertNoLockFailure(outcomes);
        assertThat(outcomes.get(1)).as("設定の変更は必ず成功する")
                .isInstanceOf(FeatureEnablementSettingChangeService.SettingView.class);
        FeatureEnablementOpenResult result = (FeatureEnablementOpenResult) outcomes.get(0);
        if (result.opened()) {
            assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("OPEN");
        } else {
            assertThat(result.outcome()).as("設定の変更が先なら確かめた内容と違う")
                    .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
            assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("CLOSED");
        }
    }

    /**
     * ENT-FE-C2b（P3-15）: 取込元の名単を空にする変更 × NF06 を開く。どちらの順でも「開いているのに名単が空」にならない: 開く方が先なら
     * 空にする変更は 409、変更が先なら確かめた名単と違うので開かない。NF06 のほかの条件（鍵・権限・法人）に依らないよう、名単の条件だけの
     * 評価器で組み立てた開く操作を、実際の transaction（READ COMMITTED）で流す。
     */
    @Test
    void 取込元の名単を空にする変更とNF06を開く操作の並行はどちらの順でも名単の無いまま開かない() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor changer = fixture.admin();
        String key = FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES;
        com.ses.importcenter.metadata.ImportAdmissionSettingSource.Database source =
                new com.ses.importcenter.metadata.ImportAdmissionSettingSource.Database(holder,
                        com.ses.featureenablement.state.FeatureEnablementTenant.fixed("default"));
        com.ses.featureenablement.condition.FeatureConditionEvaluator codesOnly =
                new com.ses.featureenablement.condition.FeatureConditionEvaluator() {
                    @Override
                    public java.util.Set<Feature> features() {
                        return java.util.Set.of(Feature.NF06);
                    }

                    @Override
                    public List<com.ses.featureenablement.condition.FeatureConditionCheck> evaluate(Feature feature,
                            com.ses.featureenablement.condition.FeatureEvaluationContext context) {
                        boolean complete = source.fromSnapshot(context.snapshot()).complete();
                        com.ses.featureenablement.condition.FeatureConditionCheck.Category category =
                                com.ses.featureenablement.condition.FeatureConditionCheck.Category.SETTING;
                        return List.of(complete ? com.ses.featureenablement.condition.FeatureConditionCheck.satisfied(
                                "importCenter.admission.complete", category, null)
                                : com.ses.featureenablement.condition.FeatureConditionCheck.unsatisfied(
                                "importCenter.admission.sourceCodes.missing", category));
                    }
                };
        com.ses.featureenablement.condition.FeatureConditionRegistry registry =
                new com.ses.featureenablement.condition.FeatureConditionRegistry(catalog, List.of(codesOnly));
        com.ses.featureenablement.service.FeatureEnablementServiceImpl opening =
                new com.ses.featureenablement.service.FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog,
                        stateMapper, stateSource, featureProperties);
        FeatureEnablementOpenPreviewService openingPreviews = new FeatureEnablementOpenPreviewService(actorPolicy, registry,
                catalog, loader, stateSource, new com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults(),
                com.ses.featureenablement.state.FeatureEnablementTenant.fixed("default"), featureProperties, clock);
        org.springframework.transaction.support.TransactionTemplate readCommitted =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        for (int round = 0; round < 5; round++) {
            ensureClosed(Feature.NF06, changer);
            FeatureEnablementSettingChangeService.SettingView before = settingChanges.settings(changer).get(1);
            assertThat(before.key()).isEqualTo(key);
            int version = before.value() != null ? before.version()
                    : settingChanges.change(key, "crm-legacy", before.version(), "並行の試験の準備", true, changer).version();
            FeatureEnablementOpenPreviewService.Preview preview = openingPreviews.preview(Feature.NF06, opener);
            assertThat(preview.allowed()).as("並行の前は開ける").isTrue();

            List<Object> outcomes = race(
                    () -> readCommitted.execute(status -> opening.open(Feature.NF06,
                            FeatureEnablementOpening.command(preview), opener)),
                    () -> settingChanges.change(key, "", version, "並行の試験のため", true, changer));

            assertNoLockFailure(outcomes);
            FeatureEnablementOpenResult opened = (FeatureEnablementOpenResult) outcomes.get(0);
            String value = settingChanges.settings(changer).get(1).value();
            if (opened.opened()) {
                assertThat(((BusinessException) outcomes.get(1)).getMessageKey())
                        .as("開いた後は空にできない").isEqualTo("error.featureEnablement.settingRequiredWhileOpen");
                assertThat(fixture.state(Feature.NF06)).isEqualTo("OPEN");
                assertThat(value).isEqualTo("crm-legacy");
            } else {
                assertThat(opened.outcome()).as("確かめた名単と違うので開かない")
                        .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
                assertThat(outcomes.get(1)).isInstanceOf(FeatureEnablementSettingChangeService.SettingView.class);
                assertThat(fixture.state(Feature.NF06)).isNotEqualTo("OPEN");
                assertThat(value).isNull();
            }
        }
        ensureClosed(Feature.NF06, changer);
    }

    /** 設定の変更 × 設定の変更: 同じ版を確かめた2人のうち1件だけが成功する。 */
    @Test
    void 同じ設定を同時に変えると1件だけ成功しもう1人は内容の変化の409() throws Exception {
        FeatureEnablementActor first = fixture.admin();
        FeatureEnablementActor second = fixture.admin();
        String key = FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE;
        int version = settingChanges.settings(first).get(0).version();

        List<Object> outcomes = race(
                () -> settingChanges.change(key, "2028-01-01T00:00:00+09:00", version, "並行の試験のため", true, first),
                () -> settingChanges.change(key, "2028-02-01T00:00:00+09:00", version, "並行の試験のため", true, second));

        assertNoLockFailure(outcomes);
        assertThat(outcomes.stream().filter(FeatureEnablementSettingChangeService.SettingView.class::isInstance).count())
                .isEqualTo(1);
        assertThat(outcomes.stream().filter(outcome -> outcome instanceof BusinessException failure
                && "error.featureEnablement.contentChanged".equals(failure.getMessageKey())).count()).isEqualTo(1);
    }

    /** 監査に失敗した開く操作は、開放状態・履歴・世代を残さない（実際に commit・rollback する経路）。 */
    @Test
    void 監査に失敗した開く操作は開放状態も履歴も世代も残さない() {
        FeatureEnablementActor opener = fixture.admin();
        ensureClosed(Feature.NF10, opener);
        FeatureEnablementOpenCommand command = FeatureEnablementOpening.command(previews.preview(Feature.NF10, opener));
        String stateBefore = fixture.state(Feature.NF10);
        int versionBefore = fixture.stateVersion(Feature.NF10);
        long eventsBefore = openedEvents(Feature.NF10);
        Long generationBefore = generationMapper.selectGeneration("default");
        org.mockito.Mockito.doThrow(new IllegalStateException("audit")).when(auditLogService)
                .recordDomainEventRequired(org.mockito.ArgumentMatchers.argThat(entry -> entry != null
                        && "FEATURE_OPENED".equals(entry.getApplicationCode())));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> service.open(Feature.NF10, command, opener)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(fixture.state(Feature.NF10)).isEqualTo(stateBefore);
        assertThat(fixture.stateVersion(Feature.NF10)).isEqualTo(versionBefore);
        assertThat(openedEvents(Feature.NF10)).isEqualTo(eventsBefore);
        assertThat(generationMapper.selectGeneration("default")).isEqualTo(generationBefore);
        org.mockito.Mockito.reset(auditLogService);
        assertThat(service.open(Feature.NF10, command, opener).opened()).as("rollback の後は同じ確認の内容で開ける").isTrue();
    }

    /** FE-A07: 定期の自動閉鎖 × 子を開く操作。どちらの順でも親は自動閉鎖し、子は開いていない。 */
    @Test
    void 自動閉鎖と子を開く操作の並行はどちらの順でも親が閉じ子は開いていない() throws Exception {
        FeatureEnablementActor opener = fixture.admin();
        FeatureEnablementActor closer = fixture.admin();
        ensureOpen(Feature.NF03, opener);
        ensureClosed(Feature.NF03_CERTIFICATION_PII, closer);
        FeatureEnablementOpenCommand child = FeatureEnablementOpening.command(
                previews.preview(Feature.NF03_CERTIFICATION_PII, opener));

        List<Object> outcomes = race(
                () -> service.open(Feature.NF03_CERTIFICATION_PII, child, opener),
                () -> service.autoClose(Feature.NF03, "TEST_CONDITION", false));

        assertNoLockFailure(outcomes);
        assertThat(outcomes.get(1)).isEqualTo(true);
        assertThat(fixture.state(Feature.NF03)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).isIn("CLOSED", "AUTO_CLOSED", "MANUALLY_CLOSED");
        FeatureEnablementOpenResult result = (FeatureEnablementOpenResult) outcomes.get(0);
        if (!result.opened()) {
            assertThat(result.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        }
    }

    /** FE-A07: 評価できない状態の始まりは DB にあり、2つの instance 相当の snapshot が同じに閉じる（review P2-2 (c)）。 */
    @Test
    void 評価できない状態の始まりは2つのinstance相当のsnapshotで同じに閉じる() {
        ensureOpen(Feature.NF10, fixture.admin());

        evaluationWriter.markUnverifiable(Feature.NF10, "journal.unreachable", false, null);
        com.ses.featureenablement.state.FeatureEnablementSnapshot first = loader.load("default");
        com.ses.featureenablement.state.FeatureEnablementSnapshot second = loader.load("default");

        assertThat(first.unit(Feature.NF10).unverifiableSince()).isNotNull()
                .isEqualTo(second.unit(Feature.NF10).unverifiableSince());
        holder.reload();
        assertThat(switches.isEnabled(Feature.NF10)).as("評価できない間は閉じる").isFalse();

        evaluationWriter.clearUnverifiable(Feature.NF10, false);
        holder.reload();
        assertThat(switches.isEnabled(Feature.NF10)).as("回復で開く").isTrue();
    }

    /**
     * review rb-fe-a1 P1-1: 世代の行は no-op の upsert で最初から排他 lock を取る。二つ目の書き手は一つ目の commit まで排他 lock を
     * 待ち（performance_schema の待ちの辺で確かめる。sleep で順序を作らない）、共有 lock からの昇格が無いため deadlock しない。
     */
    @Test
    @org.junit.jupiter.api.Timeout(value = 120, unit = TimeUnit.SECONDS)
    void 世代の行のupsertは二つ目の書き手を排他lockで待たせdeadlockしない() throws Exception {
        String lockTenant = "fe-lock-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 11, 23, 10, 0);
        generationMapper.lockRow(lockTenant, now);
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicLong firstConnection = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicLong secondConnection = new java.util.concurrent.atomic.AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Long> first = pool.submit(() -> tx.execute(status -> {
                firstConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                generationMapper.lockRow(lockTenant, now);
                firstLocked.countDown();
                awaitQuietly(releaseFirst);
                long generation = generationMapper.selectForUpdate(lockTenant).getGeneration();
                generationMapper.increment(lockTenant, now);
                return generation;
            }));
            assertThat(firstLocked.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Long> second = pool.submit(() -> tx.execute(status -> {
                secondConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                generationMapper.lockRow(lockTenant, now);
                long generation = generationMapper.selectForUpdate(lockTenant).getGeneration();
                generationMapper.increment(lockTenant, now);
                return generation;
            }));

            List<com.ses.test.InnoDbRecordLockWaits.WaitEdge> edges = List.of();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (edges.isEmpty() && System.nanoTime() < deadline) {
                assertThat(second.isDone()).as("二つ目の書き手は一つ目の commit の前に終わらない").isFalse();
                edges = com.ses.test.InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, firstConnection.get(),
                        "t_feature_enablement_generation", null);
                if (edges.isEmpty()) {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                }
            }
            assertThat(edges).as("二つ目の書き手が一つ目の世代の行の lock を待つ").isNotEmpty();
            assertThat(edges).allSatisfy(edge -> {
                assertThat(edge.requesterConnectionId()).as("待つのは二つ目（接続 ID を引けない時は 0）")
                        .isIn(secondConnection.get(), 0L);
                assertThat(edge.requesterMode()).as("共有 lock ではなく排他 lock を待つ: %s", edge.describe())
                        .startsWith("X");
            });

            releaseFirst.countDown();
            assertThat(first.get(60, TimeUnit.SECONDS)).isZero();
            assertThat(second.get(60, TimeUnit.SECONDS)).as("二つ目は一つ目の commit の後の世代を読む").isEqualTo(1L);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
        assertThat(generationMapper.selectGeneration(lockTenant)).isEqualTo(2L);
    }

    // ---------------------------------------------------------------- helper

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            if (!latch.await(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("待ちの解除が来ません");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** 開いていれば閉じる（前の test の状態を持ち越さない）。 */
    private void ensureClosed(Feature feature, FeatureEnablementActor closer) {
        if ("OPEN".equals(fixture.state(feature))) {
            service.close(feature, fixture.stateVersion(feature), "MANUAL_VERIFICATION", null, closer);
        }
    }

    /** 開放単位を開く（前の test で開いていればそのまま）。 */
    private void ensureOpen(Feature feature, FeatureEnablementActor opener) {
        if ("OPEN".equals(fixture.state(feature))) {
            return;
        }
        FeatureEnablementOpening.open(previews, service, feature, opener);
    }

    private long openedEvents(Feature feature) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_event WHERE tenant_id = 'default' "
                + "AND subject_type = 'FEATURE' AND event_type = 'OPENED' AND subject_key = ?", Long.class, feature.name());
    }

    /** 全ての処理を同時に始め、結果か例外を順に返す。 */
    @SafeVarargs
    private static List<Object> race(Callable<Object>... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        return call.call();
                    } catch (Exception failure) {
                        return failure;
                    }
                }));
            }
            start.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    /** 評価の記録が、開いていないため何も書かなかった（{@code markUnverifiable} の null）。 */
    private static final String NOT_OPEN_ANY_MORE = "notOpenAnyMore";

    private static void assertNoLockFailure(List<Object> outcomes) {
        for (Object outcome : outcomes) {
            assertThat(outcome).isNotInstanceOf(DeadlockLoserDataAccessException.class)
                    .isNotInstanceOf(CannotAcquireLockException.class);
            if (outcome instanceof Exception failure) {
                assertThat(failure).as("想定する失敗は業務の 409 だけ").isInstanceOf(BusinessException.class);
                assertThat(((BusinessException) failure).getCode()).isEqualTo(409);
            }
        }
    }
}
