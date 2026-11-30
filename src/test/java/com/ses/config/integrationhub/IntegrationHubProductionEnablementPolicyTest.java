package com.ses.config.integrationhub;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConfigFingerprint;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * N5-P2-3 / Q-12: productionのNF-05開放はinbound・outboundを方向ごとに独立して判定する。
 * 片方向の開放でもう片方向を開けず、STUB/LOOPBACKは常に拒否し、既定（OFF+MOCK）は常に通る。開いている方向は、開いた時に残した
 * 指紋（起動の前の読取りが写した値）と今の配備の設定が一致しなければ止める（ENT-FE-C2）。
 */
class IntegrationHubProductionEnablementPolicyTest {
    @org.junit.jupiter.api.Test
    void 承認宛先と送信guardは正規portとFQDNを同じ規則で拒否する() {
        for (String invalid : java.util.List.of("web.example.com:0443", "web.example.com.:443", "WEB.example.com:443", "127.0.0.1:443")) {
            org.junit.jupiter.api.Assertions.assertFalse(IntegrationHubProductionEnablementPolicy.validDestination(invalid));
            org.junit.jupiter.api.Assertions.assertFalse(com.ses.service.integrationhub.IntegrationHubHttpsEndpointGuard.validDestination(invalid));
        }
    }

    @org.junit.jupiter.api.io.TempDir
    Path directory;

    @Test
    void productionDefaultsOffAndMockPassWithoutAnyApproval() {
        IntegrationHubExternalApiProperties properties = base(false, false);
        assertTrue(IntegrationHubProductionEnablementPolicy.violations(properties, prodEnvironment(false)).isEmpty());
        assertDoesNotThrow(properties::validateBoundaries);
    }

    @Test
    void inboundOnlyPassesWithInboundApprovalAndNeedsNoOutboundApproval() {
        IntegrationHubExternalApiProperties properties = base(true, false);
        approveInbound(properties);

        assertEquals(List.of(), violations(properties));
        assertDoesNotThrow(properties::validateBoundaries);
        assertFalse(properties.getExternalTransport().getEnabled());
    }

    @Test
    void outboundOnlyIsJudgedOnOutboundApprovalAloneAndStopsOnlyAtTheMissingProductionTransport() {
        IntegrationHubExternalApiProperties properties = base(false, true);
        approveOutbound(properties);

        assertEquals(List.of(), outboundViolations(properties).stream()
                .filter(violation -> !violation.contains("provider.mode=HTTPS")).toList());
        List<String> violations = violations(properties);
        assertEquals(1, violations.size(), violations.toString());
        assertTrue(violations.get(0).contains("provider.mode=HTTPS"), violations.toString());
        // inbound側の項目（送信元CIDR・trusted proxy・指紋）は一切要求されない。
        assertTrue(violations.stream().noneMatch(violation -> violation.contains("inbound")), violations.toString());
        assertMessage("provider.mode=HTTPS", properties);
    }

    @Test
    void enablingPublicApiAsADetourForOutboundFailsOnTheMissingInboundApproval() {
        IntegrationHubExternalApiProperties properties = base(true, true);
        approveOutbound(properties);

        List<String> violations = violations(properties);
        assertTrue(violations.stream().anyMatch(violation -> violation.contains("inboundを開いた時の接続の内容の記録")),
                violations.toString());
        assertTrue(violations.stream().anyMatch(violation -> violation.contains("allowed-client-cidrs")),
                violations.toString());
        assertTrue(violations.stream().anyMatch(violation -> violation.contains("trusted-proxies")),
                violations.toString());
    }

    @Test
    void bothDirectionsRequireBothApprovalsIndependently() {
        IntegrationHubExternalApiProperties properties = base(true, true);
        approveInbound(properties);
        approveOutbound(properties);

        List<String> violations = violations(properties);
        // 両方向の承認が揃っても、HTTPS以外のmodeは開けない。
        assertEquals(1, violations.size(), violations.toString());
        assertTrue(violations.get(0).contains("provider.mode=HTTPS"));

        // 指紋を方向間で取り違えると両方とも拒否される（方向ごとに版と正規形が違う）。
        FeatureConfigFingerprint inbound = inboundFingerprint(properties);
        FeatureConfigFingerprint outbound = outboundFingerprint(properties);
        store(properties, "inbound", outbound);
        store(properties, "outbound", inbound);
        List<String> swapped = violations(properties);
        assertTrue(swapped.stream().anyMatch(violation -> violation.contains("現行のinbound")), swapped.toString());
        assertTrue(swapped.stream().anyMatch(violation -> violation.contains("現行のoutbound")), swapped.toString());
    }

    @Test
    void incompleteInboundApprovalIsRejectedItemByItem() {
        IntegrationHubExternalApiProperties properties = base(true, false);
        approveInbound(properties);
        store(properties, "inbound", null);
        assertMessage("inboundを開いた時の接続の内容の記録", properties);

        approveInbound(properties);
        properties.getPublicApi().getApproval().getAllowedClientCidrs().clear();
        assertMessage("allowed-client-cidrs", properties);

        approveInbound(properties);
        properties.getPublicApi().getApproval().getAllowedClientCidrs().add("0.0.0.0/0");
        assertMessage("/16", properties);

        approveInbound(properties);
        properties.getPublicApi().getApproval().getAllowedClientCidrs().add("2001:db8::/16");
        assertMessage("/32", properties);

        approveInbound(properties);
        properties.getSecurity().getTrustedProxies().clear();
        assertMessage("trusted-proxies", properties);

        approveInbound(properties);
        properties.setEnvironment(prodEnvironment(false));
        assertMessage("integration.hub.crypto", properties);
    }

    @Test
    void incompleteOutboundApprovalIsRejectedItemByItem() {
        IntegrationHubExternalApiProperties properties = base(false, true);
        approveOutbound(properties);
        store(properties, "outbound", null);
        assertTrue(outboundViolations(properties).stream()
                .anyMatch(violation -> violation.contains("outboundを開いた時の接続の内容の記録")));

        approveOutbound(properties);
        properties.getExternalTransport().getApproval().getAllowedDestinations().clear();
        assertTrue(outboundViolations(properties).stream()
                .anyMatch(violation -> violation.contains("allowed-destinations")));

        for (String invalid : List.of("10.0.0.5:443", "localhost:443", "api.partner.localhost:443",
                "API.partner.example:443", "api.partner.example", "api.partner.example:0",
                "api.partner.example:65536", "api.partner.example:0443", "https://api.partner.example:443",
                "user@api.partner.example:443", "[::1]:443")) {
            assertFalse(IntegrationHubProductionEnablementPolicy.validDestination(invalid), invalid);
        }
        assertTrue(IntegrationHubProductionEnablementPolicy.validDestination("hooks.partner-a.example:443"));
        assertTrue(IntegrationHubProductionEnablementPolicy.validDestination("api.partner.example:8443"));
    }

    @Test
    void stubAndLoopbackAreAlwaysRejectedInProductionAndLoopbackPortsMustBeEmpty() {
        for (IntegrationHubExternalApiProperties.ProviderMode mode : List.of(
                IntegrationHubExternalApiProperties.ProviderMode.STUB,
                IntegrationHubExternalApiProperties.ProviderMode.LOOPBACK)) {
            for (boolean outbound : List.of(false, true)) {
                IntegrationHubExternalApiProperties properties = base(false, outbound);
                approveOutbound(properties);
                properties.getProvider().setMode(mode);
                properties.getSecurity().getAllowedLoopbackPorts().add(18080);
                List<String> violations = IntegrationHubProductionEnablementPolicy.violations(
                        properties, prodEnvironment(true));
                assertTrue(violations.stream().anyMatch(violation -> violation.contains("STUB/LOOPBACK")),
                        mode + " outbound=" + outbound + " " + violations);
                assertTrue(violations.stream().anyMatch(violation -> violation.contains("allowed-loopback-ports")),
                        violations.toString());
                assertThrows(IllegalStateException.class, properties::validateBoundaries);
            }
        }
        IntegrationHubExternalApiProperties mockWithPorts = base(false, false);
        mockWithPorts.getSecurity().getAllowedLoopbackPorts().add(18080);
        assertMessage("allowed-loopback-ports", mockWithPorts);
    }

    @Test
    void onlyHttpsIsCapableOfProductionOutbound() {
        for (IntegrationHubExternalApiProperties.ProviderMode mode
                : IntegrationHubExternalApiProperties.ProviderMode.values()) {
            assertEquals(mode == IntegrationHubExternalApiProperties.ProviderMode.HTTPS,
                    IntegrationHubProductionEnablementPolicy.productionOutboundCapable(mode), mode.name());
        }
        assertFalse(IntegrationHubProductionEnablementPolicy.productionOutboundCapable(null));
    }

    @Test
    void HTTPSはoutboundの指紋だけでinboundを要求せず有効化できる() {
        var properties = base(false, true);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        approveOutbound(properties);
        assertEquals(List.of(), violations(properties));
        assertDoesNotThrow(properties::validateBoundaries);
    }

    /** ENT-FE-C2（旧 b-13）: 開いた後に接続の内容を変えた設定・指紋の欠落・版の違いでは開かない。 */
    @Test
    void inboundは指紋の欠落と版の違いと接続の内容の変更を拒否する() {
        var properties = base(true, false);
        approveInbound(properties);
        assertEquals(List.of(), violations(properties));

        store(properties, "inbound", null);
        assertMessage("inboundを開いた時の接続の内容の記録", properties);
        approveInbound(properties);
        FeatureConfigFingerprint current = inboundFingerprint(properties);
        store(properties, "inbound", new FeatureConfigFingerprint("nf05-integration-hub-inbound-v1", current.value()));
        assertMessage("一致しません", properties);

        for (java.util.function.Consumer<IntegrationHubExternalApiProperties> change : List.<java.util.function.Consumer<IntegrationHubExternalApiProperties>>of(
                p -> p.getPublicApi().getApproval().getAllowedClientCidrs().add("198.51.100.0/24"),
                p -> p.getSecurity().getTrustedProxies().set(0, "10.0.1.0/24"),
                p -> p.getProvider().getApprovedInboundProviders().add("provider-z"),
                p -> p.getTopology().setBoundTenantId("tenant-b"))) {
            approveInbound(properties);
            change.accept(properties);
            List<String> violations = violations(properties);
            assertEquals(1, violations.size(), violations.toString());
            assertTrue(violations.get(0).contains("一致しません"), violations.toString());
            assertFalse(violations.get(0).matches(".*[0-9a-f]{16}.*"), "違反文言へ指紋を出さない");
        }

        approveInbound(properties);
        properties.getTopology().setBoundTenantId("tenant a");
        assertTrue(violations(properties).stream().anyMatch(violation -> violation.contains("bound-tenant-id")));
    }

    @Test
    void outboundは指紋とtruststoreの内容を照合し読めないtruststoreを拒否する() throws IOException {
        var properties = base(false, true);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        approveOutbound(properties);
        assertEquals(List.of(), violations(properties));
        // FE-D01: 検査そのものは副作用を持たない（記録は起動時の値が開の時の validateBoundaries だけ）。
        assertNull(properties.getExternalTransport().approvedTruststoreContent(), "検査は truststore を記録しない");
        // review P3-6: 照合で指紋を計算したbyte列を記録し、transportはそれを読む（fileを読み直さない）。
        assertDoesNotThrow(properties::validateBoundaries);
        Path approvedFile = Path.of(properties.getExternalTransport().getTruststorePath());
        assertArrayEquals(Files.readAllBytes(approvedFile), properties.getExternalTransport().approvedTruststoreContent());

        // pathを変えずにtruststoreの中身（信頼する発行者）を差し替えると、接続の内容が変わったものとして止まる。
        Files.write(Path.of(properties.getExternalTransport().getTruststorePath()),
                "nf05-replaced-truststore".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertTrue(outboundViolations(properties).stream().anyMatch(violation -> violation.contains("現行のoutbound")
                && violation.contains("一致しません")));
        Files.delete(Path.of(properties.getExternalTransport().getTruststorePath()));

        approveOutbound(properties);
        properties.getExternalTransport().getApproval().getAllowedDestinations().add("api.partner-b.example:443");
        assertMessage("一致しません", properties);

        approveOutbound(properties);
        properties.getExternalTransport().setBatchSize(16);
        assertMessage("一致しません", properties);

        approveOutbound(properties);
        assertEquals(List.of(), outboundViolations(properties));
        properties.getExternalTransport().setTruststorePath(directory.resolve("missing.p12").toString());
        assertNull(properties.getExternalTransport().approvedTruststoreContent(),
                "照合後にpathが変われば記録したbyte列を使わない");
        assertTrue(outboundViolations(properties).stream().anyMatch(violation -> violation.contains("truststore-path")));
        assertNull(properties.getExternalTransport().approvedTruststoreContent(), "読めないtruststoreは記録しない");

        approveOutbound(properties);
        store(properties, "outbound", null);
        assertTrue(outboundViolations(properties).stream()
                .anyMatch(violation -> violation.contains("outboundを開いた時の接続の内容の記録")));
    }

    /** N5-P3-2: credential hashのpepperは開放時に必須で、暗号鍵と同じ値・形式外を拒否する。 */
    @Test
    void credentialHashのpepperが無いか暗号鍵と同じなら開放しない() {
        var properties = base(true, false);
        approveInbound(properties);
        FeatureConfigFingerprint opened = inboundFingerprint(properties);
        MockEnvironment withoutPepper = new MockEnvironment();
        withoutPepper.setActiveProfiles("prod");
        withoutPepper.setProperty("integration.hub.crypto.current-key-version", "test-key-v1");
        withoutPepper.setProperty("integration.hub.crypto.keys.test-key-v1", SYNTHETIC_PEPPER);
        properties.setEnvironment(withoutPepper);
        store(properties, "inbound", opened);
        assertMessage("credential-hash-pepper", properties);

        for (String invalid : List.of("short", SYNTHETIC_PEPPER + "=", SYNTHETIC_PEPPER + "AAAA", "c3ludGhl dGlj")) {
            withoutPepper.setProperty("integration.hub.crypto.credential-hash-pepper", invalid);
            assertMessage("credential-hash-pepper", properties);
        }
        withoutPepper.setProperty("integration.hub.crypto.credential-hash-pepper", SYNTHETIC_PEPPER);
        assertMessage("暗号鍵（全version）と別の値", properties);
    }

    /**
     * RB-NF05 review P3-5: pepperと暗号鍵の比較は復号後のbyte列で行い、現行以外のversionの鍵とも比べる。32 byteの
     * base64urlは末尾の文字の下位2 bitを使わないため、同じbyte列を「…E」「…F」「…G」「…H」と書ける。
     */
    @Test
    void pepperは表記を変えた同じ鍵と旧versionの鍵も拒否し別の鍵なら通す() {
        var properties = base(true, false);
        approveInbound(properties);
        String stem = SYNTHETIC_PEPPER.substring(0, SYNTHETIC_PEPPER.length() - 1);
        for (String sameBytes : List.of(stem + "F", stem + "G", stem + "H", SYNTHETIC_PEPPER + "=")) {
            MockEnvironment environment = prodEnvironment(true);
            environment.setProperty("integration.hub.crypto.keys.test-key-v1", sameBytes);
            properties.setEnvironment(environment);
            assertMessage("暗号鍵（全version）と別の値", properties);
        }

        MockEnvironment rotated = prodEnvironment(true);
        rotated.setProperty("integration.hub.crypto.current-key-version", "test-key-v2");
        rotated.setProperty("integration.hub.crypto.keys.test-key-v2", "synthetic-current-key-material");
        rotated.setProperty("integration.hub.crypto.keys.test-key-v1", SYNTHETIC_PEPPER);
        properties.setEnvironment(rotated);
        assertMessage("暗号鍵（全version）と別の値", properties);

        rotated.setProperty("integration.hub.crypto.keys.test-key-v1", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        store(properties, "inbound", inboundFingerprint(properties));
        assertEquals(List.of(), violations(properties), "全versionの鍵とbyte列が違えば通す");
    }

    @Test
    void ALB以外のheaderと広いproxyとclient重複を拒否する() {
        var properties = base(true, false);
        approveInbound(properties);
        properties.getSecurity().setForwardedHeader(IntegrationHubExternalApiProperties.ForwardedHeader.FORWARDED);
        assertMessage("X_FORWARDED_FOR", properties);
        properties.getSecurity().setForwardedHeader(IntegrationHubExternalApiProperties.ForwardedHeader.X_FORWARDED_FOR);
        properties.getSecurity().setTrustedProxies(new java.util.ArrayList<>(List.of("10.0.0.0/8")));
        assertMessage("/24", properties);
        properties.getSecurity().setTrustedProxies(new java.util.ArrayList<>(List.of("203.0.113.0/24")));
        assertMessage("重複", properties);
    }

    /** FE-D01: 検査する方向は引数で受け、閉じている process でも開いた場合の違反を求める（flag を読まない）。 */
    @Test
    void 検査する方向を引数で受けflagを読まない() {
        IntegrationHubExternalApiProperties properties = base(false, false);
        assertEquals(List.of(), IntegrationHubProductionEnablementPolicy.violations(properties, prodEnvironment(true)),
                "起動時検査の呼出しは flag を見る（両方向とも閉なら何も要求しない）");
        List<String> inboundOnly = codes(IntegrationHubProductionEnablementPolicy.violationList(properties,
                prodEnvironment(true), true, false, IntegrationHubStoredFingerprints.missing(), null));
        assertTrue(inboundOnly.contains("nf05.inbound.configFingerprint.missing"), inboundOnly.toString());
        assertTrue(inboundOnly.stream().noneMatch(code -> code.startsWith("nf05.outbound")), inboundOnly.toString());
        List<String> outboundOnly = codes(IntegrationHubProductionEnablementPolicy.violationList(properties,
                prodEnvironment(true), false, true, IntegrationHubStoredFingerprints.missing(), null));
        assertTrue(outboundOnly.contains("nf05.outbound.configFingerprint.missing"), outboundOnly.toString());
        assertTrue(outboundOnly.stream().noneMatch(code -> code.startsWith("nf05.inbound")), outboundOnly.toString());
        assertFalse(properties.getPublicApi().getEnabled());
        assertFalse(properties.getExternalTransport().getEnabled());
    }

    /** ENT-FE-C2: 開く操作の評価は残した指紋と照合しないが、技術の検査（CIDR・proxy・mode・truststore の読取り等）は全て行う。 */
    @Test
    void 照合しない評価でも技術の検査は全て行う() {
        var properties = base(true, true);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        approveInbound(properties);
        approveOutbound(properties);
        byte[] truststore = IntegrationHubConfigFingerprint.readTruststore(properties.getExternalTransport().getTruststorePath());
        IntegrationHubStoredFingerprints notCompared = new IntegrationHubStoredFingerprints(
                IntegrationHubStoredFingerprints.Fingerprint.NOT_COMPARED,
                IntegrationHubStoredFingerprints.Fingerprint.NOT_COMPARED);
        assertEquals(List.of(), IntegrationHubProductionEnablementPolicy.violationList(properties, prodEnvironment(true),
                true, true, notCompared, truststore));
        assertNull(properties.getExternalTransport().approvedTruststoreContent(), "検査は truststore を記録しない");
        properties.getPublicApi().getApproval().getAllowedClientCidrs().set(0, "0.0.0.0/0");
        properties.getSecurity().getTrustedProxies().clear();
        properties.getExternalTransport().getApproval().getAllowedDestinations().clear();
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.MOCK);
        assertEquals(List.of("nf05.credential.cryptoKey", "nf05.credential.pepper",
                        "nf05.inbound.allowedClientCidrs.tooWide", "nf05.inbound.trustedProxies.missing",
                        "nf05.outbound.allowedDestinations.missing", "nf05.outbound.providerMode",
                        "nf05.outbound.truststore.unreadable"),
                codes(IntegrationHubProductionEnablementPolicy.violationList(properties, prodEnvironment(false), true, true,
                        notCompared, null)));
        properties.getTopology().setBoundTenantId("tenant a");
        List<String> tenant = codes(IntegrationHubProductionEnablementPolicy.violationList(properties, prodEnvironment(true),
                true, true, notCompared, truststore));
        assertTrue(tenant.contains("nf05.inbound.boundTenant.format") && tenant.contains("nf05.outbound.boundTenant.format"),
                tenant.toString());
    }

    /** FE-D01（requirements FE-RQ-008）: outbound が閉じている間の mode は MOCK か HTTPS（承認の前に HTTPS と承認の内容を入れる）。 */
    @Test
    void outboundが閉じている間はHTTPSを許しSTUBとLOOPBACKは拒否のまま() {
        IntegrationHubExternalApiProperties properties = base(false, false);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        assertEquals(List.of(), IntegrationHubProductionEnablementPolicy.violations(properties, prodEnvironment(false)));
        assertDoesNotThrow(properties::validateBoundaries);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.STUB);
        assertMessage("STUB/LOOPBACK", properties);
    }

    /**
     * FE-D01（design §9.5）: DB の源の prod では、起動時の値が開でも違反のある方向は例外にせず閉じて code を残す（安全網）。指紋は
     * 起動の前の読取りが開放状態の行から写した値。flag に依らない違反は従来どおり起動を止める。
     */
    @Test
    void DBの源のprodでは違反のある方向を閉じて起動を止めない() {
        var properties = base(true, false);
        approveInbound(properties);
        FeatureConfigFingerprint opened = inboundFingerprint(properties);
        MockEnvironment environment = prodEnvironment(true);
        environment.setProperty("app.feature-enablement.source", "database");
        properties.setEnvironment(environment);
        assertDoesNotThrow(properties::validateBoundaries);
        assertFalse(properties.getPublicApi().getEnabled(), "開いた時の指紋が無ければ inbound を閉じる");
        assertEquals("nf05.inbound.configFingerprint.missing", properties.bootClosureCode(true));

        var approved = base(true, false);
        approveInbound(approved);
        MockEnvironment boot = prodEnvironment(true);
        boot.setProperty("app.feature-enablement.source", "database");
        boot.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + "inbound.config-fingerprint", opened.value());
        boot.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + "inbound.config-fingerprint-format", opened.format());
        approved.setEnvironment(boot);
        assertDoesNotThrow(approved::validateBoundaries);
        assertTrue(approved.getPublicApi().getEnabled(), "開いた時の指紋と一致すれば開いたまま");
        assertNull(approved.bootClosureCode(true));

        var changed = base(true, false);
        approveInbound(changed);
        changed.getPublicApi().getApproval().getAllowedClientCidrs().add("198.51.100.0/24");
        changed.setEnvironment(boot);
        assertDoesNotThrow(changed::validateBoundaries);
        assertEquals("nf05.inbound.configFingerprint.mismatch", changed.bootClosureCode(true));

        var shortKey = base(true, false);
        shortKey.getPublicApi().setPublicIdKey("short");
        shortKey.setEnvironment(boot);
        assertDoesNotThrow(shortKey::validateBoundaries);
        assertEquals("nf05.boundary.publicIdKey", shortKey.bootClosureCode(true));

        var stub = base(false, false);
        stub.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.STUB);
        stub.setEnvironment(boot);
        assertThrows(IllegalStateException.class, stub::validateBoundaries, "flag に依らない違反は止める");
    }

    /**
     * ENT-FE-C2b（P3-10）: truststore を読めない失敗は、起動の前の読取り（{@code UNVERIFIABLE}）と起動の境界の検査の安全網で同じ扱い
     * （評価できない類）にする。ほかの違反が一緒にあれば、どちらも確定の違反が理由になる。
     */
    @Test
    void truststoreを読めない失敗は起動の境界の検査でも評価できない類のcodeになりほかの違反があればそれが理由になる() throws IOException {
        assertEquals(java.util.Optional.of("nf05.outbound.truststore.unverifiable"),
                IntegrationHubEnablementDecision.unverifiableViolation("nf05.outbound.truststore.unreadable"));
        assertEquals(java.util.Optional.empty(),
                IntegrationHubEnablementDecision.unverifiableViolation("nf05.outbound.configFingerprint.mismatch"));
        assertEquals(java.util.Optional.empty(), IntegrationHubEnablementDecision.unverifiableViolation(null));
        var properties = base(false, true);
        httpsOutbound(properties);
        MockEnvironment boot = prodEnvironment(true);
        boot.setProperty("app.feature-enablement.source", "database");
        boot.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + "outbound.config-fingerprint", "a".repeat(64));
        boot.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + "outbound.config-fingerprint-format",
                "nf05-integration-hub-outbound-v2");
        properties.setEnvironment(boot);
        properties.getExternalTransport().setTruststorePath(properties.getExternalTransport().getTruststorePath() + ".gone");
        assertDoesNotThrow(properties::validateBoundaries);
        assertFalse(properties.getExternalTransport().getEnabled(), "この起動では閉じる");
        assertEquals("nf05.outbound.truststore.unreadable", properties.bootClosureCode(false));

        var other = base(false, true);
        httpsOutbound(other);
        other.setEnvironment(boot);
        other.getExternalTransport().setTruststorePath(other.getExternalTransport().getTruststorePath() + ".gone");
        other.getExternalTransport().getApproval().getAllowedDestinations().clear();
        assertDoesNotThrow(other::validateBoundaries);
        assertEquals("nf05.outbound.allowedDestinations.missing", other.bootClosureCode(false));
    }

    private void httpsOutbound(IntegrationHubExternalApiProperties properties) {
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
        properties.getExternalTransport().setTruststoreType("PKCS12");
        approveOutbound(properties);
    }

    private static List<String> codes(List<IntegrationHubProductionEnablementPolicy.Violation> violations) {
        return violations.stream().map(IntegrationHubProductionEnablementPolicy.Violation::code).toList();
    }

    @Test
    void nonProductionProfilesDoNotRequireFingerprints() {
        IntegrationHubExternalApiProperties properties = base(true, true);
        properties.setEnvironment(new MockEnvironment());
        assertDoesNotThrow(properties::validateBoundaries);
    }

    @Test
    void shippedApplicationAndProdYamlBindToOffMockWithEmptyApprovalsAndPassTheProductionBoundary()
            throws IOException {
        IntegrationHubExternalApiProperties properties = bindShipped(Map.of());
        assertFalse(properties.getPublicApi().getEnabled());
        assertFalse(properties.getExternalTransport().getEnabled());
        assertEquals(IntegrationHubExternalApiProperties.ProviderMode.MOCK, properties.getProvider().getMode());
        assertTrue(properties.getPublicApi().getApproval().getAllowedClientCidrs().isEmpty());
        assertTrue(properties.getExternalTransport().getApproval().getAllowedDestinations().isEmpty());
        assertEquals(60, properties.getPublicApi().getInboundLeaseSeconds());
        assertEquals(IntegrationHubExternalApiProperties.ForwardedHeader.X_FORWARDED_FOR,
                properties.getSecurity().getForwardedHeader());
        MockEnvironment environment = prodEnvironment(false);
        properties.setEnvironment(environment);
        assertDoesNotThrow(properties::validateBoundaries);

        // 環境変数でinboundだけを開けても、開いた時の指紋が無ければproductionは起動しない。
        IntegrationHubExternalApiProperties inboundOnly = bindShipped(Map.of(
                "INTEGRATION_HUB_PUBLIC_API_ENABLED", "true",
                "INTEGRATION_HUB_PUBLIC_ID_KEY", "test-integration-hub-public-id-key-at-least-32-bytes",
                "INTEGRATION_HUB_BOUND_TENANT_ID", "tenant-a"));
        assertTrue(inboundOnly.getPublicApi().getEnabled());
        inboundOnly.setEnvironment(prodEnvironment(true));
        assertMessage("allowed-client-cidrs", inboundOnly);
    }

    @Test
    void productionProfileTurnsHttpClientWireAndHeaderLoggersOff() throws IOException {
        Map<String, Object> prod = flatten("application-prod.yml");
        assertEquals("OFF", String.valueOf(prod.get("logging.level.org.apache.hc.client5.http.wire")));
        assertEquals("OFF", String.valueOf(prod.get("logging.level.org.apache.hc.client5.http.headers")));
        assertEquals("false", String.valueOf(prod.get("integration.hub.public-api.enabled")));
        assertEquals("false", String.valueOf(prod.get("integration.hub.external-transport.enabled")));
        assertEquals("MOCK", String.valueOf(prod.get("integration.hub.provider.mode")));
    }

    private static IntegrationHubExternalApiProperties base(boolean inbound, boolean outbound) {
        IntegrationHubExternalApiProperties properties = new IntegrationHubExternalApiProperties();
        properties.getPublicApi().setEnabled(inbound);
        properties.getExternalTransport().setEnabled(outbound);
        properties.getProvider().setMode(IntegrationHubExternalApiProperties.ProviderMode.MOCK);
        properties.getPublicApi().setPublicIdKey("test-integration-hub-public-id-key-at-least-32-bytes");
        properties.getTopology().setBoundTenantId("tenant-a");
        properties.setEnvironment(prodEnvironment(true));
        return properties;
    }

    /** inboundの接続の内容と、開いた時に残した指紋（起動の前の読取りが写した値）。指紋は全ての値を設定した後の正規形から作る。 */
    private static void approveInbound(IntegrationHubExternalApiProperties properties) {
        properties.getPublicApi().getApproval().getAllowedClientCidrs().clear();
        properties.getPublicApi().getApproval().getAllowedClientCidrs().add("203.0.113.0/24");
        properties.getSecurity().getTrustedProxies().clear();
        properties.getSecurity().getTrustedProxies().add("10.0.0.0/24");
        FeatureConfigFingerprint outbound = stored(properties, "outbound");
        properties.setEnvironment(prodEnvironment(true));
        store(properties, "outbound", outbound);
        store(properties, "inbound", inboundFingerprint(properties));
    }

    /** outboundの接続の内容と、開いた時に残した指紋。truststoreは合成file（内容だけを指紋へ含める）。 */
    private void approveOutbound(IntegrationHubExternalApiProperties properties) {
        properties.getExternalTransport().getApproval().getAllowedDestinations().clear();
        properties.getExternalTransport().getApproval().getAllowedDestinations().add("hooks.partner-a.example:443");
        properties.getExternalTransport().setTruststorePath(syntheticTruststore().toString());
        store(properties, "outbound", outboundFingerprint(properties));
    }

    private static FeatureConfigFingerprint inboundFingerprint(IntegrationHubExternalApiProperties properties) {
        return IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_INBOUND, properties, null).orElseThrow();
    }

    private static FeatureConfigFingerprint outboundFingerprint(IntegrationHubExternalApiProperties properties) {
        return IntegrationHubEnablementDecision.currentFingerprint(Feature.NF05_OUTBOUND, properties,
                IntegrationHubConfigFingerprint.readTruststore(properties.getExternalTransport().getTruststorePath()))
                .orElseThrow();
    }

    private static FeatureConfigFingerprint stored(IntegrationHubExternalApiProperties properties, String direction) {
        IntegrationHubStoredFingerprints all = IntegrationHubStoredFingerprints.fromBootProperties(properties.getEnvironment());
        IntegrationHubStoredFingerprints.Fingerprint one = "inbound".equals(direction) ? all.inbound() : all.outbound();
        return one.value() == null ? null : new FeatureConfigFingerprint(one.format(), one.value());
    }

    /** 起動の前の読取りが写す property を書く（null は欠落）。 */
    private static void store(IntegrationHubExternalApiProperties properties, String direction,
                              FeatureConfigFingerprint fingerprint) {
        MockEnvironment environment = (MockEnvironment) properties.getEnvironment();
        environment.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + direction
                + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT, fingerprint == null ? "" : fingerprint.value());
        environment.setProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + direction
                + IntegrationHubStoredFingerprints.BOOT_FINGERPRINT_FORMAT, fingerprint == null ? "" : fingerprint.format());
    }

    private static List<String> violations(IntegrationHubExternalApiProperties properties) {
        return IntegrationHubProductionEnablementPolicy.violations(properties, properties.getEnvironment());
    }

    private static List<String> outboundViolations(IntegrationHubExternalApiProperties properties) {
        return IntegrationHubProductionEnablementPolicy.messages(
                IntegrationHubProductionEnablementPolicy.outboundViolationList(properties,
                        IntegrationHubStoredFingerprints.fromBootProperties(properties.getEnvironment()).outbound(),
                        IntegrationHubConfigFingerprint.readTruststore(
                                properties.getExternalTransport().getTruststorePath())));
    }

    private Path syntheticTruststore() {
        try {
            Path file = directory.resolve("synthetic-truststore.p12");
            if (!Files.exists(file)) {
                Files.write(file, "nf05-synthetic-truststore".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            return file;
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    /** credential hashのpepper（32 byte「synthetic-nf05-test-only-pepper!」のbase64url）。 */
    private static final String SYNTHETIC_PEPPER = "c3ludGhldGljLW5mMDUtdGVzdC1vbmx5LXBlcHBlciE";

    /** prod profileのMockEnvironment。credentialありはkeyringのversionと鍵とpepper（合成値）を持つ。 */
    private static MockEnvironment prodEnvironment(boolean withCredential) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        if (withCredential) {
            environment.setProperty("integration.hub.crypto.current-key-version", "test-key-v1");
            environment.setProperty("integration.hub.crypto.keys.test-key-v1", "synthetic-test-only-key-material");
            environment.setProperty("integration.hub.crypto.credential-hash-pepper", SYNTHETIC_PEPPER);
        }
        return environment;
    }

    private static void assertMessage(String expected, IntegrationHubExternalApiProperties properties) {
        IllegalStateException failure = assertThrows(IllegalStateException.class, properties::validateBoundaries);
        assertTrue(failure.getMessage().contains(expected), failure.getMessage());
    }

    /** application.ymlとapplication-prod.ymlを後勝ちで重ね、環境変数相当のmapを最優先にbindする。 */
    private static IntegrationHubExternalApiProperties bindShipped(Map<String, Object> environment) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        // 名前を*-systemEnvironmentにすると、Spring Bootが環境変数名の緩い対応付け（PUBLIC_API→public-api）を適用する。
        String environmentSource = "test-systemEnvironment";
        sources.addFirst(new org.springframework.core.env.SystemEnvironmentPropertySource(environmentSource,
                new HashMap<>(environment)));
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (String name : List.of("application.yml", "application-prod.yml")) {
            for (PropertySource<?> source : loader.load(name, new ClassPathResource(name))) {
                sources.addAfter(environmentSource, source);
            }
        }
        Binder binder = new Binder(ConfigurationPropertySources.from(sources),
                new PropertySourcesPlaceholdersResolver(sources));
        return binder.bind("integration.hub", Bindable.of(IntegrationHubExternalApiProperties.class)).get();
    }

    private static Map<String, Object> flatten(String resource) throws IOException {
        Map<String, Object> values = new HashMap<>();
        for (PropertySource<?> source : new YamlPropertySourceLoader().load(resource, new ClassPathResource(resource))) {
            if (source instanceof MapPropertySource map) {
                for (String name : map.getPropertyNames()) {
                    values.put(name, map.getProperty(name));
                }
            }
        }
        return values;
    }
}
