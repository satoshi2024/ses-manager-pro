package com.ses.config.integrationhub;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.service.integrationhub.IntegrationHubDigest;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * NF05 の判定（{@link IntegrationHubEnablementDecision}）の試験の入力（合成の値だけ。FE-D01〜D05・ENT-FE-C2）。全ての条件が成り立つ
 * 配備の設定・環境・開いた時に残した指紋・barrier の行を作る。指紋は現在の設定から
 * {@link IntegrationHubEnablementDecision#currentFingerprint} で作る（開く操作が行に残す値と同じ）。
 */
public final class Nf05EnablementFixtures {

    public static final String TENANT = "default";
    public static final String BOUND_TENANT = "tenant-a";
    public static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    /** credential hash の pepper（32 byte の合成値の base64url）。 */
    public static final String PEPPER = "c3ludGhldGljLW5mMDUtdGVzdC1vbmx5LXBlcHBlciE";
    public static final String PUBLIC_ID_KEY = "synthetic-nf05-public-id-key-at-least-32-bytes";

    private Nf05EnablementFixtures() {
    }

    /** 合成の truststore（内容だけを digest に含める）。 */
    public static Path truststore(Path directory) {
        try {
            Path file = directory.resolve("nf05-fixture-truststore.p12");
            if (!Files.exists(file)) {
                Files.write(file, "nf05-fixture-truststore".getBytes(StandardCharsets.US_ASCII));
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 両方向の条件が成り立つ配備の設定（flag は両方とも閉。判定は方向を引数で受ける）。 */
    public static IntegrationHubExternalApiProperties properties(Path truststore) {
        IntegrationHubExternalApiProperties properties = new IntegrationHubExternalApiProperties();
        properties.getPublicApi().setEnabled(false);
        properties.getExternalTransport().setEnabled(false);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        properties.getPublicApi().setPublicIdKey(PUBLIC_ID_KEY);
        properties.getTopology().setBoundTenantId(BOUND_TENANT);
        properties.getPublicApi().getApproval().getAllowedClientCidrs().add("203.0.113.0/24");
        properties.getSecurity().getTrustedProxies().add("10.0.0.0/24");
        properties.getExternalTransport().getApproval().getAllowedDestinations().add("hooks.partner-a.example:443");
        properties.getExternalTransport().setTruststorePath(truststore.toString());
        properties.getExternalTransport().setTruststoreType("PKCS12");
        properties.getExternalTransport().setTruststorePassword("synthetic-truststore-password");
        return properties;
    }

    /** 鍵と credential の前提を満たす prod の環境（合成値）。 */
    public static MockEnvironment environment(Path truststore) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        environment.setProperty("integration.hub.crypto.current-key-version", "test-key-v1");
        environment.setProperty("integration.hub.crypto.keys.test-key-v1", "synthetic-test-only-key-material");
        environment.setProperty("integration.hub.crypto.credential-hash-pepper", PEPPER);
        environment.setProperty("integration.hub.public-api.public-id-key", PUBLIC_ID_KEY);
        environment.setProperty("integration.hub.external-transport.truststore-path", truststore.toString());
        environment.setProperty("integration.hub.external-transport.truststore-password", "synthetic-truststore-password");
        return environment;
    }

    /** 現在の設定の指紋（開く操作が開放状態の行に残す値）。 */
    public static FeatureConfigFingerprint fingerprint(Feature feature, IntegrationHubExternalApiProperties properties,
                                                       byte[] truststoreContent) {
        return IntegrationHubEnablementDecision.currentFingerprint(feature, properties, truststoreContent).orElseThrow();
    }

    /** 指紋を持つ開放状態の行。 */
    public static IntegrationHubEnablementDecision.DirectionState direction(String state, int version,
                                                                           FeatureConfigFingerprint fingerprint) {
        return new IntegrationHubEnablementDecision.DirectionState(state, version, state != null,
                fingerprint == null ? null : fingerprint.format(), fingerprint == null ? null : fingerprint.value());
    }

    /** barrier の行の値（bound-tenant-id の指紋）。 */
    public static String barrier(String phase, String boundTenant) {
        return "v1|" + phase + "|0|" + IntegrationHubDigest.sha256Hex(boundTenant);
    }

    /** 全ての条件が成り立つ入力（状態は引数）。 */
    public static IntegrationHubEnablementDecision.BootInputs inputs(Path directory, String inboundState,
                                                                     String outboundState, String barrierPhase,
                                                                     Boolean offAudit) {
        Path truststore = truststore(directory);
        IntegrationHubExternalApiProperties properties = properties(truststore);
        byte[] content = IntegrationHubEnablementDecision.readTruststore(truststore.toString());
        return new IntegrationHubEnablementDecision.BootInputs(TENANT, TODAY, true,
                direction(inboundState, 3, fingerprint(Feature.NF05_INBOUND, properties, null)),
                direction(outboundState, 4, fingerprint(Feature.NF05_OUTBOUND, properties, content)),
                new IntegrationHubEnablementDecision.BarrierRead(true,
                        barrierPhase == null ? null : barrier(barrierPhase, BOUND_TENANT)),
                offAudit, false, properties, environment(truststore),
                new IntegrationHubEnablementDecision.TruststoreRead(true, content));
    }

    /** 入力の一部を替えた写し（開放状態・総スイッチ・保存期間の対象の行）。 */
    public static IntegrationHubEnablementDecision.BootInputs with(IntegrationHubEnablementDecision.BootInputs base,
                                                                   IntegrationHubEnablementDecision.DirectionState inbound,
                                                                   IntegrationHubEnablementDecision.DirectionState outbound,
                                                                   boolean masterAllowed, boolean retentionRows) {
        return new IntegrationHubEnablementDecision.BootInputs(base.tenantId(), base.today(), masterAllowed, inbound,
                outbound, base.barrier(), base.offAuditRecorded(), retentionRows, base.properties(), base.environment(),
                base.truststore());
    }

    /** 試験の補助（値の一覧）。 */
    static List<String> codes(List<com.ses.featureenablement.condition.FeatureConditionCheck> checks) {
        List<String> codes = new ArrayList<>();
        checks.forEach(check -> codes.add(check.code() + ":" + check.status()));
        return codes;
    }
}
