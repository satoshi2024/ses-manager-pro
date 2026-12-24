package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 健康管理（#1260〜#1263）。指名者だけが見られる。 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_health_worker")
public class HealthWorker extends BaseEntity {
    private String tenantId;
    private String workerType;
    private Long engineerId;
    private Long userId;
    private String displayName;
    private LocalDate birthDate;
    private LocalDate hireDate;
    private Long workplaceId;
    private Integer weeklyScheduledMinutes;
    private Integer standardWeeklyMinutes;
    private Integer expectedEmploymentMonths;
    private Integer indefiniteFlag;
    private Integer specificWorkFlag;
    private LocalDate specificWorkSince;
    private LocalDate retirementDate;
    private LocalDate priorCheckupDate;
    private LocalDate priorStressCheckDate;
    private String overrideCheckup;
    private String overrideStress;
    private String overrideSpecific;
    private String overrideReason;
    @Version
    private Integer version;
}
