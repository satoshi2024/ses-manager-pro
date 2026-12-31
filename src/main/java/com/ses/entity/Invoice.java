package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("t_invoice")
public class Invoice {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String invoiceNo;
    private Long customerId;
    /** 法人境界。公開請求書readでは顧客・契約と同一値を要求する。 */
    private Long legalEntityId;
    private String billingMonth;
    private BigDecimal subtotal;
    private BigDecimal tax;
    private BigDecimal total;
    /** 生成時点の適用税率(小数。例: 0.10)。既存行はNULL=設定値へフォールバック。 */
    private BigDecimal taxRate;
    private Long costCenterId;
    private String status;
    private LocalDate issuedDate;
    /** 送付済へ遷移した日時。入金でstatusが一部入金/入金済へ変わっても送付の事実を失わないため
     *  statusと別に保持する（入金削除で未送付/送付済のどちらへ戻すかの正本。#622）。
     *  未送付へ戻すときNULL化できるようALWAYS。 */
    @TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private LocalDateTime sentAt;
    private LocalDate paidDate;
    private LocalDate dueDate;
    /** 受領確認日時（顧客portalが一度だけ設定。R2.3） */
    private LocalDateTime receivedConfirmedAt;
    /** 支払予定日（顧客portalが登録。R2.3） */
    private LocalDate paymentExpectedDate;
    /** 請求に関する問い合わせ（顧客portalが登録。R2.3） */
    @com.baomidou.mybatisplus.annotation.TableField(updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.ALWAYS)
    private String portalInquiry;
    private String remarks;
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
    
    @TableLogic
    private Integer deletedFlag;

    /** 件名（#824。既定は「{対象月}分 {顧客の既定件名 or 業務委託料}」。未送付の間だけ編集可） */
    private String subject;
    /** NORMAL/RETURN（返還請求書。#824） */
    private String invoiceType;
    /** 返還請求書の元請求書ID（NORMALはNULL） */
    private Long originalInvoiceId;
    /** 返還請求書の純粋取消印（#858-11。1=再請求しない全額返還。実績を締め未請求チェック・請求生成から除外する） */
    private Integer rebillExcludedFlag;
    /** 発行時点の発行者snapshot（IssuerSnapshot JSON。#823。再発行でも当時の値を使う） */
    private String issuerSnapshotJson;
    /** 発行時点の請求先担当者snapshot（AddresseeSnapshot JSON。#824） */
    private String billingContactSnapshotJson;
    /** 発行時点の振込先snapshot（顧客上書き適用後のIssuerSnapshot JSON。#824） */
    private String bankAccountSnapshotJson;
    /** 消費税端数処理（DOWN/HALF_UP/UP。生成時点の billing.tax-rounding-mode。#824） */
    private String taxRoundingMode;
    /** 10%対象 税抜合計（円）。既存請求書はNULL=旧形表示で再計算しない */
    @TableField("taxable_10")
    private BigDecimal taxable10;
    /** 10%対象 消費税額（円。税率ごとに1回だけ端数処理） */
    @TableField("tax_10")
    private BigDecimal tax10;
    /** 8%（軽減）対象 税抜合計（円） */
    @TableField("taxable_8")
    private BigDecimal taxable8;
    /** 8%（軽減）対象 消費税額（円） */
    @TableField("tax_8")
    private BigDecimal tax8;
    /** 対象外（不課税）＋非課税の合計（円）。内訳は明細税区分 EXEMPT/NONTAX が正本（#1682） */
    private BigDecimal exemptAmount;
}
