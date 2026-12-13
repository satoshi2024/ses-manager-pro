package com.ses.dto.portal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 顧客ポータル CSAT回答作成リクエスト
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalCsatCreateRequest {

    @NotNull(message = "error.portal.serviceDesk.csatScoreRequired")
    @Min(value = 1, message = "error.portal.serviceDesk.csatScoreMin")
    @Max(value = 5, message = "error.portal.serviceDesk.csatScoreMax")
    private Integer score;

    private String feedbackComment;
}
