package com.ses.config.integrationhub;

import org.springframework.core.env.Environment;

/**
 * NF05 を開いた時に開放状態の行へ残した、配備の設定の指紋（ENT-FE-C2。{@link IntegrationHubConfigFingerprint} の正規形の SHA-256）。
 *
 * <p>管理者は開く前の確認画面で接続の内容（送信元・proxy・送信先・truststore の要約等）を見て開き、その時の指紋を
 * {@code t_feature_enablement_state.config_fingerprint} に残す。その後に配備の設定が変わると指紋が合わず、起動時・定期の評価が閉じる。
 * {@link IntegrationHubProductionEnablementPolicy} は指紋を引数で受け、自分では読まない。源は、評価器では snapshot の開放状態、
 * 起動の前の読取り（{@code IntegrationHubEnablementBootResolver}）では JDBC で読んだ行、起動の境界の検査では起動の前の読取りが写した値
 * （{@link #fromBootProperties}）。値は秘密ではない。</p>
 *
 * @param inbound  inbound の指紋
 * @param outbound outbound の指紋
 */
public record IntegrationHubStoredFingerprints(Fingerprint inbound, Fingerprint outbound) {

    /** 起動の前の読取りが写した値の property（{@code app.feature-enablement.nf05-boot.<方向>.*}）。 */
    public static final String BOOT_PREFIX = "app.feature-enablement.nf05-boot.";
    /** 指紋の property の末尾。 */
    public static final String BOOT_FINGERPRINT = ".config-fingerprint";
    /** 指紋の正規形の版の property の末尾。 */
    public static final String BOOT_FINGERPRINT_FORMAT = ".config-fingerprint-format";

    public IntegrationHubStoredFingerprints {
        inbound = inbound == null ? Fingerprint.MISSING : inbound;
        outbound = outbound == null ? Fingerprint.MISSING : outbound;
    }

    /**
     * 1つの方向の指紋。
     *
     * @param compare 今の配備の設定と照合するか（開く操作の評価だけ false。残した値がまだ無いため）
     * @param format  正規形の版（残した値が無ければ null）
     * @param value   指紋（残した値が無ければ null。照合する時は不成立）
     */
    public record Fingerprint(boolean compare, String format, String value) {
        /** 照合しない（開く操作の評価）。 */
        public static final Fingerprint NOT_COMPARED = new Fingerprint(false, null, null);
        /** 残した値が無い（照合する。fail-closed）。 */
        public static final Fingerprint MISSING = new Fingerprint(true, null, null);

        /** 開放状態の行に残した値（どちらかが無ければ欠落として扱う）。 */
        public static Fingerprint stored(String format, String value) {
            return format == null || format.isBlank() || value == null || value.isBlank() ? MISSING
                    : new Fingerprint(true, format.trim(), value.trim());
        }

        boolean present() {
            return format != null && value != null;
        }
    }

    /** 残した値の無い両方向（照合すると不成立）。 */
    public static IntegrationHubStoredFingerprints missing() {
        return new IntegrationHubStoredFingerprints(Fingerprint.MISSING, Fingerprint.MISSING);
    }

    /** 起動の前の読取り（{@code IntegrationHubEnablementBootResolver}）が開放状態の行から写した値。写していなければ欠落。 */
    public static IntegrationHubStoredFingerprints fromBootProperties(Environment environment) {
        if (environment == null) {
            return missing();
        }
        return new IntegrationHubStoredFingerprints(boot(environment, "inbound"), boot(environment, "outbound"));
    }

    private static Fingerprint boot(Environment environment, String direction) {
        return Fingerprint.stored(environment.getProperty(BOOT_PREFIX + direction + BOOT_FINGERPRINT_FORMAT),
                environment.getProperty(BOOT_PREFIX + direction + BOOT_FINGERPRINT));
    }
}
