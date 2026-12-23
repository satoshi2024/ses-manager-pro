package com.ses.dto.dispatch;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 派遣の記録の応答（#1022）。マネージャーへは区分と日付だけを残し、
 * 本文・氏名・理由などの項目自体を応答へ含めない（NON_NULLで落とす）。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DispatchRecordDto {

    /** 区分（complaints / trainings / consultings / stability）。 */
    private String kind;
    private String eventId;
    /** CREATED / CORRECTED / CANCELLED。 */
    private String eventType;
    private String supersedesEventId;
    private String correctionReason;
    private Long actorUserId;
    private String actorName;
    private LocalDateTime occurredAt;
    private Long contractId;
    private String contractNo;
    private Long workerId;
    private String workerName;
    private Long customerId;
    private String customerName;
    /** 一覧の並びと期間絞り込みに使う代表日。 */
    private LocalDate recordDate;

    // 苦情
    private String caseId;
    /** RECEIVED=受付 / PROCESSING=処理の追加。 */
    private String stage;
    /** 苦情の案件が処理済みか（結果が入った有効行がある）。 */
    private Boolean resolved;
    private String complaintType;
    private LocalDate receivedAt;
    private String content;
    private String action;
    private String resolution;
    private LocalDate notifiedAt;
    /** 処理を行った日（#1102）。 */
    private LocalDate processedOn;

    // 教育訓練
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    private String method;
    private Boolean paidFlag;
    private Boolean freeFlag;
    private String category;
    private Boolean atHiringFlag;
    private Long courseId;
    private Integer minutes;

    // キャリアコンサルティング
    private LocalDate consultingDate;
    private LocalDate requestedOn;
    private String consultantName;

    // 雇用安定措置
    private String recordKind;
    private LocalDate hearingOn;
    private String hearingContent;
    private String measureType;
    private LocalDate implementedOn;
    private Boolean clientAccepted;
    private String expectedPeriodBand;
    private LocalDate requestAt;
    private String requestMethod;
    private LocalDate responseAt;
    private String responseContent;
    private String outcome;
}
