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
    /** 閲覧可能な法人にこの入金の確定仕訳があるか（#1660。無ければ仕訳リンクを出さない）。 */
    private Boolean glEntryExists;
}