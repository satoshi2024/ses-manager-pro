package com.ses.config.integrationhub;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConfigurationItem;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * NF05 を開く前の確認画面に出す接続の内容（ENT-FE-C2）。指紋（{@link IntegrationHubConfigFingerprint}）の正規形に入る項目を全て、同じ
 * 正規化で出す（管理者が見た内容と、開放状態の行に残る指紋の内容を同じにする）。秘密値（public-id-key・crypto 鍵・credential pepper・
 * truststore の password）と truststore の path は出さない。
 */
public final class IntegrationHubConfigurationItems {

    private static final List<String> INBOUND = List.of("environmentId", "allowedClients", "trustedProxies",
            "forwardedHeader", "providers", "auditLimit");
    private static final List<String> OUTBOUND = List.of("environmentId", "sendMode", "destinations", "certificateType",
            "certificateDigest", "batchSize", "sendInterval");

    private IntegrationHubConfigurationItems() {
    }

    /** 項目の key の値域（画面の文言の網羅の検査に使う）。 */
    public static Set<String> keys() {
        Set<String> keys = new TreeSet<>(INBOUND);
        keys.addAll(OUTBOUND);
        return keys;
    }

    /**
     * 1つの方向の接続の内容。
     *
     * @param truststoreContent outbound の truststore の byte 列（読めていなければ null。要約を空にする）
     */
    public static List<FeatureConfigurationItem> items(Feature feature, IntegrationHubExternalApiProperties properties,
                                                       byte[] truststoreContent) {
        String tenant = IntegrationHubConfigFingerprint.tenant(properties);
        FeatureConfigurationItem environmentId = item("environmentId", tenant == null ? "" : tenant);
        if (feature == Feature.NF05_INBOUND) {
            IntegrationHubExternalApiProperties.InboundApproval approval = properties.getPublicApi().getApproval();
            IntegrationHubExternalApiProperties.ForwardedHeader header = properties.getSecurity().getForwardedHeader();
            return List.of(environmentId,
                    new FeatureConfigurationItem("allowedClients", IntegrationHubConfigFingerprint.normalizedList(
                            approval == null ? null : approval.getAllowedClientCidrs(), true)),
                    new FeatureConfigurationItem("trustedProxies", IntegrationHubConfigFingerprint.normalizedList(
                            properties.getSecurity().getTrustedProxies(), true)),
                    item("forwardedHeader", header == null ? "" : header.name()),
                    new FeatureConfigurationItem("providers", IntegrationHubConfigFingerprint.normalizedList(
                            properties.getProvider().getApprovedInboundProviders(), false)),
                    item("auditLimit", Integer.toString(properties.getPublicApi().getUnauthenticatedAuditMaxPerMinute())));
        }
        if (feature != Feature.NF05_OUTBOUND) {
            return List.of();
        }
        IntegrationHubExternalApiProperties.ExternalTransport transport = properties.getExternalTransport();
        IntegrationHubExternalApiProperties.OutboundApproval approval = transport.getApproval();
        IntegrationHubExternalApiProperties.ProviderMode mode = properties.getProvider().getMode();
        String digest = IntegrationHubConfigFingerprint.sha256Hex(truststoreContent);
        return List.of(environmentId,
                item("sendMode", mode == null ? "" : mode.name()),
                new FeatureConfigurationItem("destinations", IntegrationHubConfigFingerprint.normalizedList(
                        approval == null ? null : approval.getAllowedDestinations(), true)),
                item("certificateType", transport.getTruststoreType() == null ? "" : transport.getTruststoreType().trim()),
                item("certificateDigest", digest == null ? "" : digest),
                item("batchSize", Integer.toString(transport.getBatchSize())),
                item("sendInterval", Long.toString(transport.getFixedDelayMs())));
    }

    private static FeatureConfigurationItem item(String key, String value) {
        return new FeatureConfigurationItem(key, value.isEmpty() ? List.of() : List.of(value));
    }
}
