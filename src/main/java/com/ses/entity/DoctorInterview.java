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
@TableName("t_doctor_interview")
public class DoctorInterview extends BaseEntity {
    private String tenantId;
    private Long workerId;
    private String triggerType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate targetMonth;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long stressRoundId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer excessMinutes;
    private Integer provisionalFlag;
    private Integer mandatoryFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedWorkerDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedPhysicianDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer requestedFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate requestedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime scheduledAt;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate implementedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String doctorName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String doctorAffiliation;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workCategory;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String doctorOpinion;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate opinionDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String measureText;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate measureDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long documentId;
    private String status;
    @Version
    private Integer version;
}
