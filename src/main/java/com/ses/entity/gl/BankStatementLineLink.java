package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 銀行明細と業務データ・仕訳の対応づけ（#1573）。同じ業務データを2つの明細へつけない。 */
@Data
@TableName("t_bank_statement_line_link")
public class BankStatementLineLink {
    public static final String INVOICE_PAYMENT = "INVOICE_PAYMENT";
    public static final String BP_PAYMENT = "BP_PAYMENT";
    public static final String EXPENSE_REQUEST = "EXPENSE_REQUEST";
    public static final String GL_ENTRY = "GL_ENTRY";
    public static final String TRANSFER_LINE = "TRANSFER_LINE";

    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    private Long lineId;
    private String linkType;
    private Long targetId;
    private BigDecimal amount;
    private BigDecimal feeAmount;
    private Long glEntryId;
    private Integer createdByStatement;
    private Long createdBy;
    private LocalDateTime createdAt;
}
