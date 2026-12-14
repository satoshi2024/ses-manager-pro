package com.ses.dto.crm;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 商機の基本項目登録・更新リクエスト。stage変更は専用APIを利用する。 */
@Data
public class OpportunitySaveRequest {
    private Long id;
    @NotNull(message = "error.opportunity.validation.customerRequired")
    private Long customerId;
    @NotBlank(message = "error.opportunity.validation.titleRequired")
    @Size(max = 200, message = "error.opportunity.validation.titleTooLong")
    private String title;
    private String expectedStartMonth;
    @Min(value = 1, message = "error.opportunity.validation.durationMonthsMin")
    private Integer durationMonths;
    @Min(value = 1, message = "error.opportunity.validation.requiredCountMin")
    private Integer requiredCount;
    @DecimalMin(value = "0", message = "error.opportunity.validation.unitPriceNegative")
    private BigDecimal unitPrice;
    @DecimalMin(value = "0", message = "error.opportunity.validation.expectedAmountNegative")
    private BigDecimal expectedAmount;
    @Min(value = 0, message = "error.opportunity.probabilityInvalid")
    @Max(value = 100, message = "error.opportunity.probabilityInvalid")
    private Integer probability;
    private String probabilityOverrideReason;
    private Long ownerUserId;
    private LocalDate nextActionDate;
    private String competitor;
    private Integer version;
}
