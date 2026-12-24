package com.ses.dto.dispatch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 派遣の記録（苦情・教育訓練・キャリアコンサルティング・雇用安定措置）の
 * 追加・訂正・取消リクエスト（#1022）。4区分で共通の形にし、区分ごとの必須・
 * 値の範囲はserviceで確かめる。本文系の値はエラー文・ログへ出さない。
 */
@Data
public class DispatchRecordSaveRequest {

    /** 画面が作る冪等キー。同じID・同じ内容の再送は前の結果を返す。 */
    @NotBlank(message = "dispatchRecord.validation.eventIdRequired")
    @Size(max = 64, message = "dispatchRecord.validation.eventIdTooLong")
    private String eventId;

    /** 契約ID。契約配下のAPIではpathの契約を使い、全体APIではここで指定する。 */
    private Long contractId;

    /** 要員ID（t_engineer.id）。教育訓練・相談は契約が無くても要員は必須。 */
    private Long workerId;

    /** 苦情の案件ID。受付で作り、処理の追加で同じ値を送る。 */
    @Size(max = 64, message = "dispatchRecord.validation.eventIdTooLong")
    private String caseId;

    // 苦情
    /** 申出の相手区分（SOURCE=派遣元 / CLIENT=派遣先）。 */
    private String complaintType;
    /** 申出を受けた日。 */
    private LocalDate receivedAt;
    /** 内容（苦情の申出内容・訓練内容・相談内容）。 */
    @Size(max = 10000, message = "dispatchRecord.validation.contentTooLong")
    private String content;
    /** 処理・実施の内容。 */
    @Size(max = 10000, message = "dispatchRecord.validation.contentTooLong")
    private String action;
    /** 処理の結果。 */
    @Size(max = 10000, message = "dispatchRecord.validation.contentTooLong")
    private String resolution;
    /** 本人へ通知した日。 */
    private LocalDate notifiedAt;
    /** 処理を行った日（#1102）。 */
    private LocalDate processedOn;

    // 教育訓練
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    /** 教育訓練の方法（OFF_JT / OJT）。相談では方法の自由入力にも使う。 */
    @Size(max = 50, message = "dispatchRecord.validation.methodTooLong")
    private String method;
    private Boolean paidFlag;
    private Boolean freeFlag;
    /** 訓練の区分（CAREER_PLAN / SAFETY_HEALTH / OTHER）。 */
    private String category;
    private Boolean atHiringFlag;
    private Long courseId;
    private Integer minutes;

    // キャリアコンサルティング
    private LocalDate consultingDate;
    private LocalDate requestedOn;
    @Size(max = 100, message = "dispatchRecord.validation.consultantNameTooLong")
    private String consultantName;

    // 雇用安定措置
    /** 記録の種類（HEARING=希望聴取 / MEASURE=措置）。 */
    private String recordKind;
    private LocalDate hearingOn;
    @Size(max = 10000, message = "dispatchRecord.validation.contentTooLong")
    private String hearingContent;
    /** 措置の種類（1号〜4号。4号の3区分は分ける）。 */
    private String measureType;
    private LocalDate implementedOn;
    private Boolean clientAccepted;
    /** 同じ組織単位で働く見込みの期間の区分（A / B / C）。 */
    private String expectedPeriodBand;
    private LocalDate requestAt;
    @Size(max = 100, message = "dispatchRecord.validation.methodTooLong")
    private String requestMethod;
    private LocalDate responseAt;
    @Size(max = 10000, message = "dispatchRecord.validation.contentTooLong")
    private String responseContent;
    @Size(max = 100, message = "dispatchRecord.validation.outcomeTooLong")
    private String outcome;

    /** 訂正・取消の理由（必須）。 */
    @Size(max = 500, message = "dispatchRecord.validation.reasonTooLong")
    private String reason;

    /** 理由の別名。画面は reason を送る。 */
    @Size(max = 500, message = "dispatchRecord.validation.reasonTooLong")
    private String correctionReason;
}
