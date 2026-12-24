package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 無期転換の申込み記録（#1259）。システムが申込みを断ることはできない。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_conversion_application")
public class LaborConversionApplication extends BaseEntity {
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborConditionId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate appliedDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate receivedDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate indefiniteStartDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long draftLaborConditionId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String status;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remarks;

    @Version
    private Integer version;
}
