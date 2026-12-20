package com.ses.dto.ai;

import lombok.Data;
import java.math.BigDecimal;

/**
 * 提案下書きDTO
 */
@Data
public class ProposalDraftDto {
    /** 提案メール本文 */
    private String emailText;
    /** マッチング理由 */
    private String matchReason;
    /** アピールポイント */
    private String sellingPoints;
    /** 規則マッチスコア (0-100)。AI応答の値ではなくサーバーの規則計算値（#724 AI-02） */
    private BigDecimal matchScore;
    private String traceId;
    private Long itemId;
    private Long runId;
}
