package com.ses.dto.invoice;

import com.ses.entity.Invoice;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.beans.BeanUtils;

/** 請求書一覧の1行。顧客IDだけでは宛先が分からないため顧客名を添える（#252）。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class InvoiceListDto extends Invoice {
    private String customerName;
    /** 返還請求書が発行済みか（一覧で返還ボタンを出さないため）。 */
    private boolean returned;
    /** この請求書への返還合計（税込・負額。返還が無ければ0。#999） */
    private java.math.BigDecimal returnedTotal;
    /** 実効請求額（原請求額＋返還額）。入金モーダルの残高はこれから数える（#999）。 */
    private java.math.BigDecimal effectiveTotal;
    /** 最新の請求書送付メールの状態（QUEUED/SENT/FAILED/DRY_RUN。送付メールが無ければnull。#1266）。 */
    private String deliveryStatus;
    /** 閲覧可能な法人にこの請求書の確定仕訳があるか（#1660。無ければ仕訳リンクを出さない）。 */
    private Boolean glEntryExists;

    public static InvoiceListDto from(Invoice invoice, String customerName) {
        InvoiceListDto dto = new InvoiceListDto();
        BeanUtils.copyProperties(invoice, dto);
        dto.setCustomerName(customerName);
        return dto;
    }
}
