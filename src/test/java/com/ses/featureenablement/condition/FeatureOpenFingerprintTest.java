package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C1: 開く操作の指紋の正規形を golden vector で固定する（値は独立に SHA-256 を計算した）。画面の「内容の確認」と実行が同じ規則で
 * 計算し、状態の版・親の状態と版・関係する設定・条件の成否のどれが変わっても指紋が変わること、行の無い開放単位の版は {@code -1} で
 * あること、補足の code（件数）と期日では変わらないことを確かめる。
 */
class FeatureOpenFingerprintTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    private static final String NF10_CANONICAL = "fe-open-v1\nunit=NF10\nversion=-1\nstate=CLOSED\n"
            + "check=master.allowed\tSATISFIED\ncheck=scheduling.disabled\tUNSATISFIED\n";
    private static final String NF10_DIGEST = "5758cdb4e457fb0d14e23a9fa0a9508955f479c289effd8b8ed6df68cd99de32";
    private static final String CHILD_CANONICAL = "fe-open-v1\nunit=NF03_CERTIFICATION_PII\nversion=4\n"
            + "state=AUTO_CLOSED\nparent=NF03:OPEN:0\n"
            + "check=master.allowed\tSATISFIED\ncheck=parent.NF03.open\tSATISFIED\n";
    private static final String CHILD_DIGEST = "74589f6031cc14cb665f585f86371a8b652829b96e71fced059aab551985f4d5";

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();

    @Test
    void 正規形とSHA256はgolden_vectorと一致し行の無い開放単位の版はマイナス1() {
        FeatureEnablementSnapshot empty = FeatureEnablementTestSnapshots.builder(NOW).build();
        // 条件は code の昇順（評価器の並びに依らない）
        FeatureEvaluation evaluation = evaluation(Feature.NF10,
                FeatureConditionCheck.unsatisfied("scheduling.disabled", FeatureConditionCheck.Category.ADVISORY),
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null));
        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF10, empty, evaluation, null)).isEqualTo(NF10_CANONICAL);
        assertThat(FeatureOpenFingerprint.of(catalog, Feature.NF10, empty, evaluation)).isEqualTo(NF10_DIGEST);

        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF03_CERTIFICATION_PII, child(4, 0),
                childEvaluation(), null)).isEqualTo(CHILD_CANONICAL);
        assertThat(childFingerprint(child(4, 0), childEvaluation())).isEqualTo(CHILD_DIGEST);
    }

    @Test
    void 状態の版と親の状態と版と設定と条件の成否のどれが変わっても指紋が変わる() {
        Map<String, String> changed = new HashMap<>();
        changed.put("状態の版", childFingerprint(child(5, 0), childEvaluation()));
        changed.put("親の版", childFingerprint(child(4, 1), childEvaluation()));
        changed.put("条件の成否", childFingerprint(child(4, 0), evaluation(Feature.NF03_CERTIFICATION_PII,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null),
                FeatureConditionCheck.unverifiable("parent.NF03.open", FeatureConditionCheck.Category.PARENT))));
        changed.put("条件の増減", childFingerprint(child(4, 0), evaluation(Feature.NF03_CERTIFICATION_PII,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null))));
        FeatureEnablementSnapshot parentClosed = snapshot(Map.of(Feature.NF03_CERTIFICATION_PII,
                view(EnablementState.AUTO_CLOSED, 4), Feature.NF03, view(EnablementState.MANUALLY_CLOSED, 0)), Map.of());
        changed.put("親の状態", childFingerprint(parentClosed, childEvaluation()));
        FeatureEnablementSnapshot stateChanged = snapshot(Map.of(Feature.NF03_CERTIFICATION_PII,
                view(EnablementState.MANUALLY_CLOSED, 4), Feature.NF03, view(EnablementState.OPEN, 0)), Map.of());
        changed.put("状態", childFingerprint(stateChanged, childEvaluation()));

        assertThat(changed.values()).doesNotContain(CHILD_DIGEST).doesNotHaveDuplicates();

        // 関係する設定（NF07 の本人請求）は値と未設定のどちらが変わっても指紋が変わる
        FeatureEvaluation dsar = evaluation(Feature.NF07_DSAR,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null));
        String due30 = FeatureOpenFingerprint.of(catalog, Feature.NF07_DSAR, dsar(Map.of(
                FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30")), dsar);
        String due31 = FeatureOpenFingerprint.of(catalog, Feature.NF07_DSAR, dsar(Map.of(
                FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "31")), dsar);
        String unset = FeatureOpenFingerprint.of(catalog, Feature.NF07_DSAR, dsar(Map.of()), dsar);
        assertThat(List.of(due30, due31, unset)).doesNotHaveDuplicates();

        // 補足の code（件数等）と期日では変わらない
        FeatureEvaluation detail = evaluation(Feature.NF03_CERTIFICATION_PII,
                new FeatureConditionCheck("master.allowed", FeatureConditionCheck.Category.MASTER,
                        FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.SATISFIED,
                        LocalDate.of(2027, 1, 1), List.of("count=3")),
                FeatureConditionCheck.satisfied("parent.NF03.open", FeatureConditionCheck.Category.PARENT, null));
        assertThat(childFingerprint(child(4, 0), detail)).isEqualTo(CHILD_DIGEST);
    }

    private String childFingerprint(FeatureEnablementSnapshot snapshot, FeatureEvaluation evaluation) {
        return FeatureOpenFingerprint.of(catalog, Feature.NF03_CERTIFICATION_PII, snapshot, evaluation);
    }

    private static FeatureEvaluation childEvaluation() {
        return evaluation(Feature.NF03_CERTIFICATION_PII,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null),
                FeatureConditionCheck.satisfied("parent.NF03.open", FeatureConditionCheck.Category.PARENT, null));
    }

    private static FeatureEvaluation evaluation(Feature feature, FeatureConditionCheck... checks) {
        return new FeatureEvaluation(feature, FeatureEvaluationContext.Purpose.OPEN, List.of(checks), NOW);
    }

    private static FeatureEnablementSnapshot child(int version, int parentVersion) {
        return snapshot(Map.of(Feature.NF03_CERTIFICATION_PII, view(EnablementState.AUTO_CLOSED, version),
                Feature.NF03, view(EnablementState.OPEN, parentVersion)), Map.of());
    }

    private static FeatureEnablementSnapshot dsar(Map<String, String> settings) {
        return snapshot(Map.of(Feature.NF07_DSAR, view(EnablementState.CLOSED, 2)), settings);
    }

    private static FeatureEnablementSnapshot.UnitView view(EnablementState state, int version) {
        return new FeatureEnablementSnapshot.UnitView(state, version, null, null);
    }

    private static FeatureEnablementSnapshot snapshot(Map<Feature, FeatureEnablementSnapshot.UnitView> units,
                                                      Map<String, String> settings) {
        return new FeatureEnablementSnapshot(1L, NOW, NOW, true, units, settings);
    }
}
