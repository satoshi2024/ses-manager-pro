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

/** 法人ごとの労働条件ひな型（#1257）。会社の決まった値の初期値にだけ使う。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("m_labor_condition_template")
public class LaborConditionTemplate extends BaseEntity {
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long legalEntityId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String name;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wageClosingDay;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wagePaymentDay;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String wagePaymentMethod;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String holidaysDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String leaveDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String retirementDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String continuedEmploymentDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String dismissalGroundsDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String consultationContactDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String explanationRequestContactDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workRulesLocation;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String socialInsuranceDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String employmentInsuranceDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer activeFlag;

    @Version
    private Integer version;
}
