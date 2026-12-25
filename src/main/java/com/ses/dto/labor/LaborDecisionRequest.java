package com.ses.dto.labor;

import lombok.Data;

import java.time.LocalDate;

/** 更新判断の記録（#1259）。 */
@Data
public class LaborDecisionRequest {
    private Long laborConditionId;
    /** RENEW / NOT_RENEW / UNDER_REVIEW */
    private String decision;
    private String workerWish;
    private LocalDate notifiedDate;
    private String notifiedMethod;
    private String reason;
    private Long assigneeUserId;
    private LocalDate nonRenewalNoticeDate;
    private LocalDate certificateRequestedDate;
    private LocalDate certificateDeliveredDate;
    /** RESET / CONTINUOUS（クーリングのHR判断） */
    private String coolingJudgment;
    private String coolingJudgmentDetail;
    private Integer version;
}
