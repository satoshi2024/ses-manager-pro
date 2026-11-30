package com.ses.config.integrationhub;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * ENT-FE-C2（旧 b-13）: NF05 の配備の設定の正規形と指紋の golden vector。正規形を変えると本試験が失敗するため、版（1行目）を上げる
 * （開放状態の行に残した旧い版の指紋は照合できず、その方向は閉じる）。
 */
class IntegrationHubConfigFingerprintTest {
    /** inbound 例の SHA-256。 */
    static final String INBOUND_GOLDEN_DIGEST = "f06147fecf2bb1cfe822bd5a1a15666b6760f405cba7a4cdfe55e2966967cd64";
    /** outbound 例の SHA-256（下の合成 truststore を含む）。 */
    static final String OUTBOUND_GOLDEN_DIGEST = "0d7d2d415f845fa1a64507229b01c29a6a7b17564594dbadf5ce6c9bc5ce3b71";
    /** 合成 truststore（中身は bytes「nf05-synthetic-truststore」だけ）の SHA-256。 */
    static final String SYNTHETIC_TRUSTSTORE_SHA256 = "7bdcc7524ab989c6b6df0d4c5444c3ee1e3be50d93eb1f264ebb1ed271aea5a8";

    @TempDir Path directory;

    @Test
    void inboundの正規形と指紋はgolden_vectorと一致し一覧の順序と大小と空白と重複に依存しない() {
        IntegrationHubExternalApiProperties properties = inboundExample();

        assertEquals("""
                nf05-integration-hub-inbound-v2
                bound-tenant-id=default
                allowed-client-cidrs=198.51.100.0/24,2001:db8:10::/48,203.0.113.0/24
                trusted-proxies=10.0.0.0/24,10.0.1.0/24
                forwarded-header=X_FORWARDED_FOR
                approved-inbound-providers=Provider-A,provider-b
                unauthenticated-audit-max-per-minute=60
                """, IntegrationHubConfigFingerprint.canonicalInbound(properties));
        assertEquals(INBOUND_GOLDEN_DIGEST,
                IntegrationHubConfigFingerprint.digest(IntegrationHubConfigFingerprint.canonicalInbound(properties)));

        // 同じ承認内容を別の順序・表記で書いても同じ digest になる（provider 名だけは大文字小文字を保つ）。
        IntegrationHubExternalApiProperties reordered = inboundExample();
        reordered.getPublicApi().getApproval().setAllowedClientCidrs(new ArrayList<>(List.of(
                "203.0.113.0/24", "2001:db8:10::/48", "198.51.100.0/24")));
        reordered.getSecurity().setTrustedProxies(new ArrayList<>(List.of("10.0.0.0/24", " 10.0.1.0/24 ")));
        reordered.getProvider().setApprovedInboundProviders(new ArrayList<>(List.of("Provider-A", "provider-b")));
        assertEquals(INBOUND_GOLDEN_DIGEST,
                IntegrationHubConfigFingerprint.digest(IntegrationHubConfigFingerprint.canonicalInbound(reordered)));
    }

    @Test
    void inboundの設定の値を一つでも変えると指紋が変わる() {
        List<java.util.function.Consumer<IntegrationHubExternalApiProperties>> changes = List.of(
                p -> p.getTopology().setBoundTenantId("tenant-b"),
                p -> p.getPublicApi().getApproval().getAllowedClientCidrs().add("192.0.2.0/24"),
                p -> p.getSecurity().getTrustedProxies().add("10.0.2.0/24"),
                p -> p.getSecurity().setForwardedHeader(IntegrationHubExternalApiProperties.ForwardedHeader.FORWARDED),
                p -> p.getProvider().getApprovedInboundProviders().add("provider-c"),
                p -> p.getProvider().setApprovedInboundProviders(new ArrayList<>(List.of("provider-a", "provider-b"))),
                p -> p.getPublicApi().setUnauthenticatedAuditMaxPerMinute(61));
        for (int i = 0; i < changes.size(); i++) {
            IntegrationHubExternalApiProperties changed = inboundExample();
            changes.get(i).accept(changed);
            assertNotEquals(INBOUND_GOLDEN_DIGEST,
                    IntegrationHubConfigFingerprint.digest(IntegrationHubConfigFingerprint.canonicalInbound(changed)), "変更 " + i);
        }
    }

    @Test
    void outboundの正規形と指紋はgolden_vectorと一致しtruststoreの内容へ束縛する() throws Exception {
        IntegrationHubExternalApiProperties properties = outboundExample(truststore("nf05-synthetic-truststore"));
        String truststore = IntegrationHubConfigFingerprint.truststoreSha256(
                properties.getExternalTransport().getTruststorePath());

        assertEquals(SYNTHETIC_TRUSTSTORE_SHA256, truststore);
        assertEquals("""
                nf05-integration-hub-outbound-v2
                bound-tenant-id=default
                provider-mode=HTTPS
                allowed-destinations=api.partner-a.example:8443,hooks.partner-b.example:443
                truststore-type=PKCS12
                truststore-sha256=7bdcc7524ab989c6b6df0d4c5444c3ee1e3be50d93eb1f264ebb1ed271aea5a8
                batch-size=32
                fixed-delay-ms=1000
                """, IntegrationHubConfigFingerprint.canonicalOutbound(properties, truststore));
        assertEquals(OUTBOUND_GOLDEN_DIGEST,
                IntegrationHubConfigFingerprint.digest(IntegrationHubConfigFingerprint.canonicalOutbound(properties, truststore)));

        // 信頼する発行者を差し替えた truststore は、path と他の設定が同じでも別の承認内容になる。
        Path swapped = truststore("nf05-other-truststore");
        assertNotEquals(truststore, IntegrationHubConfigFingerprint.truststoreSha256(swapped.toString()));
        properties.getExternalTransport().setBatchSize(16);
        assertNotEquals(OUTBOUND_GOLDEN_DIGEST,
                IntegrationHubConfigFingerprint.digest(IntegrationHubConfigFingerprint.canonicalOutbound(properties, truststore)));
    }

    @Test
    void outboundの設定の値を一つでも変えると指紋が変わる() throws Exception {
        Path file = truststore("nf05-synthetic-truststore");
        List<java.util.function.Consumer<IntegrationHubExternalApiProperties>> changes = List.of(
                p -> p.getTopology().setBoundTenantId("tenant-b"),
                p -> p.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.MOCK),
                p -> p.getExternalTransport().getApproval().getAllowedDestinations().add("new.partner-c.example:443"),
                p -> p.getExternalTransport().setTruststoreType("JKS"),
                p -> p.getExternalTransport().setBatchSize(16),
                p -> p.getExternalTransport().setFixedDelayMs(2000L));
        for (int i = 0; i < changes.size(); i++) {
            IntegrationHubExternalApiProperties changed = outboundExample(file);
            changes.get(i).accept(changed);
            assertNotEquals(OUTBOUND_GOLDEN_DIGEST, IntegrationHubConfigFingerprint.digest(
                    IntegrationHubConfigFingerprint.canonicalOutbound(changed, SYNTHETIC_TRUSTSTORE_SHA256)), "変更 " + i);
        }
    }

    /** 開く操作が行に残す指紋（方向ごとの版と SHA-256）。計算できない時は空。 */
    @Test
    void 開く操作が残す指紋は方向ごとの版を持ち計算できなければ空() throws Exception {
        IntegrationHubExternalApiProperties inbound = inboundExample();
        assertEquals(new FeatureConfigFingerprint("nf05-integration-hub-inbound-v2", INBOUND_GOLDEN_DIGEST),
                IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_INBOUND, inbound, null).orElseThrow());
        Path file = truststore("nf05-synthetic-truststore");
        IntegrationHubExternalApiProperties outbound = outboundExample(file);
        assertEquals(new FeatureConfigFingerprint("nf05-integration-hub-outbound-v2", OUTBOUND_GOLDEN_DIGEST),
                IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_OUTBOUND, outbound,
                        Files.readAllBytes(file)).orElseThrow());
        assertEquals(java.util.Optional.empty(),
                IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_OUTBOUND, outbound, null));
        inbound.getTopology().setBoundTenantId("tenant\nforged=1");
        assertEquals(java.util.Optional.empty(),
                IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_INBOUND, inbound, null));
    }

    /** 確認画面に出す項目は正規形の項目と同じ（同じ正規化）で、秘密値と truststore の path を含まない。 */
    @Test
    void 確認画面の項目は正規形の全ての項目を持ち秘密値を含まない() throws Exception {
        Path file = truststore("nf05-synthetic-truststore");
        IntegrationHubExternalApiProperties properties = outboundExample(file);
        properties.getExternalTransport().setTruststorePassword("synthetic-truststore-password");
        properties.getPublicApi().setPublicIdKey("synthetic-public-id-key");
        List<FeatureConfigurationItem> outbound = IntegrationHubConfigurationItems.items(Feature.NF05_OUTBOUND, properties,
                SYNTHETIC_TRUSTSTORE_SHA256);
        assertEquals("""
                nf05-integration-hub-outbound-v2
                bound-tenant-id=%s
                provider-mode=%s
                allowed-destinations=%s
                truststore-type=%s
                truststore-sha256=%s
                batch-size=%s
                fixed-delay-ms=%s
                """.formatted(values(outbound, "environmentId"), values(outbound, "sendMode"),
                values(outbound, "destinations"), values(outbound, "certificateType"), values(outbound, "certificateDigest"),
                values(outbound, "batchSize"), values(outbound, "sendInterval")),
                IntegrationHubConfigFingerprint.canonicalOutbound(properties, SYNTHETIC_TRUSTSTORE_SHA256));
        IntegrationHubExternalApiProperties inboundProperties = inboundExample();
        List<FeatureConfigurationItem> inbound = IntegrationHubConfigurationItems.items(Feature.NF05_INBOUND,
                inboundProperties, null);
        assertEquals("""
                nf05-integration-hub-inbound-v2
                bound-tenant-id=%s
                allowed-client-cidrs=%s
                trusted-proxies=%s
                forwarded-header=%s
                approved-inbound-providers=%s
                unauthenticated-audit-max-per-minute=%s
                """.formatted(values(inbound, "environmentId"), values(inbound, "allowedClients"),
                values(inbound, "trustedProxies"), values(inbound, "forwardedHeader"), values(inbound, "providers"),
                values(inbound, "auditLimit")), IntegrationHubConfigFingerprint.canonicalInbound(inboundProperties));
        String shown = outbound + " " + inbound;
        assertFalse(shown.contains("synthetic-truststore-password") || shown.contains("synthetic-public-id-key")
                || shown.contains(file.getFileName().toString()), shown);
        java.util.Set<String> keys = new java.util.TreeSet<>();
        outbound.forEach(item -> keys.add(item.key()));
        inbound.forEach(item -> keys.add(item.key()));
        assertEquals(IntegrationHubConfigurationItems.keys(), keys);
        assertEquals(List.of(), IntegrationHubConfigurationItems.items(Feature.NF05_OUTBOUND, properties, null).stream()
                .filter(item -> item.key().equals("certificateDigest")).findFirst().orElseThrow().values());
    }

    private static String values(List<FeatureConfigurationItem> items, String key) {
        return String.join(",", items.stream().filter(item -> item.key().equals(key)).findFirst().orElseThrow().values());
    }

    @Test
    void 読めないtruststoreと形式外のtenantはnullになり照合を通さない() throws Exception {
        assertNull(IntegrationHubConfigFingerprint.truststoreSha256(null));
        assertNull(IntegrationHubConfigFingerprint.truststoreSha256(directory.resolve("missing.p12").toString()));
        assertNull(IntegrationHubConfigFingerprint.truststoreSha256(Files.createFile(directory.resolve("empty.p12")).toString()));
        assertNull(IntegrationHubConfigFingerprint.truststoreSha256(directory.toString()), "directoryは読まない");

        IntegrationHubExternalApiProperties properties = inboundExample();
        properties.getTopology().setBoundTenantId("tenant\nforged=1");
        assertNull(IntegrationHubConfigFingerprint.canonicalInbound(properties), "改行を含むtenantで正規形の行を偽造させない");
        assertNull(IntegrationHubConfigFingerprint.canonicalOutbound(outboundExample(truststore("x")), null));
    }

    /** inbound 例。一覧はわざと順序・大小・空白・重複を混ぜる。 */
    static IntegrationHubExternalApiProperties inboundExample() {
        IntegrationHubExternalApiProperties properties = new IntegrationHubExternalApiProperties();
        properties.getPublicApi().setEnabled(true);
        properties.getExternalTransport().setEnabled(false);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.MOCK);
        properties.getTopology().setBoundTenantId("default");
        properties.getPublicApi().getApproval().setAllowedClientCidrs(new ArrayList<>(List.of(
                " 203.0.113.0/24", "198.51.100.0/24", "2001:DB8:10::/48", "203.0.113.0/24")));
        properties.getSecurity().setTrustedProxies(new ArrayList<>(List.of("10.0.1.0/24", "10.0.0.0/24")));
        properties.getSecurity().setForwardedHeader(IntegrationHubExternalApiProperties.ForwardedHeader.X_FORWARDED_FOR);
        properties.getProvider().setApprovedInboundProviders(new ArrayList<>(List.of("provider-b", "Provider-A")));
        properties.getPublicApi().setUnauthenticatedAuditMaxPerMinute(60);
        return properties;
    }

    /** outbound 例。 */
    static IntegrationHubExternalApiProperties outboundExample(Path truststore) {
        IntegrationHubExternalApiProperties properties = new IntegrationHubExternalApiProperties();
        properties.getPublicApi().setEnabled(false);
        properties.getExternalTransport().setEnabled(true);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        properties.getTopology().setBoundTenantId("default");
        properties.getExternalTransport().getApproval().setAllowedDestinations(new ArrayList<>(List.of(
                "hooks.partner-b.example:443", "api.partner-a.example:8443")));
        properties.getExternalTransport().setTruststorePath(truststore.toString());
        properties.getExternalTransport().setTruststoreType("PKCS12");
        properties.getExternalTransport().setBatchSize(32);
        properties.getExternalTransport().setFixedDelayMs(1000L);
        return properties;
    }

    private Path truststore(String content) throws Exception {
        Path file = Files.createTempFile(directory, "truststore-", ".p12");
        Files.write(file, content.getBytes(StandardCharsets.US_ASCII));
        return file;
    }
}
