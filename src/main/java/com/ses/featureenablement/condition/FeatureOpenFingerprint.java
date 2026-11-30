package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;

/**
 * 開く操作の指紋（ENT-FE-C1。requirements §2 の D-11）。画面が「内容の確認」で見せた内容と、実行の時に世代の行を lock して読み直した
 * 内容が同じであることを、次の正規形（UTF-8、各行は LF で終わる）の SHA-256 で確かめる:
 *
 * <pre>
 * fe-open-v1
 * unit=&lt;開放単位の key&gt;
 * version=&lt;開放状態の行の版。行が無ければ -1&gt;
 * state=&lt;開放状態&gt;
 * parent=&lt;key&gt;:&lt;state&gt;:&lt;version&gt;        … 親がある時だけ
 * setting.&lt;key&gt;=&lt;値の SHA-256。未設定は -&gt;   … 関係する設定の key の昇順
 * signoff.&lt;種別&gt;=&lt;id&gt;:&lt;version&gt;        … 要る署名の種別の昇順（無ければ -。署名を無くすまで）
 * bundle.&lt;種類&gt;=&lt;id&gt;:&lt;version&gt;         … 要る組の種類の昇順（無ければ -。署名を無くすまで）
 * config=&lt;正規形の版&gt;:&lt;配備の設定の指紋&gt;      … 指紋を持つ開放単位だけ（計算できなければ -）
 * check=&lt;code&gt;&lt;TAB&gt;&lt;成否&gt;                 … 条件の code の昇順
 * </pre>
 *
 * <p>設定の値は SHA-256 にして入れる（値に改行を含んでも行の区切りと混ざらない）。値の候補が少ない設定（日数等）は、ほかの材料を知っていれば
 * 指紋から総当たりで分かるため、個人情報の機能の指紋は、確認画面を開ける個人情報の管理者にだけ返し、監査に書かない。条件は code と成否だけで、
 * 補足の code（件数等）と期日を入れない。</p>
 */
public final class FeatureOpenFingerprint {

    /** 正規形の版（1行目）。 */
    public static final String VERSION = "fe-open-v1";
    private static final char LF = '\n';

    private FeatureOpenFingerprint() {
    }

    /** 状態（書込みの transaction の中で読み直した snapshot）と、同じ状態での評価の結果から指紋を計算する。 */
    public static String of(FeatureEnablementCatalog catalog, Feature feature, FeatureEnablementSnapshot snapshot,
                            FeatureEvaluation evaluation, FeatureConfigFingerprint configuration) {
        return sha256(canonical(catalog, feature, snapshot, evaluation, configuration));
    }

    /** 配備の設定の指紋を持たない開放単位の指紋。 */
    public static String of(FeatureEnablementCatalog catalog, Feature feature, FeatureEnablementSnapshot snapshot,
                            FeatureEvaluation evaluation) {
        return of(catalog, feature, snapshot, evaluation, null);
    }

    /** 正規形（試験の golden vector と同じ規則）。 */
    public static String canonical(FeatureEnablementCatalog catalog, Feature feature, FeatureEnablementSnapshot snapshot,
                                   FeatureEvaluation evaluation, FeatureConfigFingerprint configuration) {
        FeatureEnablementSnapshot.UnitView unit = snapshot.unit(feature);
        StringBuilder text = new StringBuilder();
        text.append(VERSION).append(LF);
        text.append("unit=").append(feature.name()).append(LF);
        text.append("version=").append(unit.version()).append(LF);
        text.append("state=").append(unit.state().name()).append(LF);
        feature.parent().ifPresent(parent -> text.append("parent=").append(parent.name()).append(':')
                .append(snapshot.unit(parent).state().name()).append(':').append(snapshot.unit(parent).version())
                .append(LF));
        TreeMap<String, String> settings = new TreeMap<>();
        for (String key : FeatureEnablementCatalog.settingsOf(feature)) {
            settings.put(key, snapshot.setting(key).map(FeatureOpenFingerprint::sha256).orElse("-"));
        }
        settings.forEach((key, value) -> text.append("setting.").append(key).append('=').append(value).append(LF));
        TreeMap<String, String> signOffs = new TreeMap<>();
        for (String kind : SignOffRequirements.applicableKinds(catalog, feature, snapshot.settings())) {
            FeatureEnablementSnapshot.ConfirmedSignOff signOff = snapshot.signOffs().get(kind);
            signOffs.put(kind, signOff == null ? "-" : signOff.id() + ":" + signOff.version());
        }
        signOffs.forEach((kind, ref) -> text.append("signoff.").append(kind).append('=').append(ref).append(LF));
        TreeMap<String, String> bundles = new TreeMap<>();
        for (String bundleKind : SignOffRequirements.applicableBundles(catalog, feature, snapshot.settings())) {
            FeatureEnablementSnapshot.BundleView bundle = snapshot.bundles().get(bundleKind);
            bundles.put(bundleKind, bundle == null ? "-" : bundle.id() + ":" + bundle.version());
        }
        bundles.forEach((kind, ref) -> text.append("bundle.").append(kind).append('=').append(ref).append(LF));
        if (FeatureEnablementCatalog.hasConfigFingerprint(feature)) {
            text.append("config=").append(configuration == null ? "-"
                    : configuration.format() + ":" + configuration.value()).append(LF);
        }
        List<String> checks = evaluation.checks().stream()
                .map(check -> check.code() + "\t" + check.status().name()).sorted().toList();
        checks.forEach(check -> text.append("check=").append(check).append(LF));
        return text.toString();
    }

    /** 文字列（UTF-8）の SHA-256（小文字 hex 64 桁）。 */
    public static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 を使えません", e);
        }
    }
}
