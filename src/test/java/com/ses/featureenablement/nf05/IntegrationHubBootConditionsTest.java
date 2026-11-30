package com.ses.featureenablement.nf05;

import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureRuntimeCondition;
import com.ses.config.integrationhub.IntegrationHubExternalApiProperties;
import com.ses.config.integrationhub.IntegrationHubStoredFingerprints;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-FE-C2b（P3-9・P3-10）: NF05 の起動時の値の条件。起動の後に別の接続の内容で開き直されたら、起動の時の指紋と違うため<b>この process だけ</b>を
 * 閉じる（開放状態と他の process は変えない）。閉じている理由は、起動の後の開き直し・起動の時の評価できない状態・安全網を分ける。
 */
class IntegrationHubBootConditionsTest {

    private static final Instant NOW = Instant.parse("2026-12-10T01:00:00Z");
    private static final String FORMAT = "nf05-integration-hub-outbound-v2";
    private static final String BOOTED = "a".repeat(64);
    private static final String REOPENED = "b".repeat(64);

    private final MockEnvironment environment = new MockEnvironment();
    private final IntegrationHubExternalApiProperties properties = new IntegrationHubExternalApiProperties();
    private final FeatureEnablementSnapshotHolder holder = mock(FeatureEnablementSnapshotHolder.class);
    private FeatureRuntimeCondition outbound;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties.getPublicApi().setEnabled(true);
        properties.getExternalTransport().setEnabled(true);
        ObjectProvider<FeatureEnablementSnapshotHolder> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(holder);
        outbound = new IntegrationHubBootConditions().integrationHubOutboundBootCondition(properties, environment, provider);
        boot("OPENED");
        snapshot(1L, EnablementState.OPEN, FORMAT, BOOTED);
    }

    @Test
    void 起動の時の指紋と同じ開放状態の間は開き別の内容で開き直されたらこのprocessだけを閉じる() {
        assertThat(outbound.feature()).isEqualTo(Feature.NF05_OUTBOUND);
        assertThat(outbound.satisfied()).isTrue();
        assertThat(outbound.unsatisfiedReason()).isEmpty();

        // 別の内容で開き直された（再起動待ち・他の process が反映した後のどちらでも）
        for (EnablementState state : new EnablementState[]{EnablementState.OPEN_PENDING_RESTART, EnablementState.OPEN}) {
            snapshot(2L, state, FORMAT, REOPENED);
            assertThat(outbound.satisfied()).as(state.name()).isFalse();
            assertThat(outbound.unsatisfiedReason()).contains("nf05.boot.superseded");
        }
        snapshot(3L, EnablementState.OPEN, "nf05-integration-hub-outbound-v3", BOOTED);
        assertThat(outbound.satisfied()).as("正規形の版が違う行も別の内容").isFalse();
        snapshot(4L, EnablementState.OPEN, null, null);
        assertThat(outbound.satisfied()).as("指紋の無い行も別の内容（fail-closed）").isFalse();
        snapshot(5L, EnablementState.OPEN, FORMAT, BOOTED);
        assertThat(outbound.satisfied()).isTrue();
    }

    @Test
    void 閉じた開放状態と読めていないsnapshotと起動の時に開いていないprocessは指紋で判定しない() {
        snapshot(1L, EnablementState.AUTO_CLOSED, FORMAT, REOPENED);
        assertThat(outbound.satisfied()).as("閉じているかは開放状態の判定が決める").isTrue();
        snapshot(-1L, EnablementState.OPEN, FORMAT, REOPENED);
        assertThat(outbound.satisfied()).as("読めていない間は別の規則（一時の閉鎖）").isTrue();
        snapshot(2L, EnablementState.OPEN, FORMAT, REOPENED);
        when(holder.get()).thenReturn(null);
        assertThat(outbound.satisfied()).isTrue();

        // property の源（起動の前の読取りの結果が無い）と、起動の時に開いていない process
        snapshot(3L, EnablementState.OPEN, FORMAT, REOPENED);
        boot("CLOSED:state.NONE");
        assertThat(outbound.satisfied()).isTrue();
        properties.getExternalTransport().setEnabled(false);
        assertThat(outbound.satisfied()).isFalse();
        assertThat(outbound.unsatisfiedReason()).contains("nf05.boot.closed");
    }

    @Test
    void 起動の境界の検査でtruststoreを読めない時は評価できない理由でほかの違反は安全網の理由になる() {
        properties.getExternalTransport().setEnabled(false);
        ReflectionTestUtils.setField(properties, "outboundBootClosure", "nf05.outbound.truststore.unreadable");
        assertThat(outbound.unsatisfiedReason()).contains("nf05.boot.unverifiable");
        ReflectionTestUtils.setField(properties, "outboundBootClosure", "nf05.outbound.configFingerprint.mismatch");
        assertThat(outbound.unsatisfiedReason()).contains("nf05.boot.safetyNet");
    }

    private void boot(String result) {
        String prefix = IntegrationHubStoredFingerprints.BOOT_PREFIX + "outbound";
        environment.setProperty(prefix + ".result", result);
        environment.setProperty(prefix + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT, BOOTED);
        environment.setProperty(prefix + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT_FORMAT, FORMAT);
    }

    private void snapshot(long generation, EnablementState state, String format, String fingerprint) {
        when(holder.get()).thenReturn(new FeatureEnablementSnapshot(generation, NOW, NOW, true, Map.of(Feature.NF05_OUTBOUND,
                new FeatureEnablementSnapshot.UnitView(state, 1, LocalDate.MAX, null, null, format, fingerprint)), Map.of(),
                Map.of(), Map.of()));
    }
}
