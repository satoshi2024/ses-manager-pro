package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 経費種別と勘定科目の対応マスタ（#1572）。legalEntityId=0 はテナント既定。 */
@Data
@TableName("m_gl_expense_category")
public class GlExpenseCategory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String categoryCode;
    private String name;
    private String accountCode;
    private String defaultTaxCode;
    private String defaultLedgerOnlyReason;
    private Integer requiresAccountSelection;
    private Integer sortOrder;
    private Integer enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
