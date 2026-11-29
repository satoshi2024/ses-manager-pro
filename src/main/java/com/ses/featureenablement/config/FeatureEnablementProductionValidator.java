package com.ses.featureenablement.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.UnitDefinition;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * 機能の開放の起動時検査（feature-enablement-console design §10。FE-RQ-007・016）。port を開く前
 * （{@link SmartInitializingSingleton}）に1回だけ検査し、違反があれば {@link IllegalStateException} で起動を中止する（設定の誤りで、
 * 機能の条件ではない）。message には変数名と違反の種類だけを出し、値を出さない。
 *
 * <ul>
 *   <li><b>総スイッチ</b>（全 profile）: {@code FEATURE_ENABLEMENT_ALLOWED}（{@code app.feature-enablement.allowed}）の原文の文字列が
 *       {@code true} か {@code false} でなければ止める（Spring の bind が受け付ける {@code yes}・{@code on}・{@code 1} 等を拒む。
 *       review P3-13）。</li>
 *   <li><b>総スイッチの実効値</b>（prod）: {@code app.feature-enablement.allowed} の実効値（Environment が全ての出処の優先順位で解決した
 *       値）が環境変数 {@code FEATURE_ENABLEMENT_ALLOWED} の値と同じでなければ、向きに依らず止める（環境変数が無い時の実効値は true。
 *       真偽の読み方は Spring の束縛と同じで、環境変数を真偽として読めない時も止める）。出処を1つずつ数えないため、system property・
 *       command line・{@code SPRING_APPLICATION_JSON}・追加の設定 file のどれで上書きしても、環境変数の {@code false}（緊急の閉鎖）が
 *       黙って開に変わることは無い（review rb-recheck-fix-code P2-1）。束縛済みの値（{@link FeatureEnablementProperties#isAllowed()}。
 *       束縛の後に足された出処で実効値だけが変わることがある）と、process の環境変数（{@code System.getenv}。
 *       {@code spring.getenv.ignore} で Environment からは見えなくなる）も同じに比べる（review rb-recheck-fix2-code P3-1）。</li>
 *   <li><b>源</b>（prod）: {@code app.feature-enablement.source} が {@code database} でなければ止める。</li>
 *   <li><b>運用値の上書き</b>（prod）: 環境変数・system property の名前を {@code validate-task-definition.ps1} の {@code NameKey}
 *       （大文字にして {@code _}・{@code .}・{@code -} を除く。ここでは英数字以外を全て除く）で正規化し、{@code APPFEATUREENABLEMENT}
 *       で始まる名前と、綴りが完全に {@code FEATURE_ENABLEMENT_ALLOWED} である名前以外の {@code FEATUREENABLEMENT} で始まる名前があれば止める
 *       （{@code SPRING_APPLICATION_JSON}・{@code spring.application.json} の {@code app.feature-enablement} と
 *       {@code FEATURE_ENABLEMENT_*} は総スイッチを含めて止める）。D-5: 配備の設定は鍵と総スイッチだけで、{@code max-staleness} を
 *       大きくして fail-closed を外すことも防ぐ。{@code evaluation-initial-delay}・{@code sign-off-purge-cron} も同じ（review rb-fe-a1
 *       P3-5）。JSON の key は環境変数・system property と同じ名前でも別に判定する: Spring は JSON の値を環境変数より優先するため、
 *       環境変数が {@code FEATURE_ENABLEMENT_ALLOWED=false} でも JSON に同名の key があれば JSON の値で起動する（名前で1つにまとめると
 *       JSON の key を見落とし、緊急の総スイッチが開のまま起動する。独立再確認 fe-e-code P2-1）。</li>
 *   <li><b>旧い変数</b>（prod）: 全 13 開放単位の旧い開閉の変数（{@link Feature#environmentVariable()}・
 *       {@link Feature#propertyName()} の全ての綴り）が環境変数・system property・{@code SPRING_APPLICATION_JSON} にあれば止める
 *       （§18 J-12・FE-E02。無視すると運用者が開閉を誤解する）。開閉以外の旧い変数（画面の署名・設定へ移したか、廃止した値。
 *       {@link #LEGACY_SETTING_RULES}）も同じく無条件に拒否する。</li>
 * </ul>
 *
 * <p>prod の判定は {@code Environment.acceptsProfiles(Profiles.of("prod"))}（CLAUDE.md。{@code @ActiveProfiles("prod")} の試験でも
 * 走る）。</p>
 */
@Component
public class FeatureEnablementProductionValidator implements SmartInitializingSingleton {

    /** 総スイッチの property と環境変数。 */
    public static final String ALLOWED_PROPERTY = "app.feature-enablement.allowed";
    public static final String ALLOWED_VARIABLE = "FEATURE_ENABLEMENT_ALLOWED";

    static final String OPERATIONAL_PREFIX = "APPFEATUREENABLEMENT";
    static final String SHORT_PREFIX = "FEATUREENABLEMENT";
    static final String ALLOWED_KEY = "FEATUREENABLEMENTALLOWED";
    static final String JSON_VARIABLE = "SPRING_APPLICATION_JSON";
    static final String JSON_PROPERTY = "spring.application.json";
    private static final String ORIGIN_ENVIRONMENT = "env";
    private static final String ORIGIN_SYSTEM_PROPERTY = "system-property";

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 開閉以外の旧い変数の規則（画面の署名・設定へ移したか、廃止した値。D-5・FE-E02）。段階 B・C・D がそれぞれ足した拒否を1つの表に
     * まとめた（段階の整合 M1）。各行は対応する開放単位（参照情報）と名前（環境変数と property の綴り）で、正規化した名前がどれかの名前
     * （正規化）で始まる変数を無条件に拒否する（前方一致のため list の添字の付いた綴りも拾う。review rb-fe-c P3-8）。
     * 配備の設定に残る運用値（{@code PRIVACY_DSAR_DEADLINE_WARNING_DAYS}・Journal・trust・行参照の鍵・NF05 の許可の一覧等）は、どの行の
     * 名前でも始まらないように行の名前を選ぶ（運用値に当たると prod はその運用値で起動しなくなる。{@code application*.yml} の
     * placeholder のうち規則に当たるものが移した値だけであることを {@code FeatureEnablementProductionValidatorTest} が確かめる）。
     * <ul>
     *   <li>FE-B01: NF01 二者確認の Privacy 署名の参照（2026-11-29 の D-12 で署名ごと廃止した）。</li>
     *   <li>FE-B02: NF06 の取込元の許可（{@code IMPORT_ADMISSION_*} の6項目。名単は画面の設定へ移し、他は無くした）。行参照の鍵
     *       {@code IMPORT_ROW_REFERENCE_HMAC_KEY} は鍵として配備の設定に残る。</li>
     *   <li>FE-B03: NF02 顧客ポータルの公開範囲（画面で変える設定 {@code nf02-customer-portal.visible-since} へ移した。空の値も拒否する）。</li>
     *   <li>FE-C05・ENT-FE-C3: NF07 の {@code PRIVACY_APPROVAL_*}（決定 ID の束縛。署名ごと廃止した。失効の警告の日数は system 設定
     *       {@code feature-enablement.expiry-warning-days}）と、本人請求の {@code PRIVACY_DSAR_DUE_DAYS}・
     *       {@code PRIVACY_DSAR_PACKAGE_MAX_AGE}・{@code PRIVACY_DSAR_IDENTITY_RULE_REF}（画面で変える設定へ移した。黙って無視すると、設定した
     *       つもりの値が効かないことに気付けない。ENT-FE-C3b の P3-10）。</li>
     *   <li>FE-D05: NF05 の決定 ID と approval digest（D-12 で廃止した。開いた時の接続の内容の指紋を開放状態の行に持つ）。許可する送信元・
     *       送信先の一覧（{@code allowed-client-cidrs}・{@code allowed-destinations}）は配備の設定に残すため含めない。</li>
     * </ul>
     */
    static final List<LegacySettingRule> LEGACY_SETTING_RULES = List.of(
            new LegacySettingRule(Set.of(Feature.NF01_DUAL_CONFIRMATION), List.of(
                    "FEATURE_NF01_DUAL_CONFIRMATION_PRIVACY_SIGN_OFF_REF",
                    "app.features.nf01-dual-confirmation.privacy-sign-off-ref")),
            new LegacySettingRule(Set.of(Feature.NF06), List.of("IMPORT_ADMISSION_", "app.import-center.admission.")),
            new LegacySettingRule(Set.of(Feature.NF02_CUSTOMER_PORTAL), List.of(
                    "FEATURE_NF02_CUSTOMER_PORTAL_VISIBLE_SINCE", "app.features.nf02-customer-portal.visible-since")),
            new LegacySettingRule(Set.of(Feature.NF07_RETENTION, Feature.NF07_DSAR), List.of(
                    "PRIVACY_APPROVAL_", "PRIVACY_DSAR_DUE_DAYS", "PRIVACY_DSAR_PACKAGE_MAX_AGE",
                    "PRIVACY_DSAR_IDENTITY_RULE_REF", "privacy.approval.", "privacy.dsar.due-days",
                    "privacy.dsar.package-max-age", "privacy.dsar.identity-rule-ref")),
            new LegacySettingRule(Set.of(Feature.NF05_INBOUND), List.of(
                    "INTEGRATION_HUB_INBOUND_DECISION_ID", "INTEGRATION_HUB_INBOUND_APPROVAL_DIGEST",
                    "integration.hub.public-api.approval.decision-id",
                    "integration.hub.public-api.approval.approval-digest")),
            new LegacySettingRule(Set.of(Feature.NF05_OUTBOUND), List.of(
                    "INTEGRATION_HUB_OUTBOUND_DECISION_ID", "INTEGRATION_HUB_OUTBOUND_APPROVAL_DIGEST",
                    "integration.hub.external-transport.approval.decision-id",
                    "integration.hub.external-transport.approval.approval-digest")));

    /** 開閉以外の旧い変数の規則の1行（{@code units} は対応する開放単位の参照情報、正規化した {@code names} のどれかで始まる変数を拒否する）。 */
    record LegacySettingRule(Set<Feature> units, List<String> names) {
    }

    private final Environment environment;
    private final FeatureEnablementProperties properties;
    private final FeatureEnablementCatalog catalog;
    private final Supplier<Map<String, String>> systemEnvironment;
    private final Supplier<Properties> systemProperties;
    private volatile boolean validated;

    @org.springframework.beans.factory.annotation.Autowired
    public FeatureEnablementProductionValidator(Environment environment, FeatureEnablementProperties properties,
                                                FeatureEnablementCatalog catalog) {
        this(environment, properties, catalog, System::getenv, System::getProperties);
    }

    /** 試験用（環境変数と system property を差し替える。同じ package の試験だけが使う）。 */
    FeatureEnablementProductionValidator(Environment environment, FeatureEnablementProperties properties,
                                                FeatureEnablementCatalog catalog,
                                                Supplier<Map<String, String>> systemEnvironment,
                                                Supplier<Properties> systemProperties) {
        this.environment = Objects.requireNonNull(environment, "environment");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.systemEnvironment = Objects.requireNonNull(systemEnvironment, "systemEnvironment");
        this.systemProperties = Objects.requireNonNull(systemProperties, "systemProperties");
    }

    @Override
    public void afterSingletonsInstantiated() {
        validate();
    }

    /** 検査する（1回だけ。違反があれば {@link IllegalStateException} で起動を中止する）。 */
    public synchronized void validate() {
        if (validated) {
            return;
        }
        List<String> violations = violations();
        if (!violations.isEmpty()) {
            throw new IllegalStateException("[機能の開放] 起動を中止します: " + String.join("。", violations)
                    + "（deploy-runbook §1.0 の機能の開放）");
        }
        validated = true;
    }

    /** 違反の一覧（変数名と種類だけ。値を含めない）。 */
    List<String> violations() {
        List<String> violations = new ArrayList<>();
        String allowed = environment.getProperty(ALLOWED_PROPERTY);
        if (allowed != null && !"true".equals(allowed) && !"false".equals(allowed)) {
            violations.add(ALLOWED_VARIABLE + "（" + ALLOWED_PROPERTY + "）は true か false で書いてください（yes・on・1 等は"
                    + "受け付けません）");
        }
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
            return violations;
        }
        if (!properties.databaseSource()) {
            violations.add("prod の app.feature-enablement.source は database だけです（機能の開閉は system の中で行います）");
        }
        masterSwitchViolation(allowed).ifPresent(violations::add);
        Set<String> overrides = new TreeSet<>();
        Set<String> legacy = new TreeSet<>();
        Set<String> legacyKeys = legacyKeys();
        Set<String> legacySettingPrefixes = legacySettingPrefixes();
        for (ConfiguredName configured : configuredNames()) {
            String name = configured.name();
            String key = nameKey(name);
            boolean json = configured.origin().equals(JSON_VARIABLE);
            // 総スイッチは環境変数・system property とも綴りが完全に一致する名前だけを名前の検査で通す（placeholder は他の綴りを読まない
            // ため、feature_enablement_allowed=false 等は効かずに全開で起動する。照合の ps1 と同じ。実装 review rb-fe-a2 P3-1）。
            // JSON の key は環境変数に同名があっても、値に依らず拒否する（照合の ps1 も JSON の同名の key を FAIL にする。fe-e-code P2-1）。
            // 名前を通した system property と、名前を数えない出処（command line・追加の設定 file 等）の値は、上の実効値の検査が環境変数
            // との食い違いとして止める（環境変数と同じ値なら止めない）
            if (key.startsWith(OPERATIONAL_PREFIX)
                    || (key.startsWith(SHORT_PREFIX) && (json || !name.equals(ALLOWED_VARIABLE)))) {
                overrides.add(describe(name, configured.origin()));
            }
            if (legacyKeys.contains(key) || legacySettingPrefixes.stream().anyMatch(key::startsWith)) {
                legacy.add(describe(name, configured.origin()));
            }
        }
        if (!overrides.isEmpty()) {
            violations.add("prod の配備の設定で機能の開放の運用値を上書きしないでください（配備の設定に置けるのは "
                    + ALLOWED_VARIABLE + " だけです）: " + String.join(",", overrides));
        }
        if (!legacy.isEmpty()) {
            violations.add("system の中で開閉する機能の旧い変数を設定しないでください（管理者が画面「機能の開放」で開きます）: "
                    + String.join(",", legacy));
        }
        return violations;
    }

    /**
     * 総スイッチの実効値と環境変数の照合（prod）。総スイッチは環境変数で与える規則のため、次の4つ（どれも無ければ既定の true）が1つでも
     * 食い違えば、値がどの出処から来たか・どちらの向きかに依らず違反にする。message には設定の名前だけを出し、値を出さない。
     * <ol>
     *   <li>Environment の環境変数の源にある {@code FEATURE_ENABLEMENT_ALLOWED}</li>
     *   <li>process の環境変数の {@code FEATURE_ENABLEMENT_ALLOWED}（通常は 1 と同じ。{@code spring.getenv.ignore} で 1 が空になっても
     *       環境変数の {@code false} を見落とさない）</li>
     *   <li>{@code app.feature-enablement.allowed} の実効値（この検査の時点の Environment）</li>
     *   <li>束縛済みの値（app が実際に使う値。束縛の後に、優先の高い出処（servlet の context parameter 等）が足されて 3 だけが変わる
     *       ことがある）</li>
     * </ol>
     *
     * @param effective {@code app.feature-enablement.allowed} の実効値（どの出処にも無ければ null。既定の true として扱う）
     */
    private Optional<String> masterSwitchViolation(String effective) {
        String given = environmentVariable(ALLOWED_VARIABLE);
        Map<String, String> process = systemEnvironment.get();
        String processValue = process == null ? null : process.get(ALLOWED_VARIABLE);
        Boolean expected = given == null ? Boolean.TRUE : bindBoolean(given);
        Boolean inProcess = processValue == null ? Boolean.TRUE : bindBoolean(processValue);
        if (expected == null || inProcess == null) {
            return Optional.of("環境変数 " + ALLOWED_VARIABLE + " の値を真偽として読めません");
        }
        Boolean actual = effective == null ? Boolean.TRUE : bindBoolean(effective);
        if (!expected.equals(inProcess) || !expected.equals(actual) || expected != properties.isAllowed()) {
            return Optional.of("総スイッチの環境変数 " + ALLOWED_VARIABLE + " と実効値 " + ALLOWED_PROPERTY
                    + " が食い違っています（総スイッチを与える場所は環境変数だけです。他の出処で上書きしないでください）");
        }
        return Optional.empty();
    }

    /** Environment の環境変数の源（{@code systemEnvironment}）にある値。源か変数が無ければ null。 */
    private String environmentVariable(String name) {
        if (!(environment instanceof ConfigurableEnvironment configurable)) {
            return null;
        }
        PropertySource<?> source = configurable.getPropertySources()
                .get(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        Object value = source == null ? null : source.getProperty(name);
        return value == null ? null : value.toString();
    }

    /** Spring の束縛と同じ読み方の真偽（大文字小文字と前後の空白を問わない）。真偽として読めない・空なら null。 */
    private static Boolean bindBoolean(String value) {
        try {
            return DefaultConversionService.getSharedInstance().convert(value, Boolean.class);
        } catch (ConversionException e) {
            return null;
        }
    }

    /** 全開放単位の旧い開閉の変数（正規化した名前。FE-E02）。 */
    Set<String> legacyKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (UnitDefinition unit : catalog.units()) {
            keys.add(nameKey(unit.feature().environmentVariable()));
            keys.add(nameKey(unit.feature().propertyName()));
        }
        return keys;
    }

    /** 開閉以外の旧い変数（{@link #LEGACY_SETTING_RULES}。正規化した名前。前方一致で比べる。FE-E02）。 */
    Set<String> legacySettingPrefixes() {
        Set<String> prefixes = new LinkedHashSet<>();
        for (LegacySettingRule rule : LEGACY_SETTING_RULES) {
            rule.names().forEach(name -> prefixes.add(nameKey(name)));
        }
        return prefixes;
    }

    /** 配備の設定の名前と出処（環境変数・system property・JSON の key）。 */
    private record ConfiguredName(String name, String origin) {
    }

    /**
     * 配備の設定の名前と出処の組。同じ名前でも出処が違えば別の組として返す（名前だけで1つにまとめない）: Spring は
     * {@code SPRING_APPLICATION_JSON} の値を system property・環境変数より優先するため、環境変数に同名があっても JSON の key が効く。
     * 名前でまとめていた時は、環境変数の {@code FEATURE_ENABLEMENT_ALLOWED}（task definition に必ず有る）が JSON の同名の key を隠し、
     * 総スイッチの JSON の拒否が実際の配備の形で働かなかった（fe-e-code P2-1）。
     *
     * <p>JSON は Spring（{@code SpringApplicationJsonEnvironmentPostProcessor}）が読む名前の全てから読む: 環境変数
     * {@code SPRING_APPLICATION_JSON}（綴りの違いも拾う）と、system property の {@code spring.application.json}・
     * {@code SPRING_APPLICATION_JSON}（fe-e-code P3-2）。Spring は最初に見つけた1つだけを使うが、ここでは全てを検査する（厳しい側）。
     * JSON を読めなければ key は無いものとして扱う（Spring 自身が起動の時に拒否する）。
     */
    private Set<ConfiguredName> configuredNames() {
        Set<ConfiguredName> names = new LinkedHashSet<>();
        Map<String, String> env = systemEnvironment.get();
        if (env != null) {
            env.keySet().forEach(name -> names.add(new ConfiguredName(name, ORIGIN_ENVIRONMENT)));
        }
        Properties props = systemProperties.get();
        if (props != null) {
            for (String name : props.stringPropertyNames()) {
                names.add(new ConfiguredName(name, ORIGIN_SYSTEM_PROPERTY));
            }
        }
        List<String> jsonSources = new ArrayList<>();
        if (env != null) {
            env.forEach((name, value) -> {
                if (nameKey(name).equals(nameKey(JSON_VARIABLE)) && value != null) {
                    jsonSources.add(value);
                }
            });
        }
        if (props != null) {
            for (String jsonProperty : List.of(JSON_PROPERTY, JSON_VARIABLE)) {
                if (props.getProperty(jsonProperty) != null) {
                    jsonSources.add(props.getProperty(jsonProperty));
                }
            }
        }
        for (String json : jsonSources) {
            for (String key : jsonKeys(json)) {
                names.add(new ConfiguredName(key, JSON_VARIABLE));
            }
        }
        return names;
    }

    /** JSON の葉の key（{@code a.b.c}）。読めなければ空（Spring 自身が起動の時に拒否する）。 */
    static List<String> jsonKeys(String json) {
        List<String> keys = new ArrayList<>();
        try {
            collect(JSON.readTree(json), "", keys);
        } catch (Exception e) {
            return List.of();
        }
        return keys;
    }

    private static void collect(JsonNode node, String prefix, List<String> keys) {
        if (node != null && node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                collect(field.getValue(), prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey(), keys);
            }
        } else if (!prefix.isEmpty()) {
            keys.add(prefix);
        }
    }

    /**
     * {@code validate-task-definition.ps1} の {@code NameKey} と同じ向きの正規化（大文字にし、英数字以外を除く）。
     *
     * <p>ASCII 以外の文字は、大文字化または小文字化で ASCII の英数字になるものだけをその英数字として数える（それ以外は除く）。
     * Spring の relaxed binding は文字ごとの {@code Character.toLowerCase} で比べるため、{@code İ}（U+0130）を {@code i} として
     * property に bind する。文字列の大文字化だけで正規化すると、{@code pr\u0130vacy.retention.enabled} のような綴りを Spring は読むのに
     * 旧い変数として見つけられない（fe-e-code P3-2）。大文字化で ASCII になる文字（無点の {@code ı}（U+0131）等）も従来どおり数える
     * （Spring が読まない綴りも拒否する厳しい側）。
     */
    static String nameKey(String name) {
        if (name == null) {
            return "";
        }
        StringBuilder key = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char upper = Character.toUpperCase(name.charAt(i));
            if (!asciiUpperOrDigit(upper)) {
                upper = Character.toUpperCase(Character.toLowerCase(name.charAt(i)));
            }
            if (asciiUpperOrDigit(upper)) {
                key.append(upper);
            }
        }
        return key.toString();
    }

    private static boolean asciiUpperOrDigit(char value) {
        return (value >= 'A' && value <= 'Z') || (value >= '0' && value <= '9');
    }

    private static String describe(String name, String origin) {
        return origin.equals(JSON_VARIABLE) ? JSON_VARIABLE + "[" + name + "]" : name;
    }
}
