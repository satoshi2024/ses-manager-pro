package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;

import java.util.List;
import java.util.Set;

/**
 * 開放単位の条件の評価器（design §4.2）。起動時検査の class に実装させ、{@code validate} が使っている検査の method をそのまま呼ぶ
 * （条件の写しを作らない。design §4.4 の PR #130 の形）。DB へは書かない。例外は {@link FeatureConditionRegistry} が
 * {@code UNVERIFIABLE}（{@code evaluator.unverifiable[<名前>]}）にする。
 */
public interface FeatureConditionEvaluator {

    /** 受け持つ開放単位。 */
    Set<Feature> features();

    /** 条件を評価する。 */
    List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context);

    /**
     * 外部への検査（Journal の権限の再検査・truststore の読取り等）の結果を、世代の行の lock を取る前に新しくする（review rb-fe-c
     * P2-6。design §4.2 の {@code remoteChecksAllowed}）。開く操作は lock の前にこれを呼び、lock を持つ transaction の中では
     * {@code remoteChecksAllowed=false} で最後の結果だけを読む。外部の検査を持つ評価器（段階 C の NF07、段階 D の NF05 等）は必ず
     * ここで行い、{@link #evaluate} の中で lock を持ったまま外部を待たない。例外は呼出し側が無視する（評価が最後の結果で判定する）。
     */
    default void refreshRemote(Feature feature) {
    }

    /**
     * 開く操作・内容の確認の評価（{@code FeatureEnablementCatalog.hasConfigFingerprint} の開放単位の評価器だけ。ENT-FE-C2・C2b）。条件・
     * 確認画面に出す配備の設定・その指紋を、同じ1回の読取り（外部への検査を許さない評価では、lock の前の {@link #refreshRemote} で読んだ
     * もの）から作る。配備の設定を作れなければ {@link Opening#configuration()} は null（registry がその条件を成り立たないものとする）。
     */
    default Opening evaluateOpening(Feature feature, FeatureEvaluationContext context) {
        return new Opening(evaluate(feature, context), null);
    }

    /**
     * 開く操作・内容の確認の評価の結果。
     *
     * @param checks        条件
     * @param configuration 配備の設定（作れない・持たないなら null）
     */
    record Opening(List<FeatureConditionCheck> checks, FeatureConfiguration configuration) {
    }

    /** 開く前の確認画面に出す今の状態（条件ではない。DB へは書かない。例外は registry が無視する）。 */
    default List<FeatureOpeningInformation> openingInformation(Feature feature, FeatureEvaluationContext context) {
        return List.of();
    }

    /**
     * この process では判定せず、他の process に任せる開放単位か（開いている間の評価だけ）。true の間、この process は自動閉鎖・評価できない
     * 状態の記録・回復のどれも書かない（自分の旧い配備の設定で、全ての process が共有する開放状態を変えない。ENT-FE-C2b の P3-9）。
     */
    default boolean judgedElsewhere(Feature feature, FeatureEvaluationContext context) {
        return false;
    }

    /** 理由の code に使う評価器の名前（固定の文字列。既定は class の単純名）。 */
    default String evaluatorName() {
        return getClass().getSimpleName();
    }
}
