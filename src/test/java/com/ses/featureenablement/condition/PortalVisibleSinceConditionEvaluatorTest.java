package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C1（requirements §2 の D-12・D-14）: NF02 顧客ポータルの継続の条件は、今の公開範囲の設定が未設定か、解釈できる日時であること
 * だけ（決定の署名の範囲の内という検査は無くした）。解釈できない値は継続の条件の不成立で、開いている顧客ポータルを閉じる根拠になる。
 */
class PortalVisibleSinceConditionEvaluatorTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    private static final String V1 = "2027-04-01T00:00:00+09:00";

    private final PortalVisibleSinceConditionEvaluator evaluator = new PortalVisibleSinceConditionEvaluator();

    @Test
    void 未設定と解釈できる日時は成立し解釈できない値は不成立で値をcodeに出さない() {
        for (String readable : new String[]{null, "", "  ", V1, " " + V1 + " ", "2027-03-31T15:00:00Z"}) {
            assertThat(code(readable)).as(String.valueOf(readable))
                    .isEqualTo(PortalVisibleSinceConditionEvaluator.CODE_READABLE);
        }
        for (String unreadable : List.of("2027-04-01", "2027-04-01T00:00:00", "tomorrow", "2027-13-01T00:00:00+09:00")) {
            assertThat(code(unreadable)).as(unreadable).isEqualTo(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE);
        }
        assertThat(FeatureEnablementCatalog.isUnverifiableCode(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE)).isFalse();
        assertThat(evaluator.features()).containsExactly(Feature.NF02_CUSTOMER_PORTAL);
    }

    @Test
    void 解釈できない値は継続の条件の不成立でregistryを通すと閉鎖の根拠になり開く操作も妨げる() {
        FeatureConditionRegistry registry = new FeatureConditionRegistry(FeatureEnablementCatalog.standard(),
                List.of(evaluator));
        FeatureEvaluation periodic = registry.evaluate(Feature.NF02_CUSTOMER_PORTAL,
                context("2027-04-01", FeatureEvaluationContext.Purpose.PERIODIC));
        assertThat(periodic.closingUnsatisfied()).extracting(FeatureConditionCheck::code)
                .containsExactly(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE);
        assertThat(periodic.summary()).doesNotContain("2027");
        assertThat(registry.evaluate(Feature.NF02_CUSTOMER_PORTAL,
                context("2027-04-01", FeatureEvaluationContext.Purpose.OPEN)).blocking())
                .extracting(FeatureConditionCheck::code)
                .contains(PortalVisibleSinceConditionEvaluator.CODE_UNREADABLE);
        assertThat(registry.evaluate(Feature.NF02_CUSTOMER_PORTAL,
                context(V1, FeatureEvaluationContext.Purpose.OPEN)).openingAllowed()).isTrue();
    }

    private String code(String setting) {
        List<FeatureConditionCheck> checks = evaluator.evaluate(Feature.NF02_CUSTOMER_PORTAL,
                context(setting, FeatureEvaluationContext.Purpose.PERIODIC));
        assertThat(checks).hasSize(1);
        FeatureConditionCheck check = checks.get(0);
        assertThat(check.passing()).isEqualTo(PortalVisibleSinceConditionEvaluator.CODE_READABLE.equals(check.code()));
        assertThat(check.scope()).isEqualTo(FeatureConditionCheck.Scope.CONTINUOUS);
        return check.code();
    }

    private static FeatureEvaluationContext context(String setting, FeatureEvaluationContext.Purpose purpose) {
        Map<String, String> settings = new HashMap<>();
        if (setting != null) {
            settings.put(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE, setting);
        }
        return new FeatureEvaluationContext("default", LocalDate.of(2026, 11, 29), Clock.fixed(NOW, ZoneOffset.UTC),
                new FeatureEnablementSnapshot(1L, NOW, NOW, true, Map.of(), settings, Map.of(), Map.of()), purpose, Set.of(),
                true);
    }
}
