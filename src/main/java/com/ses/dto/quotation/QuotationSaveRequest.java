package com.ses.dto.quotation;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class QuotationSaveRequest {
    @NotNull(message = "error.quotation.validation.customerRequired")
    private Long customerId;

    private Long projectId;
    private Long engineerId;
    private Long proposalId;

    @NotBlank(message = "error.quotation.validation.titleRequired")
    @Size(max = 200, message = "error.quotation.validation.titleTooLong")
    private String title;

    @NotNull(message = "error.quotation.validation.unitPriceRequired")
    @PositiveOrZero(message = "error.quotation.validation.unitPriceNegative")
    @Digits(integer = 10, fraction = 0, message = "error.quotation.validation.unitPriceDigits")
    private BigDecimal unitPrice;

    @PositiveOrZero(message = "error.quotation.validation.settlementMinNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMinDigits")
    private BigDecimal settlementHoursMin;

    @PositiveOrZero(message = "error.quotation.validation.settlementMaxNegative")
    @Digits(integer = 4, fraction = 1, message = "error.quotation.validation.settlementMaxDigits")
    private BigDecimal settlementHoursMax;

    private LocalDate validUntil;

    @Size(max = 500, message = "error.quotation.validation.remarksTooLong")
    private String remarks;
}
