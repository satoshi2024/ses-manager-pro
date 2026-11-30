package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A03: 署名の評価器（design §4.3）。JST の業務日の境（失効日の当日の JST 0:00 から無効）・署名日前（D-8: 署名日前の署名では
 * 開かない）・組の member（組に属する種別は確認済みの組の member であること）。
 */
class SignOffConditionEvaluatorTest {

    /** 本番の目録で NF03 は署名を要しない（ENT-FE-C1）ため、期間の境は1つ要する試験の目録で確かめる。 */
    private final FeatureEnablementCatalog catalog = com.ses.featureenablement.FeatureEnablementTestConfiguration
            .catalogRequiring(Feature.NF03, "NF03_BUSINESS_OWNER");
    private final SignOffConditionEvaluator evaluator = new SignOffConditionEvaluator(catalog);

    @Test
    void 失効日の当日のJST0時から無効になり署名日の当日から有効() {
        LocalDate expires = LocalDate.of(2026, 11, 24);
        FeatureEnablementSnapshot snapshot = nf03(LocalDate.of(2026, 11, 23), expires);

        // 2026-11-23T23:59:59+09:00（UTC 14:59:59）はまだ有効
        Clock before = Clock.fixed(Instant.parse("2026-11-23T14:59:59Z"), ZoneOffset.UTC);
        assertThat(FeatureEvaluationContext.businessDate(before)).isEqualTo(LocalDate.of(2026, 11, 23));
        FeatureConditionCheck valid = only(evaluate(snapshot, before));
        assertThat(valid.status()).isEqualTo(FeatureConditionCheck.Status.SATISFIED);
        assertThat(valid.validUntil()).isEqualTo(expires);

        // 2026-11-24T00:00:00+09:00（UTC 15:00:00）から失効
        Clock after = Clock.fixed(Instant.parse("2026-11-23T15:00:00Z"), ZoneOffset.UTC);
        assertThat(FeatureEvaluationContext.businessDate(after)).isEqualTo(expires);
        FeatureConditionCheck expired = only(evaluate(snapshot, after));
        assertThat(expired.code()).isEqualTo("signoff.NF03_BUSINESS_OWNER.expiresOn.expired");
        assertThat(expired.status()).isEqualTo(FeatureConditionCheck.Status.UNSATISFIED);
        assertThat(expired.temporal()).isTrue();

        // 署名日の前日は不成立（時間の経過で成り立つ不足）。署名日の当日は成り立つ
        Clock dayBefore = Clock.fixed(Instant.parse("2026-11-22T14:59:59Z"), ZoneOffset.UTC);
        FeatureConditionCheck future = only(evaluate(snapshot, dayBefore));
        assertThat(future.code()).isEqualTo("signoff.NF03_BUSINESS_OWNER.signedOn.future");
        assertThat(future.temporal()).isTrue();
        Clock signedDay = Clock.fixed(Instant.parse("2026-11-22T15:00:00Z"), ZoneOffset.UTC);
        assertThat(only(evaluate(snapshot, signedDay)).status()).isEqualTo(FeatureConditionCheck.Status.SATISFIED);
    }

    @Test
    void 要る署名が無ければ不成立で時間要因ではない() {
        FeatureEnablementSnapshot snapshot = FeatureEnablementTestSnapshots.builder(Instant.EPOCH).build();
        FeatureConditionCheck missing = only(evaluate(snapshot, Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"),
                ZoneOffset.UTC)));
        assertThat(missing.code()).isEqualTo("signoff.NF03_BUSINESS_OWNER.missing");
        assertThat(missing.temporal()).isFalse();
    }

    /** ENT-FE-C1（D-12）: 署名を要しない開放単位は署名の条件を1つも出さず、openUntil は失効なし。 */
    @Test
    void 署名を要しない開放単位は署名の条件を出さずopenUntilは失効なし() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC);
        FeatureEnablementSnapshot empty = FeatureEnablementTestSnapshots.builder(clock.instant()).build();
        FeatureEnablementCatalog standard = FeatureEnablementCatalog.standard();
        for (Feature feature : List.of(Feature.NF01, Feature.NF01_DUAL_CONFIRMATION, Feature.NF02,
                Feature.NF02_CUSTOMER_PORTAL, Feature.NF03, Feature.NF03_CERTIFICATION_PII, Feature.NF04, Feature.NF05_INBOUND,
                Feature.NF05_OUTBOUND, Feature.NF06, Feature.NF07_RETENTION, Feature.NF07_DSAR, Feature.NF10)) {
            assertThat(new SignOffConditionEvaluator(standard).evaluate(feature, context(empty, clock))).as(feature.name())
                    .isEmpty();
            assertThat(SignOffRequirements.openUntil(standard, feature, empty.signOffs(), empty.bundles(),
                    Map.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE, "2027-04-01T00:00:00+09:00")))
                    .as(feature.name()).isEqualTo(LocalDate.MAX);
        }
    }

    @Test
    void 組に属する種別は確認済みの組のmemberであることを要する() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC);
        LocalDate signed = LocalDate.of(2026, 11, 1);
        LocalDate expires = LocalDate.of(2027, 11, 1);
        FeatureEnablementTestSnapshots.Builder builder = FeatureEnablementTestSnapshots.builder(clock.instant())
                .signOff("NF04_BUNDLE_A", 11, 0, signed, expires).signOff("NF04_BUNDLE_B", 12, 0, signed, expires);

        assertThat(code(builder.build(), clock, "NF04_BUNDLE_A")).isEqualTo("signoff.NF04_BUNDLE_A.bundle.missing");

        builder.bundle(FeatureEnablementTestConfiguration.TEST_BUNDLE, 5, 0,
                Map.of("NF04_BUNDLE_A", 11L, "NF04_BUNDLE_B", 99L));
        assertThat(code(builder.build(), clock, "NF04_BUNDLE_A")).isEqualTo("signoff.NF04_BUNDLE_A.valid");
        assertThat(code(builder.build(), clock, "NF04_BUNDLE_B")).as("組の member が別の署名").isEqualTo(
                "signoff.NF04_BUNDLE_B.bundle.missing");
        // openUntil も同じ規則（要る署名が組の member でなければ閉）
        assertThat(SignOffRequirements.openUntil(FeatureEnablementTestConfiguration.testCatalog(), Feature.NF04,
                builder.build().signOffs(), builder.build().bundles(), Map.of())).isEqualTo(LocalDate.MIN);
    }

    private String code(FeatureEnablementSnapshot snapshot, Clock clock, String kind) {
        return new SignOffConditionEvaluator(FeatureEnablementTestConfiguration.testCatalog())
                .evaluate(Feature.NF04, context(snapshot, clock)).stream()
                .filter(check -> check.code().startsWith("signoff." + kind + "."))
                .map(FeatureConditionCheck::code).findFirst().orElseThrow();
    }

    private FeatureEnablementSnapshot nf03(LocalDate signedOn, LocalDate expiresOn) {
        return FeatureEnablementTestSnapshots.builder(Instant.EPOCH)
                .signOff("NF03_BUSINESS_OWNER", 1, 0, signedOn, expiresOn).build();
    }

    private List<FeatureConditionCheck> evaluate(FeatureEnablementSnapshot snapshot, Clock clock) {
        return evaluator.evaluate(Feature.NF03, context(snapshot, clock));
    }

    private static FeatureEvaluationContext context(FeatureEnablementSnapshot snapshot, Clock clock) {
        return new FeatureEvaluationContext("default", FeatureEvaluationContext.businessDate(clock), clock, snapshot,
                FeatureEvaluationContext.Purpose.PERIODIC, Set.of(), false);
    }

    private static FeatureConditionCheck only(List<FeatureConditionCheck> checks) {
        assertThat(checks).hasSize(1);
        return checks.get(0);
    }
}
