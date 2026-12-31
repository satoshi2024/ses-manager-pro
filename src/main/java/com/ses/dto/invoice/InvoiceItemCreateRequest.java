package com.ses.dto.invoice;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 請求書への手入力行（#824）。立替（EXPENSE、税区分の既定は対象外）と
 * 値引き・調整（ADJUST、既定は10%）だけを受け付け、基本／超過／控除行は生成時のみ作る。
 * 金額は数量×単価（円未満切捨て）でサーバ側が確定する。
 */
@Data
public class InvoiceItemCreateRequest {
    /** EXPENSE / ADJUST。省略時は EXPENSE。 */
    private String lineType;
    private String itemName;
    private String detailText;
    private BigDecimal quantity;
    private String unit;
    private BigDecimal unitPrice;
    /** 10 / 8R / EXEMPT（対象外・不課税）/ NONTAX（非課税）。省略時は行種別の既定。 */
    private String taxCategory;
}
