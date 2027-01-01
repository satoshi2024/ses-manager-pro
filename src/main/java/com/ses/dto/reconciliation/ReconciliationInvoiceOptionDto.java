package com.ses.dto.reconciliation;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 入金消込の手動選択肢（#422）。
 * 入金済・残高0の請求書は含めず、顧客名・残高で判別できる項目だけを返す。
 */
public record ReconciliationInvoiceOptionDto(
        Long invoiceId,
        String invoiceNo,
        String customerName,
        String billingMonth,
        String status,
        BigDecimal balance,
        LocalDate dueDate,
        /** 顧客の会社名カナが未登録か（#1712。振込名義と照合できないことを画面で知らせる） */
        boolean customerNameKanaMissing) {
}
