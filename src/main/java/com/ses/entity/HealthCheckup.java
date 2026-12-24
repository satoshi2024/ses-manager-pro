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
@TableName("t_health_checkup")
public class HealthCheckup extends BaseEntity {
    private String tenantId;
    private Long workerId;
    private Long workplaceId;
    private String checkupType;
    private Integer fiscalYear;
    private LocalDate dueDate;
    private Integer dueUnknownFlag;
    private String status;
    private String excludedReason;
    private LocalDate appointmentDate;
    private LocalDate takenDate;
    private String institutionName;
    private LocalDate resultReceivedDate;
    private LocalDate notifiedDate;
    private Integer findingFlag;
    private Integer doctorInstructionFlag;
    private LocalDate opinionDueDate;
    private LocalDate opinionDate;
    private String doctorName;
    private String workCategory;
    private String doctorOpinion;
    private String measureText;
    private LocalDate measureDate;
    private String restrictionNote;
    private Long documentId;
    private Long submittedDocumentId;
    private String submittedStatus;
    private LocalDate substituteDate;
    @Version
    private Integer version;
}
