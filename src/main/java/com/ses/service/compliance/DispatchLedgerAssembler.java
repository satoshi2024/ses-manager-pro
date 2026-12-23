package com.ses.service.compliance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.entity.CareerConsultingHistory;
import com.ses.entity.ComplianceComplaintHistory;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.ContractComplianceSnapshot;
import com.ses.entity.ContractComplianceWorkerSnapshot;
import com.ses.entity.EmploymentStabilityHistory;
import com.ses.entity.TrainingHistory;
import com.ses.entity.WorkRecord;
import com.ses.entity.WorkRecordDaily;
import com.ses.mapper.CareerConsultingHistoryMapper;
import com.ses.mapper.ComplianceComplaintHistoryMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EmploymentStabilityHistoryMapper;
import com.ses.mapper.TrainingHistoryMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 派遣元管理台帳の記録・就業実績・保存期限を組み立てる（#1023）。
 *
 * <p>記録は契約に紐付くものと、契約なしで要員に紐付く全体の記録
 * （入職時訓練など）を含める。有効な行だけ（訂正・取消の後）を使う。
 * 本文はログへ出さない。</p>
 */
@Component
@RequiredArgsConstructor
public class DispatchLedgerAssembler {

    private final ComplianceComplaintHistoryMapper complaintMapper;
    private final TrainingHistoryMapper trainingMapper;
    private final CareerConsultingHistoryMapper consultingMapper;
    private final EmploymentStabilityHistoryMapper stabilityMapper;
    private final WorkRecordMapper workRecordMapper;
    private final WorkRecordDailyMapper workRecordDailyMapper;
    private final ContractMapper contractMapper;
    private final ContractComplianceProfileMapper profileMapper;
    private final ComplianceTenantResolver tenantResolver;

    public DispatchLedgerData assemble(Contract contract, ContractComplianceProfile profile,
                                       ContractComplianceSnapshot snapshot,
                                       ContractComplianceWorkerSnapshot worker,
                                       LocalDate today, boolean stored) {
        Long contractId = contract.getId();
        Long workerId = contract.getEngineerId();
        String tenantId = tenantResolver.currentTenantId();

        List<ComplianceComplaintHistory> complaintRows = effective(
                complaintMapper.selectList(new LambdaQueryWrapper<ComplianceComplaintHistory>()
                        .eq(ComplianceComplaintHistory::getTenantId, tenantId)
                        .orderByAsc(ComplianceComplaintHistory::getId)),
                ComplianceComplaintHistory::getEventId,
                ComplianceComplaintHistory::getSupersedesEventId,
                ComplianceComplaintHistory::getEventType).stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .sorted(Comparator.comparing(ComplianceComplaintHistory::getReceivedAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ComplianceComplaintHistory::getId))
                .toList();
        Set<String> resolvedCases = complaintRows.stream()
                .filter(row -> row.getResolution() != null && !row.getResolution().isBlank())
                .map(ComplianceComplaintHistory::getCaseId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<DispatchLedgerData.Complaint> complaints = complaintRows.stream()
                .map(row -> new DispatchLedgerData.Complaint(row.getReceivedAt(),
                        row.getComplaintType(), row.getContent(), row.getAction(),
                        row.getResolution(), row.getNotifiedAt(),
                        row.getCaseId() != null && resolvedCases.contains(row.getCaseId()),
                        row.getProcessedOn()))
                .toList();

        List<DispatchLedgerData.Training> trainings = effective(
                trainingMapper.selectList(new LambdaQueryWrapper<TrainingHistory>()
                        .eq(TrainingHistory::getTenantId, tenantId)
                        .orderByAsc(TrainingHistory::getId)),
                TrainingHistory::getEventId, TrainingHistory::getSupersedesEventId,
                TrainingHistory::getEventType).stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .sorted(Comparator.comparing(TrainingHistory::getStartedAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(TrainingHistory::getId))
                .map(row -> new DispatchLedgerData.Training(row.getStartedAt(), row.getEndedAt(),
                        row.getMinutes(), row.getContent(), row.getMethod(), row.getCategory(),
                        row.getPaidFlag(), row.getFreeFlag(), row.getAtHiringFlag()))
                .toList();

        List<DispatchLedgerData.Consulting> consultings = effective(
                consultingMapper.selectList(new LambdaQueryWrapper<CareerConsultingHistory>()
                        .eq(CareerConsultingHistory::getTenantId, tenantId)
                        .orderByAsc(CareerConsultingHistory::getId)),
                CareerConsultingHistory::getEventId, CareerConsultingHistory::getSupersedesEventId,
                CareerConsultingHistory::getEventType).stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .sorted(Comparator.comparing(CareerConsultingHistory::getConsultingDate,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(CareerConsultingHistory::getId))
                .map(row -> new DispatchLedgerData.Consulting(row.getConsultingDate(),
                        row.getRequestedOn(), row.getConsultantName(), row.getMethod(),
                        row.getContent()))
                .toList();

        List<EmploymentStabilityHistory> stabilityRows = effective(
                stabilityMapper.selectList(new LambdaQueryWrapper<EmploymentStabilityHistory>()
                        .eq(EmploymentStabilityHistory::getTenantId, tenantId)
                        .orderByAsc(EmploymentStabilityHistory::getId)),
                EmploymentStabilityHistory::getEventId,
                EmploymentStabilityHistory::getSupersedesEventId,
                EmploymentStabilityHistory::getEventType).stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .toList();
        List<DispatchLedgerData.Hearing> hearings = stabilityRows.stream()
                .filter(row -> "HEARING".equals(row.getRecordKind()))
                .sorted(Comparator.comparing(EmploymentStabilityHistory::getHearingOn,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(EmploymentStabilityHistory::getId))
                .map(row -> new DispatchLedgerData.Hearing(row.getHearingOn(),
                        row.getHearingContent(), row.getExpectedPeriodBand()))
                .toList();
        List<DispatchLedgerData.Measure> measures = stabilityRows.stream()
                .filter(row -> !"HEARING".equals(row.getRecordKind()))
                .sorted(Comparator.comparing(EmploymentStabilityHistory::getImplementedOn,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(EmploymentStabilityHistory::getId))
                .map(row -> new DispatchLedgerData.Measure(row.getImplementedOn(),
                        row.getMeasureType(), row.getAction(), row.getOutcome(),
                        row.getClientAccepted(), row.getRequestAt(), row.getRequestMethod(),
                        row.getResponseAt(), row.getResponseContent()))
                .toList();

        List<DispatchLedgerData.WorkMonth> workMonths = workMonths(contract, snapshot, today);
        DispatchLedgerRetention.Result retention = retention(contract, profile, worker,
                !trainings.isEmpty() || !consultings.isEmpty(), today);
        String hash = contentHash(complaints, trainings, consultings, hearings, measures,
                workMonths, retention);
        return new DispatchLedgerData(complaints, trainings, consultings, hearings, measures,
                workMonths, retention, today, stored, hash);
    }

    /** 契約の記録か、契約なしで同じ要員の全体の記録か。 */
    private boolean belongs(Long rowContractId, Long rowWorkerId, Long contractId, Long workerId) {
        if (contractId != null && contractId.equals(rowContractId)) {
            return true;
        }
        return rowContractId == null && workerId != null && workerId.equals(rowWorkerId);
    }

    /** 最後の有効な行だけを返す。訂正・取消で置き換わった行と取消行は出さない（#1022と同じ）。 */
    private <T> List<T> effective(List<T> all, Function<T, String> eventId,
                                  Function<T, String> supersedes, Function<T, String> eventType) {
        Set<String> superseded = all.stream().map(supersedes).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return all.stream()
                .filter(row -> !"CANCELLED".equals(eventType.apply(row)))
                .filter(row -> !superseded.contains(eventId.apply(row)))
                .toList();
    }

    /**
     * 就業実績の月表。確定した月の日ごとの記録だけを使い、
     * 記録が無い月は合計から作り出さない。
     */
    private List<DispatchLedgerData.WorkMonth> workMonths(Contract contract,
                                                          ContractComplianceSnapshot snapshot,
                                                          LocalDate today) {
        LocalDate from = snapshot != null && snapshot.getDispatchFrom() != null
                ? snapshot.getDispatchFrom() : contract.getStartDate();
        LocalDate to = snapshot != null && snapshot.getDispatchTo() != null
                ? snapshot.getDispatchTo() : contract.getEndDate();
        if (from == null) {
            return List.of();
        }
        LocalDate last = to == null || to.isAfter(today) ? today : to;
        if (last.isBefore(from)) {
            last = from;
        }
        List<WorkRecord> records = workRecordMapper.selectList(
                new LambdaQueryWrapper<WorkRecord>()
                        .eq(WorkRecord::getContractId, contract.getId())
                        .eq(WorkRecord::getStatus, StatusConstants.WORK_RECORD_CONFIRMED));
        java.util.Map<String, WorkRecord> byMonth = records.stream()
                .collect(Collectors.toMap(WorkRecord::getWorkMonth, Function.identity(),
                        (a, b) -> a));
        Integer plannedBreak = plannedBreakMinutes(snapshot);
        List<DispatchLedgerData.WorkMonth> months = new ArrayList<>();
        for (YearMonth month = YearMonth.from(from);
             !month.isAfter(YearMonth.from(last)); month = month.plusMonths(1)) {
            WorkRecord record = byMonth.get(month.toString());
            List<WorkRecordDaily> dailies = record == null ? List.of()
                    : workRecordDailyMapper.selectList(new LambdaQueryWrapper<WorkRecordDaily>()
                            .eq(WorkRecordDaily::getWorkRecordId, record.getId())
                            .orderByAsc(WorkRecordDaily::getWorkDate));
            if (dailies.isEmpty()) {
                months.add(new DispatchLedgerData.WorkMonth(month, false, List.of(), 0, null));
                continue;
            }
            List<DispatchLedgerData.WorkDay> days = dailies.stream()
                    .map(daily -> workDay(daily, snapshot, plannedBreak))
                    .toList();
            int total = days.stream().mapToInt(DispatchLedgerData.WorkDay::workedMinutes).sum();
            Integer reportTotal = record.getActualHours() == null ? null
                    : record.getActualHours().multiply(BigDecimal.valueOf(60))
                            .setScale(0, RoundingMode.HALF_UP).intValue();
            months.add(new DispatchLedgerData.WorkMonth(month, true, days, total, reportTotal));
        }
        return months;
    }

    private DispatchLedgerData.WorkDay workDay(WorkRecordDaily daily,
                                               ContractComplianceSnapshot snapshot,
                                               Integer plannedBreak) {
        boolean nextDay = daily.getStartTime() != null && daily.getEndTime() != null
                && !daily.getEndTime().isAfter(daily.getStartTime());
        int breakMinutes = daily.getBreakMinutes() == null ? 0 : daily.getBreakMinutes();
        int worked;
        if (daily.getWorkedHours() != null) {
            worked = daily.getWorkedHours().multiply(BigDecimal.valueOf(60))
                    .setScale(0, RoundingMode.HALF_UP).intValue();
        } else if (daily.getStartTime() != null && daily.getEndTime() != null) {
            long minutes = Duration.between(daily.getStartTime(), daily.getEndTime()).toMinutes();
            if (minutes < 0) {
                minutes += 24 * 60;
            }
            worked = (int) Math.max(0, minutes - breakMinutes);
        } else {
            worked = 0;
        }
        boolean differs = false;
        if (snapshot != null && daily.getStartTime() != null && daily.getEndTime() != null) {
            int start = daily.getStartTime().getHour() * 60 + daily.getStartTime().getMinute();
            int end = daily.getEndTime().getHour() * 60 + daily.getEndTime().getMinute();
            if (snapshot.getWorkStartMinute() != null && start != snapshot.getWorkStartMinute()) {
                differs = true;
            }
            if (snapshot.getWorkEndMinute() != null && end != snapshot.getWorkEndMinute()) {
                differs = true;
            }
            if (plannedBreak != null && breakMinutes != plannedBreak) {
                differs = true;
            }
        }
        return new DispatchLedgerData.WorkDay(daily.getWorkDate(), daily.getStartTime(),
                daily.getEndTime(), nextDay, breakMinutes, worked, differs, daily.getRemarks());
    }

    /** 予定の休憩合計（分）。印字値の「合計 X分」、無ければ旧1件の開始・終了から取る。 */
    private Integer plannedBreakMinutes(ContractComplianceSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        String details = snapshot.getBreakDetailsSnapshot();
        if (details != null) {
            java.util.regex.Matcher matcher =
                    java.util.regex.Pattern.compile("合計\\s*(\\d+)分").matcher(details);
            if (matcher.find()) {
                return Integer.valueOf(matcher.group(1));
            }
            if ("なし".equals(details.trim())) {
                return 0;
            }
        }
        if (snapshot.getBreakStartMinute() != null && snapshot.getBreakEndMinute() != null) {
            int diff = snapshot.getBreakEndMinute() - snapshot.getBreakStartMinute();
            return diff < 0 ? diff + 1440 : diff;
        }
        return null;
    }

    /**
     * 台帳一覧の保存期限表示用（#1023）。記録の本文は読まず、
     * 訓練・相談の有効な記録があるかだけを確かめる。
     */
    public DispatchLedgerRetention.Result retentionFor(Contract contract,
                                                       ContractComplianceProfile profile,
                                                       LocalDate employmentEnd,
                                                       LocalDate today) {
        boolean hasTrainingOrConsulting = hasEffectiveRecord(contract);
        ContractComplianceWorkerSnapshot worker = new ContractComplianceWorkerSnapshot();
        worker.setEmploymentTo(employmentEnd);
        return retention(contract, profile, worker, hasTrainingOrConsulting, today);
    }

    private boolean hasEffectiveRecord(Contract contract) {
        String tenantId = tenantResolver.currentTenantId();
        List<TrainingHistory> trainings = trainingMapper.selectList(
                new LambdaQueryWrapper<TrainingHistory>()
                        .eq(TrainingHistory::getTenantId, tenantId));
        boolean training = effective(trainings, TrainingHistory::getEventId,
                TrainingHistory::getSupersedesEventId, TrainingHistory::getEventType).stream()
                .anyMatch(row -> belongs(row.getContractId(), row.getWorkerId(),
                        contract.getId(), contract.getEngineerId()));
        if (training) {
            return true;
        }
        List<CareerConsultingHistory> consultings = consultingMapper.selectList(
                new LambdaQueryWrapper<CareerConsultingHistory>()
                        .eq(CareerConsultingHistory::getTenantId, tenantId));
        return effective(consultings, CareerConsultingHistory::getEventId,
                CareerConsultingHistory::getSupersedesEventId,
                CareerConsultingHistory::getEventType).stream()
                .anyMatch(row -> belongs(row.getContractId(), row.getWorkerId(),
                        contract.getId(), contract.getEngineerId()));
    }

    private DispatchLedgerRetention.Result retention(Contract contract,
                                                     ContractComplianceProfile profile,
                                                     ContractComplianceWorkerSnapshot worker,
                                                     boolean hasTrainingOrConsulting,
                                                     LocalDate today) {
        DispatchLedgerRetention.Period current = period(contract, profile);
        List<DispatchLedgerRetention.Period> periods = new ArrayList<>();
        periods.add(current);
        if (contract.getEngineerId() != null) {
            List<Contract> contracts = contractMapper.selectList(
                    new LambdaQueryWrapper<Contract>()
                            .eq(Contract::getEngineerId, contract.getEngineerId())
                            .eq(Contract::getContractType, "派遣"));
            for (Contract other : contracts) {
                if (Objects.equals(other.getId(), contract.getId())) {
                    continue;
                }
                ContractComplianceProfile otherProfile = profileMapper.selectOne(
                        new LambdaQueryWrapper<ContractComplianceProfile>()
                                .eq(ContractComplianceProfile::getContractId, other.getId()));
                periods.add(period(other, otherProfile));
            }
        }
        LocalDate employmentEnd = worker == null ? null : worker.getEmploymentTo();
        return DispatchLedgerRetention.compute(current, periods, employmentEnd,
                hasTrainingOrConsulting, today);
    }

    private DispatchLedgerRetention.Period period(Contract contract,
                                                  ContractComplianceProfile profile) {
        LocalDate from = profile != null && profile.getDispatchPeriodStart() != null
                ? profile.getDispatchPeriodStart() : contract.getStartDate();
        LocalDate to = profile != null && profile.getDispatchPeriodEnd() != null
                ? profile.getDispatchPeriodEnd() : contract.getEndDate();
        return new DispatchLedgerRetention.Period(
                profile == null ? null : profile.getWorkplaceId(),
                profile == null ? null : profile.getWorkplaceUnitId(), from, to);
    }

    /** 有効な記録と就業実績と保存期限の内容hash（businessKey・renderInputHash用）。 */
    static String contentHash(List<DispatchLedgerData.Complaint> complaints,
                              List<DispatchLedgerData.Training> trainings,
                              List<DispatchLedgerData.Consulting> consultings,
                              List<DispatchLedgerData.Hearing> hearings,
                              List<DispatchLedgerData.Measure> measures,
                              List<DispatchLedgerData.WorkMonth> workMonths,
                              DispatchLedgerRetention.Result retention) {
        StringBuilder payload = new StringBuilder("DISPATCH_LEDGER_V2\n");
        complaints.forEach(row -> append(payload, "complaint", row));
        trainings.forEach(row -> append(payload, "training", row));
        consultings.forEach(row -> append(payload, "consulting", row));
        hearings.forEach(row -> append(payload, "hearing", row));
        measures.forEach(row -> append(payload, "measure", row));
        workMonths.forEach(row -> append(payload, "workMonth", row));
        append(payload, "retention", retention);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("台帳の内容hash計算に失敗しました", e);
        }
    }

    private static void append(StringBuilder payload, String kind, Object row) {
        String text = String.valueOf(row);
        payload.append(kind).append(':').append(text.length()).append(':').append(text)
                .append('\n');
    }
}
