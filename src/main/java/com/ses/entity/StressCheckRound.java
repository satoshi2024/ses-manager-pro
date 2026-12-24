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
@TableName("t_stress_check_round")
public class StressCheckRound extends BaseEntity {
    private String tenantId;
    private Long workplaceId;
    private Integer fiscalYear;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate policyNotifiedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate opinionHeardDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String opinionMethod;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate ruleNotifiedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long ruleDocumentId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String vendorName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String implementerName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String implementerQualification;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long operatorUserId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate periodFrom;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate periodTo;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String resultCustodian;
    private Integer groupAnalysisFlag;
    private String status;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate reportSubmittedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate finishedDate;
    @Version
    private Integer version;
}
