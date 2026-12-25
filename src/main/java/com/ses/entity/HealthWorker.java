package com.ses.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 健康管理（#1260〜#1263）。指名者だけが見られる。 nullable列は updateStrategy=ALWAYS で、nullを送ると空に戻る（updateByIdがnullを書かない問題の対策）。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_health_worker")
public class HealthWorker extends BaseEntity {
    private String tenantId;
    private String workerType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long engineerId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long userId;
    private String displayName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate birthDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate hireDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long workplaceId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer weeklyScheduledMinutes;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer standardWeeklyMinutes;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer expectedEmploymentMonths;
    private Integer indefiniteFlag;
    private Integer specificWorkFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate specificWorkSince;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate retirementDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate priorCheckupDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate priorStressCheckDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String overrideCheckup;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String overrideStress;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String overrideSpecific;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String overrideReason;
    @Version
    private Integer version;
}
