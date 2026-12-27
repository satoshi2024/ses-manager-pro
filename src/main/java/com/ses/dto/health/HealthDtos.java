package com.ses.dto.health;

import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthAccessLog;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemDef;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthRetentionSetting;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckRound;
import com.ses.entity.StressCheckTarget;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 健康管理の画面・API向けの形（#1260〜#1263）。数値・点数・回答の欄は無い。 */
public final class HealthDtos {

    private HealthDtos() {
    }

    public record WorkplaceView(LaborWorkplace workplace, long workerCount, boolean fiftyOrMore) {
    }

    public record WorkerView(HealthWorker worker, String checkupEligibility, String checkupReason,
                             boolean checkupRecommended, String stressEligibility, String stressReason,
                             boolean stressRecommended, String specificEligibility, String specificReason,
                             /** 休職中か（#1511）。理由は返さない。対象・対象外の判定には影響しない。 */
                             boolean onLeave) {
    }

    public record FoundationView(List<WorkplaceView> workplaces, List<HealthPolicy> policies,
                                 List<HealthRetentionSetting> retention, boolean policyEffective) {
    }

    public record CheckupView(HealthCheckup checkup, String workerName,
                              List<HealthCheckupItemResult> items, List<HealthCheckupItemDef> itemDefs) {
    }

    public record CheckupSummary(long unbooked, long overdue, long awaitingResult, long awaitingOpinion) {
    }

    public record CheckupListView(CheckupSummary summary, List<CheckupView> checkups) {
    }

    public record PlanPreview(List<WorkerView> targets, List<WorkerView> excluded,
                              List<Long> alreadyPlannedWorkerIds) {
    }

    /** CSV取込み前の確認（#1374）。取り込む前に行と現在の状態を見せる。 */
    public record CsvPreviewRow(Long workerId, String workerName, LocalDate takenDate,
                                String institutionName, int itemCount, Integer findingFlag,
                                String existingStatus) {
    }

    public record CsvPreview(List<CsvPreviewRow> rows) {
    }

    /** ストレスチェックCSV取込み前の確認（#1374）。現在の受検状況と並べて見せる。 */
    public record StressCsvPreviewRow(Long workerId, String workerName, Integer takenFlag,
                                      LocalDate takenDate, Integer existingTakenFlag,
                                      LocalDate existingTakenDate) {
    }

    public record StressCsvPreview(List<StressCsvPreviewRow> rows) {
    }

    public record ItemAggregate(String itemCode, String itemName, long doneCount, long findingCount) {
    }

    /**
     * 様式第6号へ書き写す数字（#1381・#1382）。reportRequired は人数未入力なら null
     * （要らないと言い切らない）。asOfDate は集計した日（在籍数はその時点の数）。
     */
    public record CheckupReportView(Boolean reportRequired, int formNumber, int fiscalYear,
                                    LocalDate asOfDate, long enrolledCount, long takenCount,
                                    long findingPersonCount, long doctorInstructionCount,
                                    List<ItemAggregate> items, LocalDate submittedDate) {
    }

    /** ストレスチェック案内の結果（#1419）。上限で送らなかった人数も返す。 */
    public record StressInviteResult(int sent, int skippedAtLimit, int reminderLimit,
                                     int skippedNoAccount) {
    }

    public record InterviewCandidate(Long workerId, String workerName, Long engineerId, String month,
                                     Long workedMinutes, Long excessMinutes, boolean provisional,
                                     boolean unknownHours, boolean mandatory, boolean lateNightHint) {
    }

    public record InterviewView(DoctorInterview interview, String workerName,
                                LocalDate implementDueDate, LocalDate opinionDueDate) {
    }

    /** 集団分析の閲覧者（#1428）。だれに・いつまで見せているかを担当者が確かめ、取り消せるようにする。 */
    public record GroupViewerView(Long analysisId, Long userId, String userName, LocalDate expiresOn) {
    }

    public record StressRoundView(StressCheckRound round, String workplaceName, String obligation,
                                  boolean reportRequired, List<String> missingSteps,
                                  List<StressCheckTarget> targets, Map<Long, String> workerNames,
                                  /** 休職中の対象者（workerId。#1511）。理由は返さない。 */
                                  List<Long> onLeaveWorkerIds,
                                  List<StressCheckGroupAnalysis> groupAnalyses,
                                  List<GroupViewerView> groupViewers,
                                  List<Long> openableGroupAnalysisIds) {
    }

    /**
     * 自分が開ける集団分析（#1429）。健康情報の担当者か、期限付きで指名された人だけに出る。
     * expiresOn は指名された人の期限（担当者は null）。
     */
    public record GroupAnalysisAccessView(Long analysisId, String groupName, Integer fiscalYear,
                                          String workplaceName, LocalDate expiresOn) {
    }

    /**
     * 様式第6号の3へ書き写す数字（#1381・#1382）。reportRequired は人数未入力なら null
     * （要らないと言い切らない）。enrolledCount は確定した対象者の数で、asOfDate は集計した日。
     */
    public record StressReportView(Boolean reportRequired, String formNumber, int fiscalYear,
                                   LocalDate asOfDate, long enrolledCount, long takenCount,
                                   long interviewCount, boolean groupAnalysisDone,
                                   String implementerQualification, LocalDate submittedDate) {
    }

    /**
     * 本人の画面に出す、いま有効な健康情報の取扱い方針（#1534 KA-23b）。
     * 登録した人の名前・古い版・適用前の版は返さない。
     */
    public record EffectivePolicyView(String versionLabel, LocalDate effectiveFrom,
                                      LocalDate notifiedOn, boolean hasDocument) {
    }

    /** 本人の画面。自分の分だけ。 */
    public record ProfileHealthView(HealthWorker worker, List<CheckupView> checkups,
                                    List<InterviewView> interviews, List<StressTargetView> stressTargets,
                                    List<HealthAccessLog> accessLogs,
                                    List<GroupAnalysisAccessView> groupAnalyses,
                                    EffectivePolicyView effectivePolicy) {
    }

    public record StressTargetView(StressCheckTarget target, Integer fiscalYear,
                                   LocalDate periodFrom, LocalDate periodTo) {
    }

    public record DisposalCandidate(String recordKind, Long recordId, Long workerId, LocalDate baseDate,
                                    LocalDate retentionUntil, String targetName) {
    }

    /** 選択肢（番号と表示名だけ）。 */
    public record Option(Long id, String name) {
    }

    public record CsvImportResult(int imported) {
    }
}
