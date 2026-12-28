package com.ses.dto.invoice;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class InvoicePaymentCreateRequest {
    @NotNull(message = "{error.invoice.paymentDateRequired}")
    private LocalDate paidDate;

    @NotNull(message = "{error.invoice.paymentAmountInvalid}")
    @Digits(integer = 10, fraction = 0, message = "{error.invoice.paymentAmountInvalid}")
    private BigDecimal amount;

    @Digits(integer = 10, fraction = 0, message = "{error.invoice.paymentAmountInvalid}")
    private BigDecimal fee;

    /** 入金口座ID（任意。未指定時は法人の既定口座）。 */
    private Long bankAccountId;

    @Size(max = 300, message = "{validation.maxLength}")
    private String remarks;
}