package com.ses.dto.invoice;

import lombok.Data;

/** 返還請求書の発行（#824）。件名・備考は省略可（省略時は原請求書から引き継ぐ）。 */
@Data
public class InvoiceReturnRequest {
    private String subject;
    private String remarks;
}
