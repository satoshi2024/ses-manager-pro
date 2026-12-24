package com.ses.service.compliance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;

/**
 * 派遣元管理台帳へ印字する、snapshotの外にある記録と就業実績（#1023）。
 *
 * <p>苦情・教育訓練・キャリアコンサルティング・雇用安定措置は、有効な記録
 * （訂正・取消の後）だけを入れる。訂正された旧内容と取消された記録は出さない。
 * 就業実績は確定した月の日ごとの記録だけから作り、記録が無い月は
 * 合計から作り出さず「記録がありません」と出す。</p>
 *
 * <p>{@code contentHash} は有効な記録と就業実績の内容hashで、
 * businessKey と renderInputHash に入れる。記録を足す・訂正する・取り消す、
 * 実績が確定するとhashが変わり、古い台帳PDFを返さない。</p>
 */
public record DispatchLedgerData(
        List<Complaint> complaints,
        List<Training> trainings,
        List<Consulting> consultings,
        List<Hearing> hearings,
        List<Measure> measures,
        List<WorkMonth> workMonths,
        DispatchLedgerRetention.Result retention,
        LocalDate asOf,
        boolean stored,
        String contentHash) {

    public DispatchLedgerData {
        complaints = complaints == null ? List.of() : List.copyOf(complaints);
        trainings = trainings == null ? List.of() : List.copyOf(trainings);
        consultings = consultings == null ? List.of() : List.copyOf(consultings);
        hearings = hearings == null ? List.of() : List.copyOf(hearings);
        measures = measures == null ? List.of() : List.copyOf(measures);
        workMonths = workMonths == null ? List.of() : List.copyOf(workMonths);
    }

    /** 記録が無い台帳（旧呼び出し互換）。 */
    public static DispatchLedgerData empty(LocalDate asOf) {
        return new DispatchLedgerData(List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), null, asOf, false, "");
    }

    /** 苦情の処理（項目12）。同じ案件の受付と処理は日付順に並ぶ。 */
    public record Complaint(LocalDate receivedAt, String complaintType, String content,
                            String action, String resolution, LocalDate notifiedAt,
                            boolean resolved, LocalDate processedOn) {

        /** 処理日の無い旧呼び出し互換。 */
        public Complaint(LocalDate receivedAt, String complaintType, String content,
                         String action, String resolution, LocalDate notifiedAt,
                         boolean resolved) {
            this(receivedAt, complaintType, content, action, resolution, notifiedAt,
                    resolved, null);
        }
    }

    /** 教育訓練（項目18）。 */
    public record Training(LocalDateTime startedAt, LocalDateTime endedAt, Integer minutes,
                           String content, String method, String category,
                           Integer paidFlag, Integer freeFlag, Integer atHiringFlag) {
    }

    /** キャリアコンサルティング（項目19）。 */
    public record Consulting(LocalDate consultingDate, LocalDate requestedOn,
                             String consultantName, String method, String content) {
    }

    /** 雇用安定措置の希望の聴取（項目20）。 */
    public record Hearing(LocalDate hearingOn, String content, String expectedPeriodBand) {
    }

    /** 雇用安定措置の内容（項目21）。 */
    public record Measure(LocalDate implementedOn, String measureType, String action,
                          String outcome, Integer clientAccepted,
                          LocalDate requestAt, String requestMethod,
                          LocalDate responseAt, String responseContent) {
    }

    /** 就業実績の1日。予定と違う日は differsFromPlan に印を付ける。 */
    public record WorkDay(LocalDate workDate, LocalTime startTime, LocalTime endTime,
                          boolean endNextDay, int breakMinutes, int workedMinutes,
                          boolean differsFromPlan, String remarks) {
    }

    /**
     * 就業実績の1か月。確定した月の日ごとの記録が無い月は
     * {@code recorded=false} で、合計を作り出さない。
     */
    public record WorkMonth(YearMonth month, boolean recorded, List<WorkDay> days,
                            int totalWorkedMinutes, Integer reportTotalMinutes) {
        public WorkMonth {
            days = days == null ? List.of() : List.copyOf(days);
        }
    }
}
