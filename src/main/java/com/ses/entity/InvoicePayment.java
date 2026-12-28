package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 請求書入金。行を物理削除せず、取消は cancelled_flag=1 と時刻・実行者・理由で記録する（#1570）。
 */
@Data
@TableName("t_invoice_payment")
public class InvoicePayment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long invoiceId;
    private LocalDate paidDate;
    private BigDecimal amount;
    /** 振込手数料(円・当方負担の目減り)。消込判定は amount+fee で行う。 */
    private BigDecimal fee;
    /** 入金口座（t_issuer_bank_account.id、既定は法人の既定口座）。 */
    private Long bankAccountId;
    private String remarks;
    /** 1=取消済（行を残し、残高・照合・資金繰り集計から除外）。 */
    private Integer cancelledFlag;
    private LocalDateTime cancelledAt;
    private Long cancelledBy;
    private String cancelReason;
    /** 一部振替時の元入金ID（過去分一括作成の二重計上防止、V289）。 */
    private Long transferSourcePaymentId;
    @TableField(fill = FieldFill.INSERT)
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
