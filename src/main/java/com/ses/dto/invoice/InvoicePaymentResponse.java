package com.ses.dto.invoice;

import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
public class InvoicePaymentResponse {
    private Long id;
    private Long invoiceId;
    private BigDecimal amount;
    private BigDecimal fee;
    private Long bankAccountId;
    private LocalDate paidDate;
    private String remarks;
    private Integer cancelledFlag;
    private LocalDateTime cancelledAt;
    private Long cancelledBy;
    private String cancelReason;
}