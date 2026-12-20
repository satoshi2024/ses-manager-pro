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
    /** 同じ見積から作成した契約（ドラフト含む）が既にあるか。ある場合は「契約ドラフト生成を申請」を出さない（#762）。 */
    private boolean contractExists;
    /** 月額税抜合計（明細合計。明細が無い旧データは親単価 / #825）。 */
    private java.math.BigDecimal monthlyTotalExclTax;
}
