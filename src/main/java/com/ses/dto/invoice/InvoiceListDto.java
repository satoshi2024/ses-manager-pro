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

    public static InvoiceListDto from(Invoice invoice, String customerName) {
        InvoiceListDto dto = new InvoiceListDto();
        BeanUtils.copyProperties(invoice, dto);
        dto.setCustomerName(customerName);
        return dto;
    }
}
