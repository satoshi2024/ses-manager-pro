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
@TableName("t_health_checkup")
public class HealthCheckup extends BaseEntity {
    private String tenantId;
    private Long workerId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long workplaceId;
    private String checkupType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer fiscalYear;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate dueDate;
    private Integer dueUnknownFlag;
    private String status;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String excludedReason;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate appointmentDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate takenDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String institutionName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate resultReceivedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate notifiedDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer findingFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Integer doctorInstructionFlag;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate opinionDueDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate opinionDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String doctorName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String workCategory;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String doctorOpinion;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String measureText;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate measureDate;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String restrictionNote;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long documentId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long submittedDocumentId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String submittedStatus;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDate substituteDate;
    @Version
    private Integer version;
}
