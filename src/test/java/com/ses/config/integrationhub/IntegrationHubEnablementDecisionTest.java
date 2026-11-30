package com.ses.config.integrationhub;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-D01（feature-enablement-console design §9.1 の 0・§9.4・§9.5）: NF05 の開閉の純粋な関数。boot resolver と評価器が同じ関数を使う
 * （写しを持たない）。{@code OPEN} は barrier の行の指紋だけ、{@code OPEN_PENDING_RESTART} は OFF の記録も要る（review P1-1）。
 */
class IntegrationHubEnablementDecisionTest {

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();

    @TempDir
    Path directory;

    @Test
    void OPENは指紋だけを見てONとQUARANTININGの行でも開きpurgeを開く() {
        for (String phase : List.of("ON", "QUARANTINING", "OFF")) {
            IntegrationHubEnablementDecision.Decision decision = IntegrationHubEnablementDecision.decide(
                    Nf05EnablementFixtures.inputs(directory, "OPEN", "OPEN", phase, null), catalog);
            assertThat(decision.inbound().propertyValue()).as(phase).isEqualTo("OPENED");
            assertThat(decision.outbound().propertyValue()).as("既に開いた outbound の再起動で OFF を要求しない " + phase)
                    .isEqualTo("OPENED");
            assertThat(decision.purgeEnabled()).as("一度でも開いた").isTrue();
        }
    }

    @Test
    void OPEN_PENDING_RESTARTはOFFの行とOFFの監査を要する() {
        assertThat(outbound("OPEN_PENDING_RESTART", "OFF", true)).isEqualTo("OPENED");
        assertThat(outbound("OPEN_PENDING_RESTART", "ON", true)).isEqualTo("CLOSED:barrier.offRecorded");
        assertThat(outbound("OPEN_PENDING_RESTART", "QUARANTINING", true)).isEqualTo("CLOSED:barrier.offRecorded");
        assertThat(outbound("OPEN_PENDING_RESTART", "OFF", false)).isEqualTo("CLOSED:barrier.offRecorded");
        assertThat(outbound("OPEN_PENDING_RESTART", "OFF", null)).as("監査を読めなければこの起動だけ閉（review rb-fe-d P3-3）")
                .isEqualTo("UNVERIFIABLE:barrier.offRecorded");
    }

    @Test
    void 指紋の不一致と行なしと形式外は閉じる() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, null, "OPEN", "ON", null);
        IntegrationHubEnablementDecision.BootInputs other = withBarrier(base,
                new IntegrationHubEnablementDecision.BarrierRead(true, Nf05EnablementFixtures.barrier("ON", "tenant-b")));
        assertThat(IntegrationHubEnablementDecision.decide(other, catalog).outbound().propertyValue())
                .isEqualTo("CLOSED:barrier.tenantFingerprint.mismatch");
        assertThat(IntegrationHubEnablementDecision.decide(withBarrier(base,
                new IntegrationHubEnablementDecision.BarrierRead(true, null)), catalog).outbound().propertyValue())
                .isEqualTo("CLOSED:barrier.tenantFingerprint.missing");
        assertThat(IntegrationHubEnablementDecision.decide(withBarrier(base,
                new IntegrationHubEnablementDecision.BarrierRead(true, "v1|ON|x|y")), catalog).outbound().propertyValue())
                .isEqualTo("CLOSED:barrier.tenantFingerprint.invalid");
        assertThat(IntegrationHubEnablementDecision.decide(base, catalog).inbound().propertyValue())
                .as("行の無い方向は閉").isEqualTo("CLOSED:state.NONE");
    }

    @Test
    void 総スイッチと開いていない状態は閉じ署名を要しない() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, "OPEN", "AUTO_CLOSED",
                "ON", null);
        assertThat(IntegrationHubEnablementDecision.decide(base, catalog).outbound().propertyValue())
                .isEqualTo("CLOSED:state.AUTO_CLOSED");
        assertThat(IntegrationHubEnablementDecision.decide(Nf05EnablementFixtures.with(base, base.inbound(), base.outbound(),
                false, false), catalog).inbound().propertyValue()).isEqualTo("CLOSED:MASTER_SWITCH_CLOSED");
        assertThat(IntegrationHubEnablementDecision.checks(Feature.NF05_INBOUND, base,
                FeatureEvaluationContext.Purpose.STARTUP, catalog)).noneMatch(check -> check.code().startsWith("signoff."));
    }

    /** ENT-FE-C2: 開いた後に接続の内容を変えて再起動すると閉じる（CIDR・proxy・provider・送信先・truststore・送信量・tenant）。 */
    @Test
    void 開いた後に配備の設定が変われば再起動で閉じ変わらなければ開いたまま() throws Exception {
        for (String state : List.of("OPEN", "OPEN_PENDING_RESTART")) {
            assertThat(decide(state, properties -> { })).as(state).isEqualTo("OPENED/OPENED");
            for (java.util.function.Consumer<IntegrationHubExternalApiProperties> change
                    : List.<java.util.function.Consumer<IntegrationHubExternalApiProperties>>of(
                    properties -> properties.getPublicApi().getApproval().getAllowedClientCidrs().add("198.51.100.0/24"),
                    properties -> properties.getSecurity().getTrustedProxies().set(0, "10.0.1.0/24"),
                    properties -> properties.getProvider().getApprovedInboundProviders().add("provider-z"),
                    properties -> properties.getPublicApi().setUnauthenticatedAuditMaxPerMinute(59))) {
                assertThat(decide(state, change)).as(state)
                        .isEqualTo("CLOSED:nf05.inbound.configFingerprint.mismatch/OPENED");
            }
            for (java.util.function.Consumer<IntegrationHubExternalApiProperties> change
                    : List.<java.util.function.Consumer<IntegrationHubExternalApiProperties>>of(
                    properties -> properties.getExternalTransport().getApproval().getAllowedDestinations()
                            .add("new.partner-b.example:443"),
                    properties -> properties.getExternalTransport().setBatchSize(16),
                    properties -> properties.getExternalTransport().setFixedDelayMs(5_000L),
                    properties -> properties.getExternalTransport().setTruststoreType("JKS"))) {
                assertThat(decide(state, change)).as(state)
                        .isEqualTo("OPENED/CLOSED:nf05.outbound.configFingerprint.mismatch");
            }
        }
        // truststore の中身だけの差替え（path と他の設定は同じ）
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, null, "OPEN", "ON", null);
        assertThat(IntegrationHubEnablementDecision.decide(withTruststore(base,
                new IntegrationHubEnablementDecision.TruststoreRead(true, "replaced".getBytes(
                        java.nio.charset.StandardCharsets.US_ASCII))), catalog).outbound().propertyValue())
                .isEqualTo("CLOSED:nf05.outbound.configFingerprint.mismatch");
    }

    @Test
    void 残した指紋が無いか版が違えば閉じ鍵の欠落も閉じる() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, "OPEN", "OPEN", "ON", null);
        IntegrationHubEnablementDecision.DirectionState none = Nf05EnablementFixtures.direction("OPEN", 3, null);
        IntegrationHubEnablementDecision.Decision missing = IntegrationHubEnablementDecision.decide(
                Nf05EnablementFixtures.with(base, none, none, true, false), catalog);
        assertThat(missing.inbound().propertyValue()).isEqualTo("CLOSED:nf05.inbound.configFingerprint.missing");
        assertThat(missing.outbound().propertyValue()).isEqualTo("CLOSED:nf05.outbound.configFingerprint.missing");

        IntegrationHubEnablementDecision.DirectionState older = new IntegrationHubEnablementDecision.DirectionState("OPEN", 3,
                true, "nf05-integration-hub-inbound-v1", base.inbound().fingerprint());
        assertThat(IntegrationHubEnablementDecision.decide(Nf05EnablementFixtures.with(base, older, base.outbound(), true,
                false), catalog).inbound().propertyValue()).as("版の違う行は照合できない")
                .isEqualTo("CLOSED:nf05.inbound.configFingerprint.mismatch");
        IntegrationHubEnablementDecision.DirectionState swapped = new IntegrationHubEnablementDecision.DirectionState("OPEN",
                3, true, base.outbound().fingerprintFormat(), base.outbound().fingerprint());
        assertThat(IntegrationHubEnablementDecision.decide(Nf05EnablementFixtures.with(base, swapped, base.outbound(), true,
                false), catalog).inbound().propertyValue()).as("もう一方の方向の指紋では開かない")
                .isEqualTo("CLOSED:nf05.inbound.configFingerprint.mismatch");

        IntegrationHubEnablementDecision.BootInputs fresh = Nf05EnablementFixtures.inputs(directory, "OPEN", null, "ON", null);
        ((org.springframework.mock.env.MockEnvironment) fresh.environment())
                .setProperty("integration.hub.crypto.credential-hash-pepper", "");
        assertThat(IntegrationHubEnablementDecision.decide(fresh, catalog).inbound().propertyValue())
                .isEqualTo("CLOSED:secret.INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER.missing");
    }

    /** 開く操作は残した値がまだ無いため照合せず、画面の再評価は開いている時だけ照合する。 */
    @Test
    void 指紋の照合は開く操作と閉じている開放単位の画面の再評価では行わない() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, "MANUALLY_CLOSED", null,
                "OFF", true);
        IntegrationHubEnablementDecision.BootInputs none = Nf05EnablementFixtures.with(base,
                Nf05EnablementFixtures.direction("MANUALLY_CLOSED", 3, null),
                Nf05EnablementFixtures.direction("CLOSED", -1, null), true, false);
        for (Feature feature : List.of(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND)) {
            String policy = feature == Feature.NF05_INBOUND ? "nf05.inbound" : "nf05.outbound";
            for (FeatureEvaluationContext.Purpose purpose : FeatureEvaluationContext.Purpose.values()) {
                List<String> codes = codes(feature, none, purpose);
                if (purpose == FeatureEvaluationContext.Purpose.OPEN || purpose == FeatureEvaluationContext.Purpose.DISPLAY) {
                    assertThat(codes).as(purpose.name()).contains(policy + ".policy:SATISFIED");
                } else {
                    assertThat(codes).as(purpose.name()).contains(policy + ".configFingerprint.missing:UNSATISFIED");
                }
            }
        }
        IntegrationHubEnablementDecision.BootInputs open = Nf05EnablementFixtures.with(base,
                Nf05EnablementFixtures.direction("OPEN", 3, null), base.outbound(), true, false);
        assertThat(codes(Feature.NF05_INBOUND, open, FeatureEvaluationContext.Purpose.DISPLAY))
                .as("開いている時の画面の再評価は照合する").contains("nf05.inbound.configFingerprint.missing:UNSATISFIED");
    }

    /** truststore を読めない時は、開く操作でも照合の時でも評価できない類（不成立にしない。指紋の欠落だけは不成立）。 */
    @Test
    void truststoreを読めない時は評価できない類で指紋の欠落は不成立() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, null, "OPEN", "ON", null);
        IntegrationHubEnablementDecision.BootInputs unreadable = withTruststore(base,
                IntegrationHubEnablementDecision.TruststoreRead.notAttempted());
        for (FeatureEvaluationContext.Purpose purpose : FeatureEvaluationContext.Purpose.values()) {
            assertThat(codes(Feature.NF05_OUTBOUND, unreadable, purpose)).as(purpose.name())
                    .contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE")
                    .noneMatch(code -> code.startsWith("nf05.outbound.configFingerprint"));
        }
        IntegrationHubEnablementDecision.BootInputs missing = Nf05EnablementFixtures.with(unreadable, unreadable.inbound(),
                Nf05EnablementFixtures.direction("OPEN", 4, null), true, false);
        assertThat(codes(Feature.NF05_OUTBOUND, missing, FeatureEvaluationContext.Purpose.PERIODIC))
                .contains("nf05.outbound.configFingerprint.missing:UNSATISFIED");
    }

    @Test
    void purgeのpropertyは一度でも開いたか対象の表に行があれば開く() {
        IntegrationHubEnablementDecision.BootInputs never = new IntegrationHubEnablementDecision.BootInputs("default",
                Nf05EnablementFixtures.TODAY, true, Nf05EnablementFixtures.direction(null, 2,
                null), null, null, null, false, new IntegrationHubExternalApiProperties(), null, null);
        assertThat(IntegrationHubEnablementDecision.purgeEnabled(never)).isFalse();
        IntegrationHubEnablementDecision.BootInputs closedAfterOpen = new IntegrationHubEnablementDecision.BootInputs(
                "default", Nf05EnablementFixtures.TODAY, true, Nf05EnablementFixtures.direction(
                "AUTO_CLOSED", 2, null), null, null, null, false, new IntegrationHubExternalApiProperties(), null, null);
        assertThat(IntegrationHubEnablementDecision.purgeEnabled(closedAfterOpen)).as("AUTO_CLOSED の後も開く").isTrue();
        IntegrationHubEnablementDecision.BootInputs rows = new IntegrationHubEnablementDecision.BootInputs("default",
                Nf05EnablementFixtures.TODAY, true, null, null, null, null, true,
                new IntegrationHubExternalApiProperties(), null, null);
        assertThat(IntegrationHubEnablementDecision.purgeEnabled(rows)).isTrue();
    }

    @Test
    void 開放の遷移の前提は判定する目的だけに含め読めない状態は評価できない類にする() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, null, "OPEN", "ON", true);
        assertThat(codes(Feature.NF05_OUTBOUND, base, FeatureEvaluationContext.Purpose.PERIODIC))
                .noneMatch(code -> code.startsWith(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF));
        assertThat(codes(Feature.NF05_OUTBOUND, base, FeatureEvaluationContext.Purpose.OPEN))
                .contains("barrier.offRecorded:UNSATISFIED");

        IntegrationHubEnablementDecision.BootInputs unreadable = withBarrier(base,
                IntegrationHubEnablementDecision.BarrierRead.unreadable());
        assertThat(codes(Feature.NF05_OUTBOUND, unreadable, FeatureEvaluationContext.Purpose.PERIODIC))
                .contains("state=STATE_IO_ERROR:UNVERIFIABLE");
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(IntegrationHubEnablementDecision.CODE_STATE_IO_ERROR)).isTrue();

        IntegrationHubEnablementDecision.BootInputs noTruststore = withTruststore(base,
                IntegrationHubEnablementDecision.TruststoreRead.notAttempted());
        assertThat(codes(Feature.NF05_OUTBOUND, noTruststore, FeatureEvaluationContext.Purpose.CHANGE))
                .contains("nf05.outbound.truststore.unverifiable:UNVERIFIABLE");
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(IntegrationHubEnablementDecision.CODE_TRUSTSTORE_UNVERIFIABLE))
                .isTrue();
        assertThat(codes(Feature.NF05_INBOUND, base, FeatureEvaluationContext.Purpose.OPEN))
                .as("inbound は barrier を見ない").noneMatch(code -> code.startsWith("barrier."))
                .contains("nf05.inbound.policy:SATISFIED");
    }

    /**
     * review rb-fe-d P3-3: 起動の時に評価できない条件だけ（truststore の file の一時の読取りの失敗等）なら、状態を変えずにこの起動だけ閉
     * （{@code UNVERIFIABLE:<code>}）。成り立たない条件があれば従来どおり {@code CLOSED:<code>}。
     */
    @Test
    void 起動の時に評価できない条件だけならこの起動だけ閉で成り立たない条件があれば閉() {
        IntegrationHubEnablementDecision.BootInputs base = Nf05EnablementFixtures.inputs(directory, null, "OPEN", "ON", null);
        IntegrationHubEnablementDecision.BootInputs unreadable = withTruststore(base,
                new IntegrationHubEnablementDecision.TruststoreRead(true, null));
        IntegrationHubEnablementDecision.Result result = IntegrationHubEnablementDecision.decide(unreadable, catalog).outbound();
        assertThat(result.open()).isFalse();
        assertThat(result.unverifiable()).isTrue();
        assertThat(result.propertyValue()).isEqualTo("UNVERIFIABLE:nf05.outbound.truststore.unverifiable");

        IntegrationHubEnablementDecision.BootInputs mismatch = withBarrier(unreadable,
                new IntegrationHubEnablementDecision.BarrierRead(true, Nf05EnablementFixtures.barrier("ON", "tenant-b")));
        assertThat(IntegrationHubEnablementDecision.decide(mismatch, catalog).outbound().propertyValue())
                .as("成り立たない条件があれば閉").isEqualTo("CLOSED:barrier.tenantFingerprint.mismatch");
    }

    private String outbound(String state, String phase, Boolean offAudit) {
        return IntegrationHubEnablementDecision.decide(Nf05EnablementFixtures.inputs(directory, null, state, phase, offAudit),
                catalog).outbound().propertyValue();
    }

    private static List<String> codes(Feature feature, IntegrationHubEnablementDecision.BootInputs inputs,
                                      FeatureEvaluationContext.Purpose purpose) {
        List<FeatureConditionCheck> checks = IntegrationHubEnablementDecision.specificChecks(feature, inputs, purpose);
        return Nf05EnablementFixtures.codes(checks);
    }

    private static IntegrationHubEnablementDecision.BootInputs withBarrier(IntegrationHubEnablementDecision.BootInputs base,
                                                                           IntegrationHubEnablementDecision.BarrierRead barrier) {
        return new IntegrationHubEnablementDecision.BootInputs(base.tenantId(), base.today(), base.masterAllowed(),
                base.inbound(), base.outbound(), barrier, base.offAuditRecorded(), false, base.properties(),
                base.environment(), base.truststore());
    }

    private static IntegrationHubEnablementDecision.BootInputs withTruststore(
            IntegrationHubEnablementDecision.BootInputs base, IntegrationHubEnablementDecision.TruststoreRead truststore) {
        return new IntegrationHubEnablementDecision.BootInputs(base.tenantId(), base.today(), base.masterAllowed(),
                base.inbound(), base.outbound(), base.barrier(), base.offAuditRecorded(), false, base.properties(),
                base.environment(), truststore);
    }

    /** 全ての条件が成り立つ入力の配備の設定だけを変えて判定する（inbound/outbound）。 */
    private String decide(String state, java.util.function.Consumer<IntegrationHubExternalApiProperties> change) {
        IntegrationHubEnablementDecision.BootInputs inputs = Nf05EnablementFixtures.inputs(directory, state, state, "OFF", true);
        change.accept(inputs.properties());
        IntegrationHubEnablementDecision.Decision decision = IntegrationHubEnablementDecision.decide(inputs, catalog);
        return decision.inbound().propertyValue() + "/" + decision.outbound().propertyValue();
    }
}
