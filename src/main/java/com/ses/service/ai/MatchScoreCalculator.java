package com.ses.service.ai;

import com.ses.dto.ai.MatchScore;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.Set;

/**
 * ルールベース採点エンジン
 */
public final class MatchScoreCalculator {

    private MatchScoreCalculator() {}

    /**
     * 要員と案件のマッチスコアを計算する
     *
     * @param mustSkillIds     案件の必須スキルID
     * @param niceSkillIds     案件の尚可スキルID
     * @param engineerSkillIds 要員の保有スキルID
     * @param priceMin         案件単価下限(円, null=下限なし)
     * @param priceMax         案件単価上限(円, null=上限なし)
     * @param expectedPrice    要員希望単価(円)
     * @param projectStart     案件開始予定日
     * @param availableDate    要員稼動可能日
     * @return 採点結果
     */
    public static MatchScore calculate(Set<Long> mustSkillIds, Set<Long> niceSkillIds,
                                       Set<Long> engineerSkillIds, BigDecimal priceMin, BigDecimal priceMax,
                                       BigDecimal expectedPrice, LocalDate projectStart, LocalDate availableDate) {

        MatchScore result = new MatchScore();
        if (mustSkillIds == null) mustSkillIds = Collections.emptySet();
        if (niceSkillIds == null) niceSkillIds = Collections.emptySet();
        if (engineerSkillIds == null) engineerSkillIds = Collections.emptySet();

        // 1. 必須スキル (50点)
        int mustScore;
        if (mustSkillIds.isEmpty()) {
            mustScore = 50;
            result.setMustCoverage(1.0);
        } else {
            for (Long id : mustSkillIds) {
                if (engineerSkillIds.contains(id)) {
                    result.getMatchedMustIds().add(id);
                } else {
                    result.getMissingMustIds().add(id);
                }
            }
            result.setMustCoverage((double) result.getMatchedMustIds().size() / mustSkillIds.size());
            mustScore = (int) Math.round(result.getMustCoverage() * 50);
        }

        if (result.getMustCoverage() < 0.5) {
            result.setExcluded(true);
        }

        // 2. 尚可スキル (20点)
        int niceScore;
        if (niceSkillIds.isEmpty()) {
            niceScore = 20;
        } else {
            for (Long id : niceSkillIds) {
                if (engineerSkillIds.contains(id)) {
                    result.getMatchedNiceIds().add(id);
                } else {
                    result.getMissingNiceIds().add(id);
                }
            }
            double niceCoverage = (double) result.getMatchedNiceIds().size() / niceSkillIds.size();
            niceScore = (int) Math.round(niceCoverage * 20);
        }

        // 3. 単価 (20点)
        // 単価は全て「円」で受け取る（t_project.unit_price_min/max・t_engineer.expected_unit_price の
        // 実際の格納単位。画面も円で入出力する）。減点は「1万円の乖離につき2点」で、乖離10万円で0点。
        int priceScore;
        // #724 AI-10: 理由表示（範囲内／範囲外／単価未登録）の判定材料を残す。
        // 乖離が1万円未満だと減点0で priceScore=20 になるため、スコアだけでは範囲内か判別できない。
        boolean priceRegistered = expectedPrice != null && (priceMin != null || priceMax != null);
        boolean priceInRange = priceRegistered
                && (priceMin == null || expectedPrice.compareTo(priceMin) >= 0)
                && (priceMax == null || expectedPrice.compareTo(priceMax) <= 0);
        result.setPriceRegistered(priceRegistered);
        result.setPriceInRange(priceInRange);
        result.setPriceVerdict(priceVerdict(expectedPrice, priceMin, priceMax));
        if (!priceRegistered) {
            priceScore = 10;
        } else if (priceMin != null && expectedPrice.compareTo(priceMin) < 0) {
            priceScore = scoreFromGap(priceMin.subtract(expectedPrice));
        } else if (priceMax != null && expectedPrice.compareTo(priceMax) > 0) {
            priceScore = scoreFromGap(expectedPrice.subtract(priceMax));
        } else {
            // 範囲内。上限/下限の片側しか設定されていない場合、未設定側は制約なしとして扱う。
            priceScore = 20;
        }
        result.setPriceScore(priceScore);

        // 4. 稼働可能日 (10点)
        int dateScore = 0;
        if (projectStart == null || availableDate == null) {
            dateScore = 5;
        } else {
            if (!availableDate.isAfter(projectStart)) {
                dateScore = 10;
            } else {
                long daysLate = ChronoUnit.DAYS.between(projectStart, availableDate);
                if (daysLate <= 30) {
                    dateScore = 5;
                } else {
                    dateScore = 0;
                }
            }
        }
        result.setDateScore(dateScore);

        result.setMustScore(mustScore);
        result.setNiceScore(niceScore);
        result.setTotalScore(mustScore + niceScore + priceScore + dateScore);

        return result;
    }

    /**
     * 希望単価と案件単価レンジの規則判定（#834）。採点・理由表示・AI説明への事実提示で
     * 同じ判定を使うため、ここを唯一の判定にする。片側だけ登録の場合はその制約だけで判定する。
     */
    public static MatchScore.PriceVerdict priceVerdict(BigDecimal expectedPrice,
                                                       BigDecimal priceMin, BigDecimal priceMax) {
        if (expectedPrice == null || (priceMin == null && priceMax == null)) {
            return MatchScore.PriceVerdict.UNREGISTERED;
        }
        if (priceMax != null && expectedPrice.compareTo(priceMax) > 0) {
            return MatchScore.PriceVerdict.ABOVE_MAX;
        }
        if (priceMin != null && expectedPrice.compareTo(priceMin) < 0) {
            return MatchScore.PriceVerdict.BELOW_MIN;
        }
        return MatchScore.PriceVerdict.IN_RANGE;
    }

    /**
     * AI説明へ渡す単価判定の事実文（#834）。数値の大小比較をAIに任せず、
     * 規則判定と金額・差額を確定した文で提示する。
     */
    public static String priceVerdictFact(BigDecimal expectedPrice,
                                          BigDecimal priceMin, BigDecimal priceMax) {
        return switch (priceVerdict(expectedPrice, priceMin, priceMax)) {
            case ABOVE_MAX -> "単価レンジ外（計算結果: 希望単価" + yen(expectedPrice)
                    + "は案件単価上限" + yen(priceMax) + "を"
                    + yen(expectedPrice.subtract(priceMax)) + "上回る）";
            case BELOW_MIN -> "単価レンジ外（計算結果: 希望単価" + yen(expectedPrice)
                    + "は案件単価下限" + yen(priceMin) + "を"
                    + yen(priceMin.subtract(expectedPrice)) + "下回る）";
            case IN_RANGE -> "単価レンジ内（計算結果: 希望単価" + yen(expectedPrice) + "は"
                    + (priceMin != null && priceMax != null
                            ? "案件単価" + yen(priceMin) + "から" + yen(priceMax) + "の範囲内"
                            : priceMax != null
                                    ? "案件単価上限" + yen(priceMax) + "以下"
                                    : "案件単価下限" + yen(priceMin) + "以上")
                    + "）";
            case UNREGISTERED -> "単価未登録（計算結果: 希望単価または案件単価が未登録のため"
                    + "範囲内か判定できない）";
        };
    }

    private static String yen(BigDecimal value) {
        return value == null ? "未登録" : value.stripTrailingZeros().toPlainString() + "円";
    }

    /** 希望単価が案件レンジから外れた額(円)を20点満点の単価スコアへ変換する（1万円につき2点減点）。 */
    private static int scoreFromGap(BigDecimal gapYen) {
        int penalty = gapYen.divide(TEN_THOUSAND, 0, java.math.RoundingMode.DOWN)
                .multiply(BigDecimal.valueOf(2))
                .min(BigDecimal.valueOf(20))
                .intValue();
        return Math.max(0, 20 - penalty);
    }

    /** 単価スコアの減点単位（1万円）。 */
    private static final BigDecimal TEN_THOUSAND = new BigDecimal("10000");
}
