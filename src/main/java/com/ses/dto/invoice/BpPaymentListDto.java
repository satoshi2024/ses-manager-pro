package com.ses.dto.invoice;

import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;

@Data
public class BpPaymentListDto {
    private Long id;
    private Long workRecordId;
    /** 画面を開いた時の版。税の保存で、ほかの人の変更を上書きしないために送り返す（#1902）。 */
    private Integer version;
    private String workMonth;
    private String engineerName;
    private String projectName;
    private BigDecimal amount;
    private BigDecimal taxRate;
    private BigDecimal taxAmount;
    private BigDecimal taxInclusiveAmount;
    private Integer taxConfirmedFlag;
    private Integer taxAmountFromInvoice;
    private LocalDate serviceEndDate;
    private String invoiceRegNoSnapshot;
    private Integer invoiceRegisteredFlag;
    private BigDecimal deductibleRatio;
    private Integer transitionalMeasureFlag;
    private Integer companyBearsPaymentFlag;
    private Long paidBankAccountId;
    private BigDecimal bankTransferFee;
    private String status;
    private LocalDate paidDate;
    private Integer layerOrder;
    private String payeeCompanyName;
    private Long parentPaymentId;
    /** 閲覧可能な法人にこのBP支払の確定仕訳があるか（#1660。無ければ仕訳リンクを出さない）。 */
    private Boolean glEntryExists;
}
