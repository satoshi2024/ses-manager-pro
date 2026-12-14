package com.ses.dto.invoice;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 受信デジタルインボイス詳細（#409）。発行元・金額は受領XMLから読み取る。 */
@Data
@Builder
public class InboundInvoiceDetailDto {
    private Long id;
    /** 請求書番号（受領電文の messageId に格納されている） */
    private String invoiceNumber;
    private String providerMessageId;
    private LocalDateTime receivedAt;
    private String status;
    private String matchStatus;
    private String supplierName;
    private BigDecimal amount;
    private LocalDate issueDate;
    private boolean xmlAvailable;
}
