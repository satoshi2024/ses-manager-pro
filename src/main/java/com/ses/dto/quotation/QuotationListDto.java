package com.ses.dto.quotation;

import com.ses.entity.Quotation;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
public class QuotationListDto extends Quotation {
    private String customerName;
    /** 承認待ち（requested/in_review）の申請があるか。承認待ち中は編集・状態申請・削除を画面でも止める（#325）。 */
    private boolean approvalPending;
}
