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
@TableName("t_stress_check_round")
public class StressCheckRound extends BaseEntity {
    private String tenantId;
    private Long workplaceId;
    private Integer fiscalYear;
    private LocalDate policyNotifiedDate;
    private LocalDate opinionHeardDate;
    private String opinionMethod;
    private LocalDate ruleNotifiedDate;
    private Long ruleDocumentId;
    private String vendorName;
    private String implementerName;
    private String implementerQualification;
    private Long operatorUserId;
    private LocalDate periodFrom;
    private LocalDate periodTo;
    private String resultCustodian;
    private Integer groupAnalysisFlag;
    private String status;
    private LocalDate reportSubmittedDate;
    private LocalDate finishedDate;
    @Version
    private Integer version;
}
