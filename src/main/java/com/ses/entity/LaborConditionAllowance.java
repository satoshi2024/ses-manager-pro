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

/** 労働条件の手当（#1257）。版ごとに持ち、確定版の手当は変えない。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_condition_allowance")
public class LaborConditionAllowance extends BaseEntity {
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborConditionId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal amount;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String calculationMethod;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private BigDecimal fixedOvertimeHours;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer sortOrder;

    @Version
    private Integer version;
}
