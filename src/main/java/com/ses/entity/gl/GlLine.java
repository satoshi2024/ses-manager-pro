package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/** 確定仕訳明細（追記専用・マスタ値スナップショット保持）。 */
@Data
@TableName("t_gl_line")
public class GlLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long entryId;
    private Integer lineNo;
    /** DEBIT / CREDIT */
    private String side;
    private Long accountId;
    private String accountCode;
    private String accountName;
    private String accountCategory;
    private String displaySection;
    private String normalBalance;
    private String subledgerType;
    private Long subledgerId;
    private String subledgerName;
    private BigDecimal amount;
    private String taxCode;
    private String taxCodeName;
    private BigDecimal taxRate;
    private BigDecimal deductibleRatio;
    private BigDecimal taxAmount;
    private String counterpartyRegNo;
    private Integer invoiceRegistered;
    private String description;
    private BigDecimal quantity;
    private BigDecimal unitPrice;
}
