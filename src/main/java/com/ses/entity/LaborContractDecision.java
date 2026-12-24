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

/** 有期契約の更新判断・雇止め予告の記録（#1259 MR-06）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_labor_contract_decision")
public class LaborContractDecision extends BaseEntity {
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tenantId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long laborConditionId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String decision;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workerWish;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String notifiedMethod;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String reason;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long assigneeUserId;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate nonRenewalNoticeDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate certificateRequestedDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate certificateDeliveredDate;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String coolingJudgment;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String coolingJudgmentDetail;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long coolingJudgedBy;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate coolingJudgedDate;

    @Version
    private Integer version;
}
