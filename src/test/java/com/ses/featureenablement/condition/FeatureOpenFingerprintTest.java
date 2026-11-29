package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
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
    private static final String VISIBLE_SINCE = "2027-04-01T00:00:00+09:00";
    private static final String NF10_CANONICAL = "fe-open-v1\nunit=NF10\nversion=-1\nstate=CLOSED\n"
            + "check=master.allowed\tSATISFIED\ncheck=scheduling.disabled\tUNSATISFIED\n";
    private static final String NF10_DIGEST = "5758cdb4e457fb0d14e23a9fa0a9508955f479c289effd8b8ed6df68cd99de32";
    private static final String PORTAL_CANONICAL = "fe-open-v1\nunit=NF02_CUSTOMER_PORTAL\nversion=4\n"
            + "state=AUTO_CLOSED\nparent=NF02:OPEN:0\nsetting.nf02-customer-portal.visible-since="
            + "3694c7e3fea7e9f8dd3675d15b09243d896b465ac7d124dae7d1b2ce0fb64856\n"
            + "check=master.allowed\tSATISFIED\ncheck=parent.NF02.open\tSATISFIED\n";
    private static final String PORTAL_DIGEST = "6ab8b2afbc7612456d5fdf07fc29e2cdb8df41a8be26fb0a6dd83d0a9d08c246";

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();

    @Test
    void 正規形とSHA256はgolden_vectorと一致し行の無い開放単位の版はマイナス1() {
        FeatureEnablementSnapshot empty = FeatureEnablementTestSnapshots.builder(NOW).build();
        // 条件は code の昇順（評価器の並びに依らない）
        FeatureEvaluation evaluation = evaluation(Feature.NF10,
                FeatureConditionCheck.unsatisfied("scheduling.disabled", FeatureConditionCheck.Category.ADVISORY, false),
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null));
        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF10, empty, evaluation, null)).isEqualTo(NF10_CANONICAL);
        assertThat(FeatureOpenFingerprint.of(catalog, Feature.NF10, empty, evaluation)).isEqualTo(NF10_DIGEST);

        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF02_CUSTOMER_PORTAL, portal(4, 0, VISIBLE_SINCE),
                portalEvaluation(), null)).isEqualTo(PORTAL_CANONICAL);
        assertThat(portalFingerprint(portal(4, 0, VISIBLE_SINCE), portalEvaluation())).isEqualTo(PORTAL_DIGEST);
    }

    @Test
    void 状態の版と親の状態と版と設定と条件の成否のどれが変わっても指紋が変わる() {
        Map<String, String> changed = new HashMap<>();
        changed.put("状態の版", portalFingerprint(portal(5, 0, VISIBLE_SINCE), portalEvaluation()));
        changed.put("親の版", portalFingerprint(portal(4, 1, VISIBLE_SINCE), portalEvaluation()));
        changed.put("設定の値", portalFingerprint(portal(4, 0, "2027-05-01T00:00:00+09:00"), portalEvaluation()));
        changed.put("設定の未設定", portalFingerprint(portal(4, 0, null), portalEvaluation()));
        changed.put("条件の成否", portalFingerprint(portal(4, 0, VISIBLE_SINCE), evaluation(Feature.NF02_CUSTOMER_PORTAL,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null),
                FeatureConditionCheck.unverifiable("parent.NF02.open", FeatureConditionCheck.Category.PARENT))));
        changed.put("条件の増減", portalFingerprint(portal(4, 0, VISIBLE_SINCE), evaluation(Feature.NF02_CUSTOMER_PORTAL,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null))));
        FeatureEnablementSnapshot parentClosed = snapshot(Map.of(Feature.NF02_CUSTOMER_PORTAL,
                view(EnablementState.AUTO_CLOSED, 4), Feature.NF02, view(EnablementState.MANUALLY_CLOSED, 0)), VISIBLE_SINCE);
        changed.put("親の状態", portalFingerprint(parentClosed, portalEvaluation()));
        FeatureEnablementSnapshot stateChanged = snapshot(Map.of(Feature.NF02_CUSTOMER_PORTAL,
                view(EnablementState.MANUALLY_CLOSED, 4), Feature.NF02, view(EnablementState.OPEN, 0)), VISIBLE_SINCE);
        changed.put("状態", portalFingerprint(stateChanged, portalEvaluation()));

        assertThat(changed.values()).doesNotContain(PORTAL_DIGEST).doesNotHaveDuplicates();

        // 補足の code（件数等）と期日では変わらない
        FeatureEvaluation detail = evaluation(Feature.NF02_CUSTOMER_PORTAL,
                new FeatureConditionCheck("master.allowed", FeatureConditionCheck.Category.MASTER,
                        FeatureConditionCheck.Scope.CONTINUOUS, FeatureConditionCheck.Status.SATISFIED, false,
                        LocalDate.of(2027, 1, 1), List.of("count=3")),
                FeatureConditionCheck.satisfied("parent.NF02.open", FeatureConditionCheck.Category.PARENT, null));
        assertThat(portalFingerprint(portal(4, 0, VISIBLE_SINCE), detail)).isEqualTo(PORTAL_DIGEST);
    }

    /** 署名を要する開放単位が残る間は、署名の差替え（id・版）でも指紋が変わる（署名の基盤と一緒に消す）。 */
    @Test
    void 署名を要する開放単位は署名の差替えで指紋が変わる() {
        FeatureEnablementCatalog required = FeatureEnablementTestConfiguration.catalogRequiring(Feature.NF03, "NF03_A");
        FeatureEvaluation evaluation = evaluation(Feature.NF03);
        LocalDate signed = LocalDate.of(2026, 11, 1);
        LocalDate expires = LocalDate.of(2027, 11, 1);
        FeatureEnablementSnapshot first = FeatureEnablementTestSnapshots.builder(NOW).signOff("NF03_A", 11, 0, signed, expires)
                .build();
        assertThat(FeatureOpenFingerprint.canonical(required, Feature.NF03, first, evaluation, null))
                .contains("signoff.NF03_A=11:0\n");
        String digest = FeatureOpenFingerprint.of(required, Feature.NF03, first, evaluation);
        assertThat(FeatureOpenFingerprint.of(required, Feature.NF03, FeatureEnablementTestSnapshots.builder(NOW)
                .signOff("NF03_A", 12, 0, signed, expires).build(), evaluation)).isNotEqualTo(digest);
        assertThat(FeatureOpenFingerprint.canonical(required, Feature.NF03,
                FeatureEnablementTestSnapshots.builder(NOW).build(), evaluation, null)).contains("signoff.NF03_A=-\n");
    }

    /** ENT-FE-C2: 配備の設定の指紋を持つ開放単位（NF05）だけ、その版と値を指紋に含める（計算できない時は -）。 */
    @Test
    void NF05は配備の設定の指紋を含み変われば指紋が変わる() {
        FeatureEnablementSnapshot empty = FeatureEnablementTestSnapshots.builder(NOW).build();
        FeatureEvaluation evaluation = evaluation(Feature.NF05_INBOUND,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null));
        FeatureConfigFingerprint first = new FeatureConfigFingerprint("nf05-integration-hub-inbound-v2", "a".repeat(64));
        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF05_INBOUND, empty, evaluation, first)).isEqualTo(
                "fe-open-v1\nunit=NF05_INBOUND\nversion=-1\nstate=CLOSED\nconfig=nf05-integration-hub-inbound-v2:"
                        + "a".repeat(64) + "\ncheck=master.allowed\tSATISFIED\n");
        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF05_INBOUND, empty, evaluation, null))
                .contains("\nconfig=-\n");
        assertThat(FeatureOpenFingerprint.of(catalog, Feature.NF05_INBOUND, empty, evaluation, first))
                .isNotEqualTo(FeatureOpenFingerprint.of(catalog, Feature.NF05_INBOUND, empty, evaluation,
                        new FeatureConfigFingerprint("nf05-integration-hub-inbound-v2", "b".repeat(64))))
                .isNotEqualTo(FeatureOpenFingerprint.of(catalog, Feature.NF05_INBOUND, empty, evaluation));
        assertThat(FeatureOpenFingerprint.canonical(catalog, Feature.NF10, empty, evaluation(Feature.NF10), first))
                .as("持たない開放単位には入れない").doesNotContain("config=");
    }

    private String portalFingerprint(FeatureEnablementSnapshot snapshot, FeatureEvaluation evaluation) {
        return FeatureOpenFingerprint.of(catalog, Feature.NF02_CUSTOMER_PORTAL, snapshot, evaluation);
    }

    private static FeatureEvaluation portalEvaluation() {
        return evaluation(Feature.NF02_CUSTOMER_PORTAL,
                FeatureConditionCheck.satisfied("master.allowed", FeatureConditionCheck.Category.MASTER, null),
                FeatureConditionCheck.satisfied("parent.NF02.open", FeatureConditionCheck.Category.PARENT, null));
    }

    private static FeatureEvaluation evaluation(Feature feature, FeatureConditionCheck... checks) {
        return new FeatureEvaluation(feature, FeatureEvaluationContext.Purpose.OPEN, List.of(checks), NOW);
    }

    private static FeatureEnablementSnapshot portal(int version, int parentVersion, String visibleSince) {
        return snapshot(Map.of(Feature.NF02_CUSTOMER_PORTAL, view(EnablementState.AUTO_CLOSED, version),
                Feature.NF02, view(EnablementState.OPEN, parentVersion)), visibleSince);
    }

    private static FeatureEnablementSnapshot.UnitView view(EnablementState state, int version) {
        return new FeatureEnablementSnapshot.UnitView(state, version, LocalDate.MAX, null, null);
    }

    private static FeatureEnablementSnapshot snapshot(Map<Feature, FeatureEnablementSnapshot.UnitView> units,
                                                      String visibleSince) {
        return new FeatureEnablementSnapshot(1L, NOW, NOW, true, units, visibleSince == null ? Map.of()
                : Map.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE, visibleSince), Map.of(), Map.of());
    }
}
