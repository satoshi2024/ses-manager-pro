package com.ses.dto.ai;

import lombok.Data;
import java.util.ArrayList;
import java.util.List;

/**
 * マッチングスコア結果
 */
@Data
public class MatchScore {
    private int totalScore;
    private double mustCoverage;
    private List<Long> matchedMustIds = new ArrayList<>();
    private List<Long> missingMustIds = new ArrayList<>();
    private List<Long> matchedNiceIds = new ArrayList<>();
    private List<Long> missingNiceIds = new ArrayList<>();
    private boolean isExcluded;
    private int mustScore;
    private int niceScore;
    private int priceScore;
    private int dateScore;
    /** 希望単価と案件単価レンジの両方が登録されているか（#724 AI-10: 未登録を「レンジ外」と表示しないため）。 */
    private boolean priceRegistered;
    /** 登録済み単価が案件レンジ内か（未登録時は false。表示は {@link #priceRegistered} と併せて判定する）。 */
    private boolean priceInRange;
    /** 単価の規則判定（#834）。AI説明へ事実として渡し、説明が判定と矛盾しないか後処理で確かめる。 */
    private PriceVerdict priceVerdict = PriceVerdict.UNREGISTERED;

    /** 希望単価と案件単価レンジの規則判定。方向（上限超過／下限未満）まで分ける。 */
    public enum PriceVerdict {
        /** レンジ内（片側だけ登録の場合はその制約を満たす）。 */
        IN_RANGE,
        /** 希望単価が案件単価上限を上回る。 */
        ABOVE_MAX,
        /** 希望単価が案件単価下限を下回る。 */
        BELOW_MIN,
        /** 希望単価または案件レンジが未登録で判定できない。 */
        UNREGISTERED
    }
}
