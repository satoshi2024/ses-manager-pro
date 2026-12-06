package com.ses.featureenablement.catalog;

import com.ses.config.feature.Feature;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A03（FE-AC-001-01）: 機能の開放の目録が13件の開放単位を網羅し、NF08 を持たず、親が循環せず、
 * 開放の時だけの条件は NF02 の暦だけ・開放の遷移の前提は NF05 outbound の barrier の OFF の記録だけであること。
 */
class FeatureEnablementCatalogCoverageTest {

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();

    @Test
    void 全てのFeatureに目録の行がありNF08は無い() {
        assertThat(catalog.units()).extracting(UnitDefinition::feature)
                .containsExactlyInAnyOrder(Feature.values());
        assertThat(Feature.values()).hasSize(13);
        assertThat(Arrays.stream(Feature.values()).map(Enum::name)).noneMatch(name -> name.startsWith("NF08"));
        for (UnitDefinition unit : catalog.units()) {
            assertThat(unit.sources()).as("%s は出処を持つ", unit.feature()).isNotEmpty();
        }
        // 関係する設定（確認画面に出し、操作の指紋に値を含める）は NF02 の公開範囲・NF06 の名単・NF07 の本人請求の3件だけ
        for (Feature feature : Feature.values()) {
            assertThat(FeatureEnablementCatalog.settingsOf(feature)).as(feature.name()).isEqualTo(
                    feature == Feature.NF02_CUSTOMER_PORTAL ? List.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE)
                            : feature == Feature.NF06 ? List.of(FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES)
                            : feature == Feature.NF07_DSAR ? List.of(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS,
                                    FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE,
                                    FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE)
                            : List.of());
            // 配備の設定の指紋（開く操作が残し、確認画面に内容を出す）は NF05 だけ
            assertThat(FeatureEnablementCatalog.hasConfigFingerprint(feature)).as(feature.name())
                    .isEqualTo(feature == Feature.NF05_INBOUND || feature == Feature.NF05_OUTBOUND);
        }
    }

    @Test
    void 親は循環せず子は3件だけでNF05とNF07は親子にしない() {
        Set<Feature> children = EnumSet.noneOf(Feature.class);
        for (Feature feature : Feature.values()) {
            Set<Feature> seen = new HashSet<>();
            Feature current = feature;
            while (current.parent().isPresent()) {
                assertThat(seen.add(current)).as("%s の親が循環する", feature).isTrue();
                current = current.parent().get();
                children.add(feature);
            }
        }
        assertThat(children).containsExactlyInAnyOrder(Feature.NF01_DUAL_CONFIRMATION, Feature.NF02_CUSTOMER_PORTAL,
                Feature.NF03_CERTIFICATION_PII);
        assertThat(catalog.children(Feature.NF02)).containsExactly(Feature.NF02_CUSTOMER_PORTAL);
        assertThat(catalog.children(Feature.NF05_INBOUND)).isEmpty();
        assertThat(catalog.children(Feature.NF07_RETENTION)).isEmpty();
    }

    @Test
    void 開放の時だけの条件はNF02の暦だけで開放の遷移の前提はNF05_outboundのbarrierだけ() {
        Map<Feature, Set<String>> openOnly = catalog.units().stream().filter(unit -> !unit.openOnlyCodes().isEmpty())
                .collect(Collectors.toMap(UnitDefinition::feature, UnitDefinition::openOnlyCodes));
        Map<Feature, Set<String>> openTransition = catalog.units().stream()
                .filter(unit -> !unit.openTransitionCodes().isEmpty())
                .collect(Collectors.toMap(UnitDefinition::feature, UnitDefinition::openTransitionCodes));

        // 暦を照会できない時の code も開放の時だけの条件（照会の失敗で NF02 を自動閉鎖しない。D-9。FE-A11）
        assertThat(openOnly).containsExactly(Map.entry(Feature.NF02, Set.of(FeatureEnablementCatalog.CODE_NF02_CALENDAR,
                FeatureEnablementCatalog.CODE_NF02_CALENDAR_UNVERIFIABLE)));
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(FeatureEnablementCatalog.CODE_NF02_CALENDAR_UNVERIFIABLE))
                .isTrue();
        assertThat(openTransition).containsExactly(
                Map.entry(Feature.NF05_OUTBOUND, Set.of(FeatureEnablementCatalog.CODE_NF05_BARRIER_OFF)));
    }

    @Test
    void 再起動の要否とNF07の印と固有の評価器の要否と副入口() {
        assertThat(catalog.units().stream().filter(UnitDefinition::restartRequired).map(UnitDefinition::feature))
                .containsExactlyInAnyOrder(Feature.NF05_INBOUND, Feature.NF05_OUTBOUND);
        assertThat(catalog.units().stream().filter(UnitDefinition::privacyUnit).map(UnitDefinition::feature))
                .containsExactlyInAnyOrder(Feature.NF07_RETENTION, Feature.NF07_DSAR);
        assertThat(catalog.units().stream().filter(UnitDefinition::specificEvaluatorRequired).map(UnitDefinition::feature))
                .containsExactlyInAnyOrder(Feature.NF01_DUAL_CONFIRMATION, Feature.NF02, Feature.NF05_INBOUND,
                        Feature.NF05_OUTBOUND, Feature.NF06, Feature.NF07_RETENTION, Feature.NF07_DSAR);
        assertThat(catalog.unit(Feature.NF07_RETENTION).subgates()).extracting(Subgate::code)
                .containsExactly("HOLD_START", "REL", "REG");
        assertThat(catalog.units().stream().filter(unit -> !unit.subgates().isEmpty()).map(UnitDefinition::feature))
                .containsExactly(Feature.NF07_RETENTION);
    }

    /**
     * FE-E02: 段階 A〜D の過渡期の DB 管理の印と合成の源を撤去し、{@code database} の源では全 13 件の開放単位を一律に DB の開放状態で扱う。
     */
    @Test
    void 目録と開放単位の定義に段階のDB管理の印が残っていない() {
        assertThat(Arrays.stream(UnitDefinition.class.getRecordComponents()).map(java.lang.reflect.RecordComponent::getName))
                .doesNotContain("databaseManaged");
        assertThat(Arrays.stream(FeatureEnablementCatalog.class.getDeclaredFields()).map(java.lang.reflect.Field::getName))
                .noneMatch(name -> name.startsWith("STAGE_"));
        assertThat(Arrays.stream(FeatureEnablementCatalog.class.getDeclaredMethods()).map(java.lang.reflect.Method::getName))
                .doesNotContain("databaseManaged", "withDatabaseManaged");
    }

    /** ENT-FE-C4: 目録に署名の種別・組・要求が残っていない（どの開放単位も署名を要しない。requirements §2 の D-12）。 */
    @Test
    void 目録と開放単位の定義に署名が残っていない() {
        for (Class<?> type : List.of(UnitDefinition.class, FeatureEnablementCatalog.class, Subgate.class)) {
            assertThat(Arrays.stream(type.getDeclaredMethods()).map(java.lang.reflect.Method::getName)
                    .map(name -> name.toLowerCase(java.util.Locale.ROOT))).as(type.getSimpleName())
                    .noneMatch(name -> name.contains("signoff") || name.contains("bundle") || name.startsWith("kind"));
        }
        assertThat(Arrays.stream(com.ses.featureenablement.condition.FeatureConditionCheck.Category.values())
                .map(Enum::name)).doesNotContain("SIGN_OFF");
    }

    @Test
    void 評価できない類のcodeを分類する() {
        for (String code : List.of("privacyAdmins.unverifiable", "secret.X.unverifiable",
                "privacyAdmins.unverifiable[groups]", "journal.unreachable", "journal.timeout", "evaluator.missing",
                "evaluator.unverifiable[SampleEvaluator]", "state=STATE_IO_ERROR")) {
            assertThat(FeatureEnablementCatalog.isUnverifiableCode(code)).as(code).isTrue();
        }
        for (String code : List.of("privacyAdmins.insufficient[current=1;required=2]", "decisionBinding.d01.expiresOn.expired",
                "dsar.dueDaysUnset", "state=MISSING", "master.closed", "unverifiable", "",
                "journal.appenderMissing")) {
            assertThat(FeatureEnablementCatalog.isUnverifiableCode(code)).as(code).isFalse();
        }
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(null)).isFalse();
    }
}
