package com.ses.featureenablement.service;

import com.ses.featureenablement.condition.FeatureConditionCheck;

import java.util.List;

/**
 * 開く操作の結果（ENT-FE-C1）。{@code CONTENT_CHANGED}・{@code CONDITIONS_UNSATISFIED} は 409 だが、世代の行の lock の直後の失効の先行の
 * 閉鎖を commit してから返すため、例外ではなく結果の値で返す（controller が 409 にし、成り立たない条件を添える）。
 *
 * @param outcome 結果
 * @param state   開いた後の開放状態（{@code OPENED} の時。NF05 は {@code OPEN_PENDING_RESTART}）
 * @param version 開いた後の版（{@code OPENED} の時）
 * @param failing 成り立たない条件（{@code CONDITIONS_UNSATISFIED} の時）
 * @param reference 開けなかった時の、log の条件の code を追える番号（{@link FeatureConditionTrace}。開いた時は null）
 */
public record FeatureEnablementOpenResult(Outcome outcome, String state, int version, List<FeatureConditionCheck> failing,
                                          String reference) {

    public FeatureEnablementOpenResult {
        failing = failing == null ? List.of() : List.copyOf(failing);
    }

    /** 結果の種類と、409 にする時の message key。 */
    public enum Outcome {
        OPENED(null),
        /** 画面で確かめた内容（版・操作の指紋）と違う。 */
        CONTENT_CHANGED("error.featureEnablement.contentChanged"),
        /** 条件が成り立たない。 */
        CONDITIONS_UNSATISFIED("error.featureEnablement.conditionsUnsatisfied");

        private final String messageKey;

        Outcome(String messageKey) {
            this.messageKey = messageKey;
        }

        public String messageKey() {
            return messageKey;
        }
    }

    static FeatureEnablementOpenResult openedAs(String state, int version) {
        return new FeatureEnablementOpenResult(Outcome.OPENED, state, version, List.of(), null);
    }

    static FeatureEnablementOpenResult contentChanged(String reference) {
        return new FeatureEnablementOpenResult(Outcome.CONTENT_CHANGED, null, 0, List.of(), reference);
    }

    static FeatureEnablementOpenResult unsatisfied(List<FeatureConditionCheck> failing, String reference) {
        return new FeatureEnablementOpenResult(Outcome.CONDITIONS_UNSATISFIED, null, 0, failing, reference);
    }

    public boolean opened() {
        return outcome == Outcome.OPENED;
    }
}
