package com.ses.service.ai;

import com.ses.dto.ai.MatchScore;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #834 単価の規則判定・事実文と、AI説明の矛盾検査。
 * 再現ケース（希望940,000円・案件上限900,000円を「範囲内」と説明）を固定する。
 */
class PriceVerdictGuardTest {

    @Test
    void 判定は上限超過下限未満範囲内未登録を分ける() {
        assertThat(MatchScoreCalculator.priceVerdict(
                yen(940_000), yen(900_000), yen(900_000)))
                .isEqualTo(MatchScore.PriceVerdict.ABOVE_MAX);
        assertThat(MatchScoreCalculator.priceVerdict(
                yen(400_000), yen(500_000), yen(700_000)))
                .isEqualTo(MatchScore.PriceVerdict.BELOW_MIN);
        assertThat(MatchScoreCalculator.priceVerdict(
                yen(900_000), yen(900_000), yen(900_000)))
                .isEqualTo(MatchScore.PriceVerdict.IN_RANGE);
        assertThat(MatchScoreCalculator.priceVerdict(null, yen(500_000), yen(700_000)))
                .isEqualTo(MatchScore.PriceVerdict.UNREGISTERED);
        assertThat(MatchScoreCalculator.priceVerdict(yen(600_000), null, null))
                .isEqualTo(MatchScore.PriceVerdict.UNREGISTERED);
        // 片側だけ登録の場合はその制約だけで判定する
        assertThat(MatchScoreCalculator.priceVerdict(yen(600_000), null, yen(700_000)))
                .isEqualTo(MatchScore.PriceVerdict.IN_RANGE);
        assertThat(MatchScoreCalculator.priceVerdict(yen(800_000), null, yen(700_000)))
                .isEqualTo(MatchScore.PriceVerdict.ABOVE_MAX);
    }

    @Test
    void 事実文は判定と金額と差額を確定して伝える() {
        assertThat(MatchScoreCalculator.priceVerdictFact(yen(940_000), yen(900_000), yen(900_000)))
                .isEqualTo("単価レンジ外（規則判定: 希望単価940000円は案件単価上限900000円を40000円上回る）");
        assertThat(MatchScoreCalculator.priceVerdictFact(yen(600_000), yen(500_000), yen(700_000)))
                .contains("単価レンジ内").contains("600000円").contains("500000円").contains("700000円");
        assertThat(MatchScoreCalculator.priceVerdictFact(null, yen(500_000), yen(700_000)))
                .contains("単価未登録").contains("判定できない");
    }

    @Test
    void 上限超過を範囲内と言う説明は矛盾する() {
        // #834 の実際に表示された誤説明
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "希望単価940,000円は案件単価900,000円の範囲内に収まる形で調整可能です")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "単価帯も案件の想定範囲内に収まっており、単価の面で案件要件と整合している")).isTrue();
        // 正しい説明は矛盾にしない
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "希望単価は案件単価上限をやや上回るため、単価レンジ外です")).isFalse();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "単価は範囲内に収まっていないため調整が必要です")).isFalse();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "必須スキルが充足しています")).isFalse();
    }

    @Test
    void 範囲内を範囲外や上回ると言う説明は矛盾する() {
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "希望単価は案件単価上限を上回っています")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "単価レンジ外のため調整が必要です")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "希望単価は案件単価の範囲内に収まっています")).isFalse();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "上限を超えていないため単価面の問題はありません")).isFalse();
        // 単価と無関係な「上回る」は拾わない
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "経験年数が要件を大きく上回っています")).isFalse();
    }

    @Test
    void 下限未満と未登録の矛盾も検出する() {
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.BELOW_MIN,
                "単価は範囲内に収まっています")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.BELOW_MIN,
                "希望単価は案件単価下限を下回っています")).isFalse();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.UNREGISTERED,
                "単価は範囲内です")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.UNREGISTERED,
                "単価未登録のため範囲内かは判定できません")).isFalse();
    }

    @Test
    void 単価と無関係な超過と収まるは矛盾にしない() {
        // 「超過」「収ま」は単価・金額語の近傍にあるときだけ判定する（#834 review）
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "経験年数が要件を超過しており、稼働開始も期間内に収まる見込みです")).isFalse();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.ABOVE_MAX,
                "参画期間は契約期間内に収まるため、単価調整のみが課題です")).isFalse();
        // 単価文脈の超過・収まるは引き続き検出する
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.IN_RANGE,
                "希望単価が案件上限を超過しています")).isTrue();
        assertThat(PriceVerdictGuard.contradicts(MatchScore.PriceVerdict.BELOW_MIN,
                "金額は予算内に収まる水準です")).isTrue();
    }

    private static BigDecimal yen(long value) {
        return BigDecimal.valueOf(value);
    }
}
