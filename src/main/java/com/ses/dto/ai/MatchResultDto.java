package com.ses.dto.ai;

import lombok.Data;

/**
 * AIマッチング結果DTO
 */
@Data
public class MatchResultDto {
    private Long projectId;
    private String projectName;
    private Integer score;
    /** 総合点の内訳（#1849）。画面に配点と得点を出し、同点でも理由が分かるようにする。 */
    private java.util.List<ScoreItem> scoreBreakdown;
    private String reason;
    private String sellingPoints;
    /**
     * 理由・アピールポイントが AI の説明か（#724 AI-04）。
     * true=AI の説明、false=規則の理由（AI 未許可・AI 失敗時は理由末尾に「AI の説明なし」の印が付く場合がある）。
     * スコアと順位は常に規則スコアであり、この値で変わらない。
     */
    private Boolean aiExplanationAvailable;
    
    // 逆方向マッチング（案件→要員）用
    private Long engineerId;
    private String engineerName;
    private Integer proposedPrice;
    
    // 外部要員（BP）の場合
    private Long bpAvailabilityId;
    private Boolean isExternalBp;
    private Long runId;
    private Long itemId;
    private String traceId;

    /** 内訳の1項目。code は must / nice / price / date。 */
    public record ScoreItem(String code, int score, int max) {
    }
}
