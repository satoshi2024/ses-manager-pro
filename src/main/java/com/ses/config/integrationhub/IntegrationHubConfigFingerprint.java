package com.ses.config.integrationhub;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * NF05 の配備の設定の正規形と指紋（ENT-FE-C2。旧 DG-05 の承認内容の digest（b-13）の正規形から決定 ID を除いた版）。
 *
 * <p>管理者が開く前の確認画面で見た接続の内容（送信元 CIDR・trusted proxy・送信先・truststore 等）の SHA-256 を、開く操作の transaction の
 * 中で開放状態の行に残す。以後、起動の前の読取り・起動の境界の検査・起動時と定期の評価が、今の配備の設定から計算し直した値と照合し、
 * 合わなければその方向を閉じる（管理者が画面で内容を確かめて開き直す）。
 *
 * <p>指紋は鍵を持たない完全性の束縛で、署名ではない。開いた時点の設定そのものの正しさは、確認画面の表示と管理者の確認が担う。
 *
 * <p>正規形（UTF-8、各行を LF で終える。最終行も LF）。1行目は方向ごとの版で、以降は固定順の {@code key=value}:
 * <pre>
 * nf05-integration-hub-inbound-v2
 * bound-tenant-id=&lt;topology.bound-tenant-id&gt;
 * allowed-client-cidrs=&lt;一覧&gt;
 * trusted-proxies=&lt;一覧&gt;
 * forwarded-header=&lt;X_FORWARDED_FOR&gt;
 * approved-inbound-providers=&lt;一覧（大文字小文字を保つ）&gt;
 * unauthenticated-audit-max-per-minute=&lt;整数&gt;
 *
 * nf05-integration-hub-outbound-v2
 * bound-tenant-id=&lt;topology.bound-tenant-id&gt;
 * provider-mode=&lt;HTTPS&gt;
 * allowed-destinations=&lt;一覧&gt;
 * truststore-type=&lt;PKCS12|JKS&gt;
 * truststore-sha256=&lt;truststore file の SHA-256（小文字hex）&gt;
 * batch-size=&lt;整数&gt;
 * fixed-delay-ms=&lt;整数&gt;
 * </pre>
 * 一覧は、各要素の前後の空白を除き、空の要素と重複を除いて、ASCII（文字コード）の昇順にカンマで連結する。CIDR・送信先は
 * 小文字化してから並べる（IPv6 の16進。IPv4・数字は変わらない）。provider 名は {@code IntegrationHubInboundProviderCatalog}
 * が大文字小文字を区別して照合するため小文字化しない。tenant は前後の空白だけを除く。
 *
 * <p>含めないもの: 秘密値（public-id-key・crypto 鍵・credential pepper・truststore password）と、接続の相手・量に関わらない
 * 運用上の調整値（timeout・lease・purge 間隔等）。正規形を変える場合は版を上げる（版の違う行は照合できず閉じる）。
 */
final class IntegrationHubConfigFingerprint {
    /** inbound 正規形の版（開放状態の行の {@code config_fingerprint_format} に残す）。 */
    static final String INBOUND_FORMAT_VERSION = "nf05-integration-hub-inbound-v2";
    /** outbound 正規形の版。 */
    static final String OUTBOUND_FORMAT_VERSION = "nf05-integration-hub-outbound-v2";
    /** 正規形の行へ入れる tenant の形式（改行・区切り文字を含めない。NF06・NF07 の tenant と同じ）。 */
    static final Pattern TENANT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}");
    /** truststore を指紋のために読む上限。正規の truststore はこれより十分小さい。 */
    static final long MAX_TRUSTSTORE_BYTES = 1024L * 1024L;

    private IntegrationHubConfigFingerprint() {
    }

    /** inbound の正規形。tenant が正規形の形式に合わなければ null。 */
    static String canonicalInbound(IntegrationHubExternalApiProperties properties) {
        IntegrationHubExternalApiProperties.InboundApproval approval = properties.getPublicApi().getApproval();
        String tenant = tenant(properties);
        if (tenant == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        line(sb, null, INBOUND_FORMAT_VERSION);
        line(sb, "bound-tenant-id", tenant);
        line(sb, "allowed-client-cidrs", list(approval == null ? null : approval.getAllowedClientCidrs(), true));
        line(sb, "trusted-proxies", list(properties.getSecurity().getTrustedProxies(), true));
        IntegrationHubExternalApiProperties.ForwardedHeader header = properties.getSecurity().getForwardedHeader();
        line(sb, "forwarded-header", header == null ? "" : header.name());
        line(sb, "approved-inbound-providers", list(properties.getProvider().getApprovedInboundProviders(), false));
        line(sb, "unauthenticated-audit-max-per-minute",
                Integer.toString(properties.getPublicApi().getUnauthenticatedAuditMaxPerMinute()));
        return sb.toString();
    }

    /**
     * outbound の正規形。tenant が正規形の形式に合わない、または truststore の SHA-256 が無ければ null。
     *
     * @param truststoreSha256 {@link #sha256Hex} の値
     */
    static String canonicalOutbound(IntegrationHubExternalApiProperties properties, String truststoreSha256) {
        IntegrationHubExternalApiProperties.OutboundApproval approval = properties.getExternalTransport().getApproval();
        String tenant = tenant(properties);
        if (tenant == null || truststoreSha256 == null) {
            return null;
        }
        IntegrationHubExternalApiProperties.ExternalTransport transport = properties.getExternalTransport();
        IntegrationHubExternalApiProperties.ProviderMode mode = properties.getProvider().getMode();
        StringBuilder sb = new StringBuilder();
        line(sb, null, OUTBOUND_FORMAT_VERSION);
        line(sb, "bound-tenant-id", tenant);
        line(sb, "provider-mode", mode == null ? "" : mode.name());
        line(sb, "allowed-destinations", list(approval == null ? null : approval.getAllowedDestinations(), true));
        line(sb, "truststore-type", trim(transport.getTruststoreType()));
        line(sb, "truststore-sha256", truststoreSha256);
        line(sb, "batch-size", Integer.toString(transport.getBatchSize()));
        line(sb, "fixed-delay-ms", Long.toString(transport.getFixedDelayMs()));
        return sb.toString();
    }

    /**
     * truststore file の内容の SHA-256（小文字 hex）。読めない・空・上限超過なら null。
     * 例外の message には path を含めない（呼出元へは null だけを返す）。
     */
    static String truststoreSha256(String truststorePath) {
        return sha256Hex(readTruststore(truststorePath));
    }

    /**
     * truststore file の内容を1回だけ読む（RB-NF05 review P3-6）。照合はこの byte 列から指紋を計算し、同じ byte 列を
     * HTTPS transport へ渡す（file を読み直さない）。読めない・空・上限超過なら null。
     */
    static byte[] readTruststore(String truststorePath) {
        if (truststorePath == null || truststorePath.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(truststorePath);
            long size = Files.size(path);
            if (size < 1 || size > MAX_TRUSTSTORE_BYTES) {
                return null;
            }
            try (InputStream input = Files.newInputStream(path)) {
                byte[] content = input.readNBytes((int) MAX_TRUSTSTORE_BYTES + 1);
                return content.length < 1 || content.length > MAX_TRUSTSTORE_BYTES ? null : content;
            }
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /** byte 列の SHA-256（小文字 hex）。null なら null。 */
    static String sha256Hex(byte[] content) {
        return content == null ? null : HexFormat.of().formatHex(sha256().digest(content));
    }

    /** 正規形の SHA-256（小文字 hex）。正規形が null なら null。 */
    static String digest(String canonical) {
        if (canonical == null) {
            return null;
        }
        return HexFormat.of().formatHex(sha256().digest(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    static String tenant(IntegrationHubExternalApiProperties properties) {
        String tenant = trim(properties.getTopology() == null ? null : properties.getTopology().getBoundTenantId());
        return TENANT.matcher(tenant).matches() ? tenant : null;
    }

    /** 正規形と確認画面が使う一覧（空白と空の要素と重複を除いた昇順）。 */
    static List<String> normalizedList(List<String> values, boolean lowerCase) {
        TreeSet<String> normalized = new TreeSet<>();
        if (values != null) {
            for (String value : values) {
                String item = trim(value);
                if (item.isEmpty()) {
                    continue;
                }
                normalized.add(lowerCase ? item.toLowerCase(Locale.ROOT) : item);
            }
        }
        return List.copyOf(normalized);
    }

    private static String list(List<String> values, boolean lowerCase) {
        return String.join(",", normalizedList(values, lowerCase));
    }

    private static void line(StringBuilder sb, String key, String value) {
        if (key != null) {
            sb.append(key).append('=');
        }
        sb.append(value).append('\n');
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256を利用できません", unavailable);
        }
    }
}
