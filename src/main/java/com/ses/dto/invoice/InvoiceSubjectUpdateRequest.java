package com.ses.dto.invoice;

import lombok.Data;

/** 件名・備考の更新（#824）。未送付・無入金の請求書だけが対象。空文字はクリアとして扱う。 */
@Data
public class InvoiceSubjectUpdateRequest {
    private String subject;
    private String remarks;
}
