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
                             boolean stressRecommended, String specificEligibility, String specificReason) {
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

    public record ItemAggregate(String itemCode, String itemName, long doneCount, long findingCount) {
    }

    public record CheckupReportView(boolean reportRequired, long enrolledCount, long takenCount,
                                    long findingPersonCount, long doctorInstructionCount,
                                    List<ItemAggregate> items, LocalDate submittedDate) {
    }

    public record InterviewCandidate(Long workerId, String workerName, Long engineerId, String month,
                                     Long workedMinutes, Long excessMinutes, boolean provisional,
                                     boolean unknownHours, boolean mandatory, boolean lateNightHint) {
    }

    public record InterviewView(DoctorInterview interview, String workerName,
                                LocalDate implementDueDate, LocalDate opinionDueDate) {
    }

    public record StressRoundView(StressCheckRound round, String workplaceName, String obligation,
                                  boolean reportRequired, List<String> missingSteps,
                                  List<StressCheckTarget> targets, Map<Long, String> workerNames,
                                  List<StressCheckGroupAnalysis> groupAnalyses) {
    }

    public record StressReportView(boolean reportRequired, long enrolledCount, long takenCount,
                                   long interviewCount, boolean groupAnalysisDone,
                                   String implementerQualification, LocalDate submittedDate) {
    }

    /** 本人の画面。自分の分だけ。 */
    public record ProfileHealthView(HealthWorker worker, List<CheckupView> checkups,
                                    List<InterviewView> interviews, List<StressTargetView> stressTargets,
                                    List<HealthAccessLog> accessLogs) {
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
