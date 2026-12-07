package com.ses.featureenablement.nf05;

import com.ses.config.feature.Feature;
import com.ses.config.integrationhub.IntegrationHubEnablementDecision;
import com.ses.config.integrationhub.IntegrationHubExternalApiProperties;
import com.ses.config.integrationhub.IntegrationHubStoredFingerprints;
import com.ses.config.integrationhub.Nf05EnablementFixtures;
import com.ses.entity.SystemConfig;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementDayStartHook;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationService;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationWriter;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.security.LegalEntityReadinessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-FE-C2b（review の P3-15・P3-9）: 動いている間に truststore の file が差し替わったことを、定期の評価が検出して自動で閉じるまでを通す
 * （実際の評価器 → registry → 定期の評価 → 自動閉鎖の書込み → 履歴）。動いている間に配備の設定の変化を検出できるのはこの経路だけ。読めない
 * だけでは閉じず、別の内容で開き直された後も動いている旧い process の評価は、共有の開放状態を変えない。行は試験の transaction の中で入れ、
 * rollback で消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Transactional
class IntegrationHubTruststoreDriftH2Test {

    @TempDir
    Path directory;

    @Autowired
    private FeatureEnablementProperties featureProperties;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementEvaluationWriter writer;
    @Autowired
    private FeatureEnablementNotifier notifier;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Clock clock;

    private FeatureEnablementH2Fixture fixture;
    private IntegrationHubExternalApiProperties properties;
    private MockEnvironment environment;
    private Path truststore;
    private FeatureEnablementOverlay overlay;
    private FeatureEnablementEvaluationService evaluation;

    @BeforeEach
    void setUp() {
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        truststore = Nf05EnablementFixtures.truststore(directory);
        properties = Nf05EnablementFixtures.properties(truststore);
        environment = Nf05EnablementFixtures.environment(truststore);
        SystemConfigMapper configs = mock(SystemConfigMapper.class);
        when(configs.selectById(IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY)).thenReturn(new SystemConfig(
                IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY,
                Nf05EnablementFixtures.barrier("ON", Nf05EnablementFixtures.BOUND_TENANT), "synthetic"));
        LegalEntityReadinessService readiness = mock(LegalEntityReadinessService.class);
        when(readiness.isReady()).thenReturn(true);
        IntegrationHubEnablementConditions conditions = new IntegrationHubEnablementConditions(properties, environment, configs,
                mock(AuditLogMapper.class), provider(readiness));
        overlay = new FeatureEnablementOverlay();
        ObjectProvider<FeatureEnablementDayStartHook> hooks = provider(null);
        when(hooks.orderedStream()).thenAnswer(invocation -> Stream.empty());
        // NF05 の固有の評価器だけの registry（鍵は別の試験が確かめる。ほかの開放単位の行は無い）
        evaluation = new FeatureEnablementEvaluationService(featureProperties, holder,
                new FeatureConditionRegistry(catalog, List.of(conditions)), catalog, overlay, service, writer,
                notifier, provider((SystemConfigService) null), hooks,
                FeatureEnablementTenant.fixed(FeatureEnablementH2Fixture.TENANT), clock);
        fixture.openDirectly(Feature.NF05_OUTBOUND, fixture.admin());
        fixture.configFingerprint(Feature.NF05_OUTBOUND, Nf05EnablementFixtures.fingerprint(Feature.NF05_OUTBOUND, properties,
                IntegrationHubEnablementDecision.readTruststore(truststore.toString())));
        holder.reload();
    }

    @AfterTransaction
    void restoreSharedState() {
        holder.reload();
    }

    @Test
    void 動いている間にtruststoreが差し替わると定期の評価が自動で閉じ履歴と理由が残る() throws Exception {
        evaluate();
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).as("開いた時と同じ内容なら開いたまま").isEqualTo("OPEN");

        Files.writeString(truststore, "replaced while running");
        evaluate();

        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF05_OUTBOUND)).isEqualTo("nf05.outbound.configFingerprint.mismatch");
        assertThat(fixture.countEvents("FEATURE", "AUTO_CLOSED")).isEqualTo(1);
        assertThat(fixture.countAudit("FEATURE_AUTO_CLOSED")).isEqualTo(1);
        assertThat(holder.get().unit(Feature.NF05_OUTBOUND).state().openLike()).isFalse();
    }

    @Test
    void 動いている間にtruststoreを読めないだけでは閉じず評価できない状態にし戻れば続ける() throws Exception {
        byte[] original = Files.readAllBytes(truststore);
        Files.delete(truststore);
        evaluate();
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("OPEN");
        assertThat(holder.get().unit(Feature.NF05_OUTBOUND).unverifiableSince()).isNotNull();
        Files.write(truststore, original);
        evaluate();
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("OPEN");
        assertThat(holder.get().unit(Feature.NF05_OUTBOUND).unverifiableSince()).isNull();
    }

    /** 旧い process の評価は、自分の旧い設定・読めない truststore で開放状態を閉じず、評価できない状態も書かず、消しもしない（P3-9）。 */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void 別の内容で開き直される前に起動した旧いprocessの評価は共有の開放状態を変えない(CapturedOutput output) throws Exception {
        String prefix = IntegrationHubStoredFingerprints.BOOT_PREFIX + "outbound";
        environment.setProperty(prefix + ".result", "OPENED");
        environment.setProperty(prefix + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT, "f".repeat(64));
        environment.setProperty(prefix + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT_FORMAT,
                "nf05-integration-hub-outbound-v2");
        properties.getExternalTransport().setBatchSize(16);
        evaluate();
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).as("自分の旧い設定で閉じない").isEqualTo("OPEN");
        // 全ての process がこの状態でも気付けるように、評価のたびに WARN を出す（c12b P3-3）
        assertThat(output.getAll().lines().filter(line -> line.contains("errorCode=FEATURE_JUDGED_ELSEWHERE"))).hasSize(1)
                .allSatisfy(line -> assertThat(line).contains("WARN").contains("feature=NF05_OUTBOUND"));
        Files.delete(truststore);
        evaluate();
        assertThat(holder.get().unit(Feature.NF05_OUTBOUND).unverifiableSince()).as("評価できない状態を書かない").isNull();
        jdbc.update("UPDATE t_feature_enablement_state SET unverifiable_since = TIMESTAMP '2026-11-23 10:00:00', "
                + "unverifiable_reason = 'nf05.outbound.truststore.unverifiable' WHERE tenant_id = 'default' "
                + "AND feature_key = 'NF05_OUTBOUND'");
        evaluate();
        assertThat(holder.get().unit(Feature.NF05_OUTBOUND).unverifiableSince())
                .as("他の process が書いた評価できない状態を消さない").isNotNull();
        assertThat(fixture.state(Feature.NF05_OUTBOUND)).isEqualTo("OPEN");
        assertThat(fixture.countEvents("FEATURE", "AUTO_CLOSED")).isZero();
        assertThat(overlay.contains(Feature.NF05_OUTBOUND)).isFalse();
    }

    private void evaluate() {
        evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
