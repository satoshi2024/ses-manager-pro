package com.ses.dto.crm;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Pattern;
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
    @Pattern(regexp = "^$|^\\d{4}-(0[1-9]|1[0-2])$", message = "error.opportunity.expectedStartMonthInvalid")
    private String expectedStartMonth;
    @Min(value = 1, message = "error.opportunity.validation.durationMonthsMin")
    private Integer durationMonths;
    @Min(value = 1, message = "error.opportunity.validation.requiredCountMin")
    private Integer requiredCount;
    /** t_opportunity.unit_price は DECIMAL(12,0)。桁超過をDB例外(500)にしない（#542）。 */
    @DecimalMin(value = "0", message = "error.opportunity.validation.unitPriceNegative")
    @Digits(integer = 12, fraction = 0, message = "error.opportunity.validation.unitPriceDigits")
    private BigDecimal unitPrice;
    /** t_opportunity.expected_amount は DECIMAL(14,0)。 */
    @DecimalMin(value = "0", message = "error.opportunity.validation.expectedAmountNegative")
    @Digits(integer = 14, fraction = 0, message = "error.opportunity.validation.expectedAmountDigits")
    private BigDecimal expectedAmount;
    @Min(value = 0, message = "error.opportunity.probabilityInvalid")
    @Max(value = 100, message = "error.opportunity.probabilityInvalid")
    private Integer probability;
    @Size(max = 500, message = "error.opportunity.validation.overrideReasonTooLong")
    private String probabilityOverrideReason;
    private Long ownerUserId;
    private LocalDate nextActionDate;
    @Size(max = 500, message = "error.opportunity.validation.competitorTooLong")
    private String competitor;
    private Integer version;
}
