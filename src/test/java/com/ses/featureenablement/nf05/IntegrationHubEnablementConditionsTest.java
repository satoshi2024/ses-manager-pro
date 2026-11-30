package com.ses.featureenablement.nf05;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.config.feature.Feature;
import com.ses.config.integrationhub.IntegrationHubEnablementDecision;
import com.ses.config.integrationhub.IntegrationHubExternalApiProperties;
import com.ses.config.integrationhub.Nf05EnablementFixtures;
import com.ses.entity.AuditLog;
import com.ses.entity.SystemConfig;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.service.security.LegalEntityReadinessService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FE-D05（feature-enablement-console design §9.4・§9.6、review rb-fe-d P2-3）: NF05 の固有の評価器の分岐。barrier の行を読めなければ
 * 評価できない類（{@code state=STATE_IO_ERROR}）、OFF の監査の照会は {@code reference_type='NF05'} を付ける（review P3-N8）、lock の
 * 中は最後に読んだ truststore、指紋は snapshot の開放状態から読む、法人の未解決（共用の結果）、inbound は barrier を
 * 読まない。
 */
class IntegrationHubEnablementConditionsTest {

    private static final Instant NOW = Instant.parse("2026-12-10T01:00:00Z");

    @TempDir
    Path directory;

    private SystemConfigMapper configs;
    private AuditLogMapper audits;
    private LegalEntityReadinessService readiness;
    private IntegrationHubExternalApiProperties properties;
    private MockEnvironment environment;
    private byte[] truststore;

    @BeforeEach
    void setUp() {
        configs = mock(SystemConfigMapper.class);
        audits = mock(AuditLogMapper.class);
        readiness = mock(LegalEntityReadinessService.class);
        when(readiness.isReady()).thenReturn(true);
        Path file = Nf05EnablementFixtures.truststore(directory);
        properties = Nf05EnablementFixtures.properties(file);
        environment = Nf05EnablementFixtures.environment(file);
        truststore = IntegrationHubEnablementDecision.readTruststore(file.toString());
        when(configs.selectById(IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY)).thenReturn(new SystemConfig(
                IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY,
                Nf05EnablementFixtures.barrier("OFF", Nf05EnablementFixtures.BOUND_TENANT), "synthetic"));
        when(audits.selectCount(any())).thenReturn(1L);
    }

    @Test
    void barrierの行を読めなければ評価できない類で不成立にしない() {
        when(configs.selectById(anyString())).thenThrow(new IllegalStateException("synthetic DB failure"));
        List<FeatureConditionCheck> checks = conditions().evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true));
        assertThat(codes(checks)).contains("state=STATE_IO_ERROR:UNVERIFIABLE")
                .noneMatch(code -> code.startsWith("barrier.tenantFingerprint") && code.endsWith("UNSATISFIED"));
    }

    @Test
    void OFFの監査の照会はNF05の参照の種類を付け開く遷移の目的だけで照会する() {
        IntegrationHubEnablementConditions conditions = conditions();
        conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC, true));
        verify(audits, never()).selectCount(any());

        List<FeatureConditionCheck> checks = conditions.evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.OPEN, true));
        @SuppressWarnings({"unchecked", "rawtypes"})
        ArgumentCaptor<Wrapper<AuditLog>> query = ArgumentCaptor.forClass((Class) Wrapper.class);
        verify(audits).selectCount(query.capture());
        QueryWrapper<AuditLog> wrapper = (QueryWrapper<AuditLog>) query.getValue();
        assertThat(wrapper.getSqlSegment()).contains("reference_type").contains("reference_id").contains("application_code");
        assertThat(wrapper.getParamNameValuePairs().values()).contains("NF05", 0L, "NF05_OUTBOUND_OFF");
        assertThat(codes(checks)).contains("barrier.offRecorded:SATISFIED");

        when(audits.selectCount(any())).thenThrow(new IllegalStateException("synthetic DB failure"));
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN,
                true)))).contains("barrier.offRecorded:UNVERIFIABLE");
    }

    @Test
    void lockの中は最後に読んだtruststoreを使い無ければ評価できない() throws Exception {
        IntegrationHubEnablementConditions fresh = conditions();
        assertThat(codes(fresh.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.CHANGE, false))))
                .contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE");

        IntegrationHubEnablementConditions conditions = conditions();
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true)))).contains("nf05.outbound.policy:SATISFIED");
        Files.delete(Path.of(properties.getExternalTransport().getTruststorePath()));
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.CHANGE,
                false)))).as("lock の中は file を読まず最後の内容で照合する").contains("nf05.outbound.policy:SATISFIED");
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC,
                true)))).as("外部への検査を許す評価は読み直す").contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE");
    }

    @Test
    void refreshRemoteはoutboundの時だけlockの前にtruststoreを読み直す() throws Exception {
        IntegrationHubEnablementConditions fresh = conditions();
        fresh.refreshRemote(Feature.NF05_INBOUND);
        assertThat(codes(fresh.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN, false))))
                .contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE");

        fresh.refreshRemote(Feature.NF05_OUTBOUND);
        assertThat(codes(fresh.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN, false))))
                .contains("nf05.outbound.policy:SATISFIED");

        Files.delete(Path.of(properties.getExternalTransport().getTruststorePath()));
        fresh.refreshRemote(Feature.NF05_OUTBOUND);
        assertThat(codes(fresh.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN, false))))
                .as("削除後の refreshRemote は以前の正常内容を残さず読取り失敗で上書きする")
                .contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE");
    }

    /** ENT-FE-C2: 開いた時に残した指紋は snapshot の開放状態から読み、定期の評価で配備の設定の変化を検出する。 */
    @Test
    void 残した指紋は開放状態から読み配備の設定が変われば不成立() {
        assertThat(codes(conditions().evaluate(Feature.NF05_INBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true)))).contains("nf05.inbound.policy:SATISFIED");
        FeatureEvaluationContext opened = context(FeatureEvaluationContext.Purpose.PERIODIC, true);
        FeatureEvaluationContext outboundOpened = context(FeatureEvaluationContext.Purpose.STARTUP, true);
        properties.getPublicApi().getApproval().getAllowedClientCidrs().add("198.51.100.0/24");
        properties.getExternalTransport().setBatchSize(16);
        assertThat(codes(conditions().evaluate(Feature.NF05_INBOUND, opened)))
                .contains("nf05.inbound.configFingerprint.mismatch:UNSATISFIED");
        assertThat(codes(conditions().evaluate(Feature.NF05_OUTBOUND, outboundOpened)))
                .contains("nf05.outbound.configFingerprint.mismatch:UNSATISFIED");

        FeatureEnablementSnapshot none = new FeatureEnablementSnapshot(1L, NOW, NOW, true, Map.of(), Map.of(), Map.of(),
                Map.of());
        assertThat(codes(conditions().evaluate(Feature.NF05_INBOUND, new FeatureEvaluationContext(
                Nf05EnablementFixtures.TENANT, Nf05EnablementFixtures.TODAY, Clock.fixed(NOW, ZoneId.of("Asia/Tokyo")), none,
                FeatureEvaluationContext.Purpose.CHANGE, Set.of(), true))))
                .contains("nf05.inbound.configFingerprint.missing:UNSATISFIED");
    }

    /**
     * 開く操作が残す指紋と確認画面の内容は、条件と同じ1回の読取り（lock の前に読んだ truststore）から作る。読んでいなければ指紋も内容も無く、
     * 開けない（ENT-FE-C2・C2b の P3-1・2）。
     */
    @Test
    void 指紋と確認画面の内容はlockの前に読んだ同じtruststoreから作る() throws Exception {
        IntegrationHubEnablementConditions conditions = conditions();
        FeatureEvaluationContext locked = context(FeatureEvaluationContext.Purpose.OPEN, false);
        assertThat(conditions.evaluateOpening(Feature.NF05_OUTBOUND, locked).configuration()).as("まだ読んでいない").isNull();
        assertThat(conditions.evaluateOpening(Feature.NF05_INBOUND, locked).configuration().fingerprint())
                .isEqualTo(Nf05EnablementFixtures.fingerprint(Feature.NF05_INBOUND, properties, null));

        conditions.refreshRemote(Feature.NF05_OUTBOUND);
        Files.writeString(Path.of(properties.getExternalTransport().getTruststorePath()), "replaced after refresh");
        com.ses.featureenablement.condition.FeatureConfiguration reviewed =
                conditions.evaluateOpening(Feature.NF05_OUTBOUND, locked).configuration();
        assertThat(reviewed.fingerprint()).as("file を読み直さない")
                .isEqualTo(Nf05EnablementFixtures.fingerprint(Feature.NF05_OUTBOUND, properties, truststore));
        assertThat(reviewed.items()).extracting(com.ses.featureenablement.condition.FeatureConfigurationItem::key)
                .contains("destinations", "certificateDigest", "batchSize");
        assertThat(digest(reviewed)).isEqualTo(sha256(truststore));
        assertThat(reviewed.items().toString()).as("秘密と path を出さない")
                .doesNotContain(properties.getExternalTransport().getTruststorePath()).doesNotContain(
                        properties.getExternalTransport().getTruststorePassword()).doesNotContain(Nf05EnablementFixtures.PUBLIC_ID_KEY);
        conditions.refreshRemote(Feature.NF05_OUTBOUND);
        assertThat(conditions.evaluateOpening(Feature.NF05_OUTBOUND, locked).configuration().fingerprint().value())
                .isNotEqualTo(reviewed.fingerprint().value());
    }

    /**
     * 外部への検査を許す評価が、条件・内容・指紋の間で truststore を読み直さないこと。barrier の照会（条件の評価の途中）で file を差し替えても、
     * 見せる要約と残す指紋は同じ内容から作る（別々に読むと、見せた内容 A と残す指紋 B が食い違う）。
     */
    @Test
    void 評価の途中でtruststoreが差し替わっても見せる内容と残す指紋は同じ1回の読取りから作る() {
        when(configs.selectById(IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY)).thenAnswer(invocation -> {
            Files.writeString(Path.of(properties.getExternalTransport().getTruststorePath()), "replaced during evaluation");
            return new SystemConfig(IntegrationHubEnablementDecision.BARRIER_CONFIG_KEY,
                    Nf05EnablementFixtures.barrier("OFF", Nf05EnablementFixtures.BOUND_TENANT), "synthetic");
        });
        com.ses.featureenablement.condition.FeatureConfiguration reviewed = conditions().evaluateOpening(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.OPEN, true)).configuration();
        assertThat(reviewed.fingerprint())
                .isEqualTo(Nf05EnablementFixtures.fingerprint(Feature.NF05_OUTBOUND, properties, truststore));
        assertThat(digest(reviewed)).isEqualTo(sha256(truststore));

        // registry は1回の評価の結果（条件・内容・指紋）を1つの FeatureEvaluation で返す
        com.ses.featureenablement.condition.FeatureEvaluation evaluation =
                new com.ses.featureenablement.condition.FeatureConditionRegistry(
                        com.ses.featureenablement.catalog.FeatureEnablementCatalog.standard(), List.of(conditions()))
                        .evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN, true));
        assertThat(digest(evaluation.configuration())).isEqualTo(sha256("replaced during evaluation".getBytes(
                java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(evaluation.configFingerprint()).isEqualTo(evaluation.configuration().fingerprint());
        assertThat(codes(evaluation.checks())).noneMatch(code -> code.startsWith("configuration."));
    }

    /** 確認の内容を作れなければ、開く操作の評価に「接続の内容」の条件の不成立を足す（空の内容を確かめて開かせない。P3-2）。 */
    @Test
    void 確認の内容を作れなければ開く評価は不成立で継続の評価には足さない() throws Exception {
        com.ses.featureenablement.condition.FeatureConditionRegistry registry =
                new com.ses.featureenablement.condition.FeatureConditionRegistry(
                        com.ses.featureenablement.catalog.FeatureEnablementCatalog.standard(), List.of(conditions()));
        Files.delete(Path.of(properties.getExternalTransport().getTruststorePath()));
        com.ses.featureenablement.condition.FeatureEvaluation opening = registry.evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.OPEN, true));
        assertThat(opening.configuration()).isNull();
        assertThat(codes(opening.checks())).contains("configuration.unavailable:UNSATISFIED",
                "nf05.outbound.truststore.unverifiable:UNVERIFIABLE");
        assertThat(opening.openingAllowed()).isFalse();
        com.ses.featureenablement.condition.FeatureEvaluation periodic = registry.evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true));
        assertThat(codes(periodic.checks())).noneMatch(code -> code.startsWith("configuration."));
        assertThat(periodic.closingUnsatisfied()).as("読めないだけでは閉じない").isEmpty();
    }

    /**
     * ENT-FE-C2b（P3-9）: 起動の後に別の内容で開き直された旧い process は、開いている間の評価で接続の条件を判定しない（自分の旧い設定で共有の
     * 開放状態を閉じない）。起動の時の指紋と同じなら従来どおり判定し、開く操作の評価は自分の設定で判定する。
     */
    @Test
    void 起動の後に別の内容で開き直された旧いprocessは接続の条件を判定しない() {
        FeatureEvaluationContext reopened = context(FeatureEvaluationContext.Purpose.PERIODIC, true);
        properties.getExternalTransport().setBatchSize(16);
        IntegrationHubEnablementConditions conditions = conditions();
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, reopened))).as("起動の時に開いていない process は判定する")
                .contains("nf05.outbound.configFingerprint.mismatch:UNSATISFIED");
        assertThat(conditions.judgedElsewhere(Feature.NF05_OUTBOUND, reopened)).isFalse();

        // 起動の時は別の内容（今の自分の設定）で開いていた
        boot(Nf05EnablementFixtures.fingerprint(Feature.NF05_OUTBOUND, properties, truststore));
        assertThat(conditions.judgedElsewhere(Feature.NF05_OUTBOUND, reopened)).isTrue();
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, reopened)))
                .containsExactly("nf05.boot.otherOpening:NOT_APPLICABLE", "legalEntity.resolved:SATISFIED");
        assertThat(conditions.judgedElsewhere(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.OPEN, true)))
                .as("開く操作は自分の設定で判定する").isFalse();
        assertThat(conditions.judgedElsewhere(Feature.NF05_INBOUND, reopened)).as("方向ごとに判定する").isFalse();

        // 起動の時の指紋が今の開放状態と同じ process は、file の差替え等の変化を従来どおり検出する
        FeatureEnablementSnapshot.UnitView unit = reopened.snapshot().unit(Feature.NF05_OUTBOUND);
        boot(new com.ses.featureenablement.condition.FeatureConfigFingerprint(unit.configFingerprintFormat(),
                unit.configFingerprint()));
        assertThat(conditions.judgedElsewhere(Feature.NF05_OUTBOUND, reopened)).isFalse();
        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, reopened)))
                .contains("nf05.outbound.configFingerprint.mismatch:UNSATISFIED");
    }

    private void boot(com.ses.featureenablement.condition.FeatureConfigFingerprint fingerprint) {
        String prefix = com.ses.config.integrationhub.IntegrationHubStoredFingerprints.BOOT_PREFIX + "outbound";
        environment.setProperty(prefix + ".result", "OPENED");
        environment.setProperty(prefix + ".config-fingerprint", fingerprint.value());
        environment.setProperty(prefix + ".config-fingerprint-format", fingerprint.format());
    }

    private static String digest(com.ses.featureenablement.condition.FeatureConfiguration configuration) {
        return configuration.items().stream().filter(item -> item.key().equals("certificateDigest"))
                .flatMap(item -> item.values().stream()).findFirst().orElse(null);
    }

    private static String sha256(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void 法人の未解決と判定できない状態を分け結果を両方向で共用しinboundはbarrierを読まない() {
        IntegrationHubEnablementConditions conditions = conditions();
        assertThat(codes(conditions.evaluate(Feature.NF05_INBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC,
                true)))).contains("legalEntity.resolved:SATISFIED").noneMatch(code -> code.startsWith("barrier."));
        verify(configs, never()).selectById(anyString());
        conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC, true));
        verify(readiness, times(1)).isReady();

        when(readiness.isReady()).thenReturn(false);
        assertThat(codes(conditions().evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true)))).contains("legalEntity.unresolved:UNSATISFIED");
        when(readiness.isReady()).thenThrow(new IllegalStateException("synthetic DB failure"));
        assertThat(codes(conditions().evaluate(Feature.NF05_OUTBOUND,
                context(FeatureEvaluationContext.Purpose.PERIODIC, true)))).contains("legalEntity.unverifiable:UNVERIFIABLE");
    }

    @Test
    void 法人の未解決を判定できなかった結果は持たず同じ実例の次の評価で照会し直す() {
        // review rb-fe-d P3-N3: 同じ実例・同じ時刻（共用の秒数の中）で、判定できなかった結果を共用しない
        when(readiness.isReady()).thenThrow(new IllegalStateException("synthetic DB failure")).thenReturn(true);
        IntegrationHubEnablementConditions conditions = conditions();

        assertThat(codes(conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC,
                true)))).contains("legalEntity.unverifiable:UNVERIFIABLE");
        assertThat(codes(conditions.evaluate(Feature.NF05_INBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC,
                true)))).contains("legalEntity.resolved:SATISFIED");
        verify(readiness, times(2)).isReady();

        conditions.evaluate(Feature.NF05_OUTBOUND, context(FeatureEvaluationContext.Purpose.PERIODIC, true));
        verify(readiness, times(2)).isReady();
    }

    private IntegrationHubEnablementConditions conditions() {
        return new IntegrationHubEnablementConditions(properties, environment, configs, audits,
                provider(readiness));
    }

    private FeatureEvaluationContext context(FeatureEvaluationContext.Purpose purpose, boolean remoteChecksAllowed) {
        FeatureEnablementSnapshot snapshot = new FeatureEnablementSnapshot(1L, NOW, NOW, true,
                Map.of(Feature.NF05_INBOUND, unit(Nf05EnablementFixtures.fingerprint(Feature.NF05_INBOUND, properties, null)),
                        Feature.NF05_OUTBOUND, unit(Nf05EnablementFixtures.fingerprint(Feature.NF05_OUTBOUND, properties,
                                truststore))), Map.of(), Map.of(), Map.of());
        return new FeatureEvaluationContext(Nf05EnablementFixtures.TENANT, Nf05EnablementFixtures.TODAY,
                Clock.fixed(NOW, ZoneId.of("Asia/Tokyo")), snapshot, purpose, Set.of(), remoteChecksAllowed);
    }

    private static FeatureEnablementSnapshot.UnitView unit(
            com.ses.featureenablement.condition.FeatureConfigFingerprint fingerprint) {
        return new FeatureEnablementSnapshot.UnitView(com.ses.featureenablement.state.EnablementState.OPEN, 1,
                java.time.LocalDate.MAX, null, null, fingerprint.format(), fingerprint.value());
    }

    private static List<String> codes(List<FeatureConditionCheck> checks) {
        return checks.stream().map(check -> check.code() + ":" + check.status()).toList();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
