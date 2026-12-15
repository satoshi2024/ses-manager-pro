package com.ses.dto.crm;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 商機ステージ変更リクエスト。versionは競合検知用に任意指定できる。 */
@Data
public class OpportunityStageChangeRequest {
    @NotBlank(message = "ステージは必須です")
    private String stage;

    /** t_opportunity.lost_reason は VARCHAR(500)。 */
    @Size(max = 500, message = "error.opportunity.lostReasonTooLong")
    private String lostReason;

    @NotNull
    private Integer version;
}
