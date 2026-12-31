package com.ses.dto;

import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.Invoice;
import com.ses.entity.InvoiceItem;
import com.ses.entity.Customer;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
public class InvoiceDetailDto extends Invoice {
    private Customer customer;
    private List<InvoiceItem> items;

    // 適格請求書(インボイス制度)の記載事項: 発行者情報と適用税率
    private String companyName;
    private String companyRegistrationNumber;
    private String companyAddress;
    /** 振込先（発行時点snapshot優先。旧請求書はシステム設定 company.bank-info）。印刷画面とPDFで共通に使う。 */
    private String companyBankInfo;
    /** 適用税率(パーセント表記の整数文字列。例: "10") */
    private String taxRatePercent;

    // ===== #823/#824 発行時点snapshotと税率別集計 =====
    /** 発行者snapshot（snapshot優先、無ければ法人プロフィール／legacy設定から解決）。 */
    private IssuerSnapshot issuer;
    /** 宛名snapshot（請求先担当者）。旧請求書・担当者なしは null で会社名＋御中。 */
    private AddresseeSnapshot addressee;
    /** 登録番号未設定などの発行前警告（i18nキー）。発行は止めない。 */
    private List<String> warnings;
    /** 返還請求書の元請求書番号（適格返還請求書の記載事項。NORMALは null）。 */
    private String originalInvoiceNo;
    /** 返還請求書の元取引年月日（元請求書の発行日、無ければ対象月末。NORMALは null）。 */
    private java.time.LocalDate originalTransactionDate;
    /** この請求書への返還合計（税込・負額。#858-10。返還が無ければ0） */
    private java.math.BigDecimal returnedTotal;
    /** 実効請求額（原請求額＋返還額。#858-10） */
    private java.math.BigDecimal effectiveTotal;
    /** 入金合計（amount+fee。#1145 返還時の入金振替の案内に使う） */
    private java.math.BigDecimal paidTotal;
    /** 対象外（不課税）合計。明細 EXEMPT の合計で、exemptAmount の内訳（#1682）。内訳不明時は null。 */
    private java.math.BigDecimal outOfScopeAmount;
    /** 非課税合計。明細 NONTAX の合計で、exemptAmount の内訳（#1682）。内訳不明時は null。 */
    private java.math.BigDecimal nonTaxableAmount;
}
