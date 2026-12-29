package com.ses.entity.gl;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 銀行明細の摘要規則（#1573）。候補提示のみで自動確定しない。 */
@Data
@TableName("m_bank_rule")
public class BankRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String tenantId;
    private Long legalEntityId;
    /** 口座ID（0=法人の全口座）。 */
    private Long bankAccountId;
    private String direction;
    private String matchType;
    private String pattern;
    private String normalizedPattern;
    private String accountCode;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String taxCode;
    private Integer priority;
    private Integer enabled;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @Version
    private Integer version;
}
