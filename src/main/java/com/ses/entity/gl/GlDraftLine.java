package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/** 仕訳下書き明細。 */
@Data
@TableName("t_gl_draft_line")
public class GlDraftLine {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long draftId;
    private Integer lineNo;
    /** DEBIT / CREDIT */
    private String side;
    private Long accountId;
    private String subledgerType;
    private Long subledgerId;
    private String subledgerName;
    private BigDecimal amount;
    private String taxCode;
    private BigDecimal taxAmount;
    private String counterpartyRegNo;
    private Integer invoiceRegistered;
    private String description;
    private BigDecimal quantity;
    private BigDecimal unitPrice;
}
