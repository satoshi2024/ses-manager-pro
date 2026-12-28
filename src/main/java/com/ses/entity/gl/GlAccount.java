package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 勘定科目マスタ（法人ごと）。 */
@Data
@TableName("m_gl_account")
public class GlAccount {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String tenantId;
    private Long legalEntityId;
    private String code;
    private String name;
    private String nameKana;
    /** ASSET / LIABILITY / EQUITY / REVENUE / EXPENSE */
    private String category;
    /** CURRENT_ASSET / FIXED_ASSET / DEFERRED_ASSET / CURRENT_LIABILITY / FIXED_LIABILITY / EQUITY / REVENUE / COST_OF_SALES / SGA / NON_OPERATING_INCOME / NON_OPERATING_EXPENSE / EXTRAORDINARY_INCOME / EXTRAORDINARY_EXPENSE / INCOME_TAX */
    private String displaySection;
    /** DEBIT / CREDIT */
    private String normalBalance;
    /** NONE / PARTNER / BANK_ACCOUNT / EMPLOYEE / FIXED_ASSET */
    private String subledgerType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String defaultTaxCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String etaxAccountCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String detailStatementType;
    private LocalDate validFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate validTo;
    private Integer sortOrder;
    private Integer enabled;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Long updatedBy;
    private LocalDateTime updatedAt;

    @Version
    private Integer version;
}
