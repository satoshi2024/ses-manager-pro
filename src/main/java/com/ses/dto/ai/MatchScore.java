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
    private int priceScore;
    private int dateScore;
    /** 希望単価と案件単価レンジの両方が登録されているか（#724 AI-10: 未登録を「レンジ外」と表示しないため）。 */
    private boolean priceRegistered;
    /** 登録済み単価が案件レンジ内か（未登録時は false。表示は {@link #priceRegistered} と併せて判定する）。 */
    private boolean priceInRange;
}
