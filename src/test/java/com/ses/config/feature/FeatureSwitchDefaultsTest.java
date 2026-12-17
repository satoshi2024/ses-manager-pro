package com.ses.config.feature;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 機能スイッチの既定値と、環境変数での上書き経路を設定ファイルから検証する（Spring context・DB不要）。
 */
class FeatureSwitchDefaultsTest {

    @Test
    void 新規インスタンスは全機能ONでありOFF一覧は空である() {
        FeatureSwitches switches = new FeatureSwitches(new FeatureSwitchProperties());

        for (Feature feature : Feature.values()) {
            assertThat(switches.isEnabled(feature)).as(feature.name()).isTrue();
        }
        assertThat(switches.disabledKeys()).isEmpty();
        assertThat(switches.describe()).isEqualTo("NF01=ON, NF01_DUAL_CONFIRMATION=ON, "
                + "NF03=ON, NF03_CERTIFICATION_PII=ON, NF04=ON, "
                + "NF07_RETENTION=ON, NF10=ON");
    }

    @Test
    void 設定値が欠落した場合はOFFとして扱う() {
        FeatureSwitchProperties properties = new FeatureSwitchProperties();
        properties.setNf01(null);
        properties.getNf03().setEnabled(true);
        properties.setNf03CertificationPii(null);

        assertThat(new FeatureSwitches(properties).isEnabled(Feature.NF01)).isFalse();
        assertThat(new FeatureSwitches(properties).isEnabled(Feature.NF03)).isTrue();
        assertThat(new FeatureSwitches(properties).isEnabled(Feature.NF03_CERTIFICATION_PII)).isFalse();
        assertThat(new FeatureSwitches((FeatureSwitchProperties) null).isEnabled(Feature.NF03)).isFalse();
        assertThat(new FeatureSwitches(properties).isEnabled(null)).isFalse();
    }

    @Test
    void 子スイッチの実効値は親との論理積で親がOFFなら子の設定値に関係なくOFF() {
        FeatureSwitchProperties properties = new FeatureSwitchProperties();
        properties.getNf03().setEnabled(false);
        properties.getNf01().setEnabled(false);
        properties.getNf03CertificationPii().setEnabled(true);
        properties.getNf01DualConfirmation().setEnabled(true);
        FeatureSwitches childOnly = new FeatureSwitches(properties);

        assertThat(childOnly.isEnabled(Feature.NF03_CERTIFICATION_PII)).isFalse();
        assertThat(childOnly.isEnabled(Feature.NF01_DUAL_CONFIRMATION)).isFalse();
        assertThat(childOnly.disabledKeys()).contains("nf03-certification-pii", "nf01-dual-confirmation");

        properties.getNf03().setEnabled(true);
        properties.getNf03CertificationPii().setEnabled(false);
        FeatureSwitches parentOnly = new FeatureSwitches(properties);
        assertThat(parentOnly.isEnabled(Feature.NF03)).isTrue();
        assertThat(parentOnly.isEnabled(Feature.NF03_CERTIFICATION_PII)).isFalse();

        properties.getNf03CertificationPii().setEnabled(true);
        FeatureSwitches both = new FeatureSwitches(properties);
        assertThat(both.isEnabled(Feature.NF03_CERTIFICATION_PII)).isTrue();
        assertThat(both.disabledKeys()).doesNotContain("nf03", "nf03-certification-pii")
                .contains("nf01-dual-confirmation");
    }

    @Test
    void 子スイッチは親を持ち親の所属NFへ集約される() {
        assertThat(Feature.NF03_CERTIFICATION_PII.parent()).contains(Feature.NF03);
        assertThat(Feature.NF03_CERTIFICATION_PII.root()).isEqualTo(Feature.NF03);
        assertThat(Feature.NF01_DUAL_CONFIRMATION.parent()).contains(Feature.NF01);
        assertThat(Feature.NF01_DUAL_CONFIRMATION.root()).isEqualTo(Feature.NF01);
        // 二者確認の子スイッチもURLを遮断しない（APIはNF-01に属し、OFFの間はservice層が400にする）。
        assertThat(Feature.NF01_DUAL_CONFIRMATION.menuKeys()).isEmpty();
        assertThat(Feature.NF01_DUAL_CONFIRMATION.pagePrefixes()).isEmpty();
        assertThat(Feature.NF01_DUAL_CONFIRMATION.apiPrefixes()).isEmpty();
        assertThat(Feature.NF01_DUAL_CONFIRMATION.exactPaths()).isEmpty();
        assertThat(Feature.NF03.parent()).isEmpty();
        assertThat(Feature.NF03.root()).isEqualTo(Feature.NF03);
        assertThat(Feature.topLevel()).containsExactly(Feature.NF01, Feature.NF03, Feature.NF04,
                Feature.NF07_RETENTION, Feature.NF10);
        // 子はメニューを持たない（メニューの表示可否は親スイッチで決まる）。
        assertThat(Feature.NF03_CERTIFICATION_PII.menuKeys()).isEmpty();
        // 資格番号の子スイッチはURLを遮断しない（入力欄の表示とservice層の入力拒否だけに使う）。
        assertThat(Feature.NF03_CERTIFICATION_PII.pagePrefixes()).isEmpty();
        assertThat(Feature.NF03_CERTIFICATION_PII.apiPrefixes()).isEmpty();
        assertThat(Feature.NF03_CERTIFICATION_PII.exactPaths()).isEmpty();
    }

    @Test
    void applicationYmlの既定値は全機能ON() throws IOException {
        FeatureSwitches switches = bind(Map.of(), "application.yml");

        for (Feature feature : Feature.values()) {
            assertThat(switches.isEnabled(feature)).as(feature.propertyName()).isTrue();
        }
    }

    @Test
    void prodプロファイルの設定は機能スイッチを上書きせずapplication_ymlの既定の全てONを使う() throws IOException {
        FeatureSwitches switches = bind(Map.of(), "application.yml", "application-prod.yml");
        for (Feature feature : Feature.values()) {
            assertThat(switches.isEnabled(feature)).as(feature.propertyName()).isTrue();
        }
        String prodYml = new ClassPathResource("application-prod.yml").getContentAsString(
                java.nio.charset.StandardCharsets.UTF_8);
        // 画面「機能の開放」（DB の源）は撤去した。prod も application.yml の設定の値だけで開閉する
        assertThat(prodYml).doesNotContain("feature-enablement:", "source: database", "FEATURE_ENABLEMENT_ALLOWED");
        assertThat(prodYml).doesNotContain("${FEATURE_NF", "${PRIVACY_RETENTION_ENABLED", "${PRIVACY_DSAR_ENABLED",
                "${PRIVACY_APPROVAL_", "${PRIVACY_DSAR_DUE_DAYS", "${PRIVACY_DSAR_PACKAGE_MAX_AGE", "${PRIVACY_DSAR_IDENTITY_RULE_REF",
                "${IMPORT_ADMISSION_", "${INTEGRATION_HUB_PUBLIC_API_ENABLED",
                "${INTEGRATION_HUB_EXTERNAL_TRANSPORT_ENABLED", "${INTEGRATION_HUB_INBOUND_DECISION_ID",
                "${INTEGRATION_HUB_INBOUND_APPROVAL_DIGEST", "${INTEGRATION_HUB_OUTBOUND_DECISION_ID",
                "${INTEGRATION_HUB_OUTBOUND_APPROVAL_DIGEST");
    }

    // 全ての profile（prod を含む）で application.yml の設定の値が開閉の正本である。既定は全て ON で、
    // 環境変数を false にした機能（と、その子）だけが閉じる。

    @ParameterizedTest
    @EnumSource(Feature.class)
    void 環境変数をfalseにした機能とその子だけがOFFになる(Feature target) throws IOException {
        // 親を閉じると、子の設定値に関係なく子も閉じる（親子の論理積）。
        Map<String, Object> environment = new HashMap<>();
        environment.put(target.environmentVariable(), "false");
        FeatureSwitches switches = bind(environment, "application.yml");

        for (Feature feature : Feature.values()) {
            assertThat(switches.isEnabled(feature))
                    .as("%s のとき %s", environment.keySet(), feature.name())
                    .isEqualTo(!FeatureSwitchTestSupport.lineage(feature).contains(target));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF01_DUAL_CONFIRMATION", "NF03_CERTIFICATION_PII"})
    void 親の環境変数をfalseにすると子の環境変数がtrueでも子はOFFになる(Feature child) throws IOException {
        Feature parent = child.parent().orElseThrow();
        FeatureSwitches switches = bind(Map.of(parent.environmentVariable(), "false",
                child.environmentVariable(), "true"), "application.yml");

        assertThat(switches.isEnabled(parent)).isFalse();
        assertThat(switches.isEnabled(child)).isFalse();
        assertThat(switches.disabledKeys()).contains(parent.key(), child.key());
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF01_DUAL_CONFIRMATION", "NF03_CERTIFICATION_PII"})
    void 子の環境変数だけをfalseにすると親はONのまま子だけOFFになる(Feature child) throws IOException {
        Feature parent = child.parent().orElseThrow();
        FeatureSwitches switches = bind(Map.of(child.environmentVariable(), "false"), "application.yml");

        assertThat(switches.isEnabled(parent)).isTrue();
        assertThat(switches.isEnabled(child)).isFalse();
        assertThat(switches.disabledKeys()).contains(child.key()).doesNotContain(parent.key());
    }

    @Test
    void 真偽値として解釈できない子スイッチの環境変数もbind失敗で起動を止める() {
        assertThatThrownBy(() -> bind(Map.of(Feature.NF03.environmentVariable(), "true",
                        Feature.NF03_CERTIFICATION_PII.environmentVariable(), "ture"),
                "application.yml"))
                .isInstanceOf(BindException.class);
    }

    @Test
    void 真偽値として解釈できない環境変数はOFFに倒さずbind失敗で起動を止める() {
        assertThatThrownBy(() -> bind(Map.of(Feature.NF01.environmentVariable(), "ture"),
                "application.yml"))
                .isInstanceOf(BindException.class);
    }

    @Test
    void testプロファイルは既存テストの意味を保つため全機能ON() throws IOException {
        FeatureSwitches switches = bind(Map.of(), "application.yml", "application-test.yml");

        for (Feature feature : Feature.values()) {
            assertThat(switches.isEnabled(feature)).as(feature.name()).isTrue();
        }
        assertThat(switches.disabledKeys()).isEmpty();
    }

    @Test
    void 設定キーと環境変数名は既存のapp名前空間の命名に従う() {
        assertThat(Feature.NF01.propertyName()).isEqualTo("app.features.nf01.enabled");
        assertThat(Feature.NF01.environmentVariable()).isEqualTo("FEATURE_NF01_ENABLED");
        assertThat(Feature.NF10.key()).isEqualTo("nf10");
        // 子スイッチはkebab-caseの設定キー、snake_caseの環境変数名にする。
        assertThat(Feature.NF03_CERTIFICATION_PII.key()).isEqualTo("nf03-certification-pii");
        assertThat(Feature.NF03_CERTIFICATION_PII.propertyName())
                .isEqualTo("app.features.nf03-certification-pii.enabled");
        assertThat(Feature.NF03_CERTIFICATION_PII.environmentVariable())
                .isEqualTo("FEATURE_NF03_CERTIFICATION_PII_ENABLED");
        assertThat(Feature.NF01_DUAL_CONFIRMATION.key()).isEqualTo("nf01-dual-confirmation");
        assertThat(Feature.NF01_DUAL_CONFIRMATION.propertyName())
                .isEqualTo("app.features.nf01-dual-confirmation.enabled");
        assertThat(Feature.NF01_DUAL_CONFIRMATION.environmentVariable())
                .isEqualTo("FEATURE_NF01_DUAL_CONFIRMATION_ENABLED");
        // NF-07 は privacy.* の設定キー・環境変数を使い、app.features.* には別名を作らない（§3.1.2）。
        assertThat(Feature.NF07_RETENTION.key()).isEqualTo("nf07-retention");
        assertThat(Feature.NF07_RETENTION.propertyName()).isEqualTo("privacy.retention.enabled");
        assertThat(Feature.NF07_RETENTION.environmentVariable()).isEqualTo("PRIVACY_RETENTION_ENABLED");
        assertThat(Set.of(Feature.values())).hasSize(7);
    }

    /**
     * NF07 は {@code privacy.retention.enabled}（{@code PRIVACY_RETENTION_ENABLED}）だけで開閉し、{@code app.features.*} の別名は効かない。
     */
    @Test
    void NF07はprivacy設定の値をそのまま使いapp_featuresの別名では閉じない() throws IOException {
        FeatureSwitches alias = bind(Map.of("app.features.nf07-retention.enabled", "false",
                        "FEATURE_NF07_RETENTION_ENABLED", "false"),
                "application.yml");
        assertThat(alias.isEnabled(Feature.NF07_RETENTION)).isTrue();

        FeatureSwitches byProperty = bind(Map.of(Feature.NF07_RETENTION.propertyName(), "false"),
                "application.yml");
        assertThat(byProperty.isEnabled(Feature.NF07_RETENTION)).isFalse();

        FeatureSwitches byEnvironment = bind(Map.of(Feature.NF07_RETENTION.environmentVariable(), "false"),
                "application.yml");
        assertThat(byEnvironment.isEnabled(Feature.NF07_RETENTION)).isFalse();

        // 本人請求（DSAR）は撤去した。旧い privacy.dsar.enabled を与えても、どの機能も閉じない。
        FeatureSwitches dsarOnly = bind(Map.of("PRIVACY_DSAR_ENABLED", "false"),
                "application.yml");
        for (Feature feature : Feature.values()) {
            assertThat(dsarOnly.isEnabled(feature)).as(feature.name()).isTrue();
        }
    }

    @Test
    void 真偽値として解釈できないprivacyの環境変数もbind失敗で起動を止める() {
        assertThatThrownBy(() -> bind(Map.of(Feature.NF07_RETENTION.environmentVariable(), "ture"),
                "application.yml"))
                .isInstanceOf(BindException.class);
    }

    @Test
    void 設定キーでbindした子スイッチの値は環境変数を使わない形式でも反映される() throws IOException {
        FeatureSwitches switches = bind(Map.of(
                        Feature.NF03.propertyName(), "true",
                        Feature.NF03_CERTIFICATION_PII.propertyName(), "false"),
                "application.yml");

        assertThat(switches.isEnabled(Feature.NF03)).isTrue();
        assertThat(switches.isEnabled(Feature.NF03_CERTIFICATION_PII)).isFalse();
    }

    /**
     * 指定したYAMLを後勝ちで重ね、{@code environment} を最優先にしてapp.featuresをbindする。
     * system環境変数は混ぜない（実行環境の値に左右されないようにする）。
     */
    private static FeatureSwitches bind(Map<String, Object> environment, String... yamlResources) throws IOException {
        Binder binder = binder(environment, yamlResources);
        FeatureSwitchProperties properties = binder.bind("app.features", Bindable.of(FeatureSwitchProperties.class))
                .orElseGet(FeatureSwitchProperties::new);
        // NF-07 は privacy.* を正本にする（Spring contextでは同じbeanを usePrivacyFeatureProperties で受け取る）。
        properties.usePrivacyFeatureProperties(bindPrivacy(binder));
        return new FeatureSwitches(properties);
    }

    /** {@code privacy.*} だけを bind する。 */
    private static com.ses.privacy.production.PrivacyFeatureProperties bindPrivacy(Binder binder) {
        return binder.bind("privacy", Bindable.of(com.ses.privacy.production.PrivacyFeatureProperties.class))
                .orElseGet(com.ses.privacy.production.PrivacyFeatureProperties::new);
    }

    private static Binder binder(Map<String, Object> environment, String... yamlResources) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        String envSourceName = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
        sources.addFirst(new SystemEnvironmentPropertySource(envSourceName, environment));
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        for (String name : yamlResources) {
            List<PropertySource<?>> loaded = loader.load(name, new ClassPathResource(name));
            for (PropertySource<?> source : loaded) {
                // 後から読んだファイルほど優先する（systemEnvironmentの直後へ差し込む）。
                sources.addAfter(envSourceName, source);
            }
        }
        return new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources));
    }
}
