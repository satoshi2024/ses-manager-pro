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
@TableName("t_doctor_interview")
public class DoctorInterview extends BaseEntity {
    private String tenantId;
    private Long workerId;
    private String triggerType;
    private LocalDate targetMonth;
    private Long stressRoundId;
    private Integer excessMinutes;
    private Integer provisionalFlag;
    private Integer mandatoryFlag;
    private LocalDate notifiedWorkerDate;
    private LocalDate notifiedPhysicianDate;
    private Integer requestedFlag;
    private LocalDate requestedDate;
    private LocalDateTime scheduledAt;
    private LocalDate implementedDate;
    private String doctorName;
    private String doctorAffiliation;
    private String workCategory;
    private String doctorOpinion;
    private LocalDate opinionDate;
    private String measureText;
    private LocalDate measureDate;
    private Long documentId;
    private String status;
    @Version
    private Integer version;
}
