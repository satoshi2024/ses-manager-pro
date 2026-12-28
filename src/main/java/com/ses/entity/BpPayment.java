package com.ses.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("t_bp_payment")
public class BpPayment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long workRecordId;
    private Integer layerOrder;
    private String payeeCompanyName;
    private Long bpCompanyId;
    private String bpCompanyNameSnapshot;
    private String termsSnapshotJson;
    private Long parentPaymentId;
    private BigDecimal amount;
    /** 消費税率（NULL=未確認、#1571）。 */
    private BigDecimal taxRate;
    /** 消費税額（相手請求書額優先、NULL=未確認）。 */
    private BigDecimal taxAmount;
    /** 税込額（税抜額+消費税額）。 */
    private BigDecimal taxInclusiveAmount;
    /** 1=税確認済 / 0=未確認（既存行は推測しない）。 */
    private Integer taxConfirmedFlag;
    /** 1=届いた請求書の税額を採用。 */
    private Integer taxAmountFromInvoice;
    /** 役務提供終了日（経過措置割合の判定日）。 */
    private LocalDate serviceEndDate;
    /** 計上時点の適格請求書登録番号スナップショット。 */
    private String invoiceRegNoSnapshot;
    /** 1=登録あり / 0=登録なし / NULL=未確認。 */
    private Integer invoiceRegisteredFlag;
    /** 仕入税額控除割合。 */
    private BigDecimal deductibleRatio;
    /** 1=経過措置適用印。 */
    private Integer transitionalMeasureFlag;
    /** 1=自社支払（2階層目以降は初期値0）。 */
    private Integer companyBearsPaymentFlag;
    private Long costCenterId;
    private String status;
    private LocalDate paidDate;
    /** 支払口座（t_issuer_bank_account.id）。 */
    private Long paidBankAccountId;
    /** 自社負担振込手数料（税込）。 */
    private BigDecimal bankTransferFee;
    /** BPポータルの受領確認日時（V104。一度だけ設定。R3.2） */
    private LocalDateTime receivedConfirmedAt;
    private String remarks;
    @TableLogic
    private Integer deletedFlag;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;

}