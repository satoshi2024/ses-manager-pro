package com.ses.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.ses.common.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 苦情受付・処理・通知のappend-only history（COMPLAINT_HISTORY）。
 * 訂正・取消はevent_type=CORRECTED/CANCELLEDの新行INSERTで行い、旧行は不変。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("t_compliance_complaint_history")
public class ComplianceComplaintHistory extends BaseEntity {

    private String tenantId;
    private Long contractId;
    private Long workerId;
    private String eventId;
    private String eventType;
    private String supersedesEventId;
    private String correctionReason;
    private Long actorUserId;
    private LocalDateTime occurredAt;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    /** 受付とその後の処理をつなぐ案件ID（#1022）。処理の追加は同じcase_idの新しい行。 */
    private String caseId;
    private String complaintType;
    private LocalDate receivedAt;
    /** 処理を行った日（#1102）。受付行はnull、処理の追加で入れる。 */
    private LocalDate processedOn;
    private String content;
    private String action;
    private String resolution;
    private LocalDate notifiedAt;

    @Version
    private Integer version;
}
