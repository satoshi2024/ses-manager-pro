package com.ses.service.dispatch;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 2号措置の結果の判定（#1112・#1113）。自由文の部分一致で数えないこと。 */
class EmploymentStabilityOutcomeTest {

    @Test
    void 就業しただけを就業人数に数える() {
        assertThat(EmploymentStabilityOutcome.isStarted("就業した")).isTrue();
        assertThat(EmploymentStabilityOutcome.isStarted("就業しなかった")).isFalse();
        // #1113: 「就業」を含む自由文を数えない
        assertThat(EmploymentStabilityOutcome.isStarted("就業に至らなかった")).isFalse();
        assertThat(EmploymentStabilityOutcome.isStarted("新しい派遣先で就業する予定")).isFalse();
        assertThat(EmploymentStabilityOutcome.isStarted(null)).isFalse();
        assertThat(EmploymentStabilityOutcome.isStarted("")).isFalse();
    }

    @Test
    void 旧完全一致値だけ互換で受け入れる() {
        assertThat(EmploymentStabilityOutcome.isStarted("就業")).isTrue();
        assertThat(EmploymentStabilityOutcome.isDecidable("就業")).isTrue();
        assertThat(EmploymentStabilityOutcome.isDecidable("就業に至らなかった")).isTrue();
        assertThat(EmploymentStabilityOutcome.isDecidable("就業した")).isTrue();
        assertThat(EmploymentStabilityOutcome.isDecidable("就業しなかった")).isTrue();
        // 未入力と自由文は判定できず不足一覧へ
        assertThat(EmploymentStabilityOutcome.isDecidable(null)).isFalse();
        assertThat(EmploymentStabilityOutcome.isDecidable("就業する予定")).isFalse();
    }

    @Test
    void 保存時に旧値を確定値へ寄せる() {
        assertThat(EmploymentStabilityOutcome.normalizeForSave("就業")).isEqualTo("就業した");
        assertThat(EmploymentStabilityOutcome.normalizeForSave("就業に至らなかった"))
                .isEqualTo("就業しなかった");
        assertThat(EmploymentStabilityOutcome.normalizeForSave("就業した")).isEqualTo("就業した");
        assertThat(EmploymentStabilityOutcome.normalizeForSave(null)).isNull();
        assertThat(EmploymentStabilityOutcome.isCanonical("就業した")).isTrue();
        assertThat(EmploymentStabilityOutcome.isCanonical("就業")).isFalse();
        assertThat(EmploymentStabilityOutcome.isCanonical("就業する予定")).isFalse();
    }
}
