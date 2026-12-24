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
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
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

    /**
     * 一覧（#1243）用の事前読込。契約件数によらず、履歴4種・就業実績・
     * 日次・同要員の他契約・その profile を各1回（IDが多いときは1000件ずつ）
     * まとめて読む。単件の assemble / retentionFor も同じ経路を使う。
     * 履歴は訂正・取消（supersedes）の判定を従来どおり保つため tenant 全体を
     * 1回だけ読む（従来は契約ごとに全体を読んでいた）。
     */
    public static final class BatchContext {
        private final List<ComplianceComplaintHistory> complaints;
        private final List<TrainingHistory> trainings;
        private final List<CareerConsultingHistory> consultings;
        private final List<EmploymentStabilityHistory> stability;
        private final Map<Long, List<WorkRecord>> workRecordsByContract;
        private final Map<Long, List<WorkRecordDaily>> dailiesByRecordId;
        private final Map<Long, List<Contract>> contractsByEngineer;
        private final Map<Long, ContractComplianceProfile> profileByContractId;

        private BatchContext(List<ComplianceComplaintHistory> complaints,
                             List<TrainingHistory> trainings,
                             List<CareerConsultingHistory> consultings,
                             List<EmploymentStabilityHistory> stability,
                             Map<Long, List<WorkRecord>> workRecordsByContract,
                             Map<Long, List<WorkRecordDaily>> dailiesByRecordId,
                             Map<Long, List<Contract>> contractsByEngineer,
                             Map<Long, ContractComplianceProfile> profileByContractId) {
            this.complaints = complaints;
            this.trainings = trainings;
            this.consultings = consultings;
            this.stability = stability;
            this.workRecordsByContract = workRecordsByContract;
            this.dailiesByRecordId = dailiesByRecordId;
            this.contractsByEngineer = contractsByEngineer;
            this.profileByContractId = profileByContractId;
        }
    }

    private static final int IN_CHUNK = 1000;

    private static <T> List<List<T>> chunks(Collection<T> values) {
        List<T> list = new ArrayList<>(values);
        List<List<T>> result = new ArrayList<>();
        for (int i = 0; i < list.size(); i += IN_CHUNK) {
            result.add(list.subList(i, Math.min(list.size(), i + IN_CHUNK)));
        }
        return result;
    }

    /** 対象契約ぶんの記録・就業実績・保存期限の材料をまとめて読む（#1243）。 */
    public BatchContext prepareBatch(Collection<Contract> contracts) {
        String tenantId = tenantResolver.currentTenantId();
        List<ComplianceComplaintHistory> complaints = effective(
                complaintMapper.selectList(new LambdaQueryWrapper<ComplianceComplaintHistory>()
                        .eq(ComplianceComplaintHistory::getTenantId, tenantId)
                        .orderByAsc(ComplianceComplaintHistory::getId)),
                ComplianceComplaintHistory::getEventId,
                ComplianceComplaintHistory::getSupersedesEventId,
                ComplianceComplaintHistory::getEventType);
        List<TrainingHistory> trainings = effective(
                trainingMapper.selectList(new LambdaQueryWrapper<TrainingHistory>()
                        .eq(TrainingHistory::getTenantId, tenantId)
                        .orderByAsc(TrainingHistory::getId)),
                TrainingHistory::getEventId, TrainingHistory::getSupersedesEventId,
                TrainingHistory::getEventType);
        List<CareerConsultingHistory> consultings = effective(
                consultingMapper.selectList(new LambdaQueryWrapper<CareerConsultingHistory>()
                        .eq(CareerConsultingHistory::getTenantId, tenantId)
                        .orderByAsc(CareerConsultingHistory::getId)),
                CareerConsultingHistory::getEventId, CareerConsultingHistory::getSupersedesEventId,
                CareerConsultingHistory::getEventType);
        List<EmploymentStabilityHistory> stability = effective(
                stabilityMapper.selectList(new LambdaQueryWrapper<EmploymentStabilityHistory>()
                        .eq(EmploymentStabilityHistory::getTenantId, tenantId)
                        .orderByAsc(EmploymentStabilityHistory::getId)),
                EmploymentStabilityHistory::getEventId,
                EmploymentStabilityHistory::getSupersedesEventId,
                EmploymentStabilityHistory::getEventType);

        Set<Long> contractIds = contracts.stream().map(Contract::getId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, List<WorkRecord>> workRecordsByContract = new HashMap<>();
        List<Long> workRecordIds = new ArrayList<>();
        for (List<Long> chunk : chunks(contractIds)) {
            for (WorkRecord record : workRecordMapper.selectList(
                    new LambdaQueryWrapper<WorkRecord>()
                            .in(WorkRecord::getContractId, chunk)
                            .eq(WorkRecord::getStatus, StatusConstants.WORK_RECORD_CONFIRMED))) {
                workRecordsByContract.computeIfAbsent(record.getContractId(),
                        key -> new ArrayList<>()).add(record);
                workRecordIds.add(record.getId());
            }
        }
        Map<Long, List<WorkRecordDaily>> dailiesByRecordId = new HashMap<>();
        for (List<Long> chunk : chunks(workRecordIds)) {
            for (WorkRecordDaily daily : workRecordDailyMapper.selectList(
                    new LambdaQueryWrapper<WorkRecordDaily>()
                            .in(WorkRecordDaily::getWorkRecordId, chunk)
                            .orderByAsc(WorkRecordDaily::getWorkDate))) {
                dailiesByRecordId.computeIfAbsent(daily.getWorkRecordId(),
                        key -> new ArrayList<>()).add(daily);
            }
        }

        Set<Long> engineerIds = contracts.stream().map(Contract::getEngineerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, List<Contract>> contractsByEngineer = new HashMap<>();
        Set<Long> otherContractIds = new java.util.HashSet<>(contractIds);
        for (List<Long> chunk : chunks(engineerIds)) {
            for (Contract other : contractMapper.selectList(
                    new LambdaQueryWrapper<Contract>()
                            .in(Contract::getEngineerId, chunk)
                            .eq(Contract::getContractType, "派遣"))) {
                contractsByEngineer.computeIfAbsent(other.getEngineerId(),
                        key -> new ArrayList<>()).add(other);
                otherContractIds.add(other.getId());
            }
        }
        Map<Long, ContractComplianceProfile> profileByContractId = new HashMap<>();
        for (List<Long> chunk : chunks(otherContractIds)) {
            for (ContractComplianceProfile profile : profileMapper.selectList(
                    new LambdaQueryWrapper<ContractComplianceProfile>()
                            .in(ContractComplianceProfile::getContractId, chunk))) {
                profileByContractId.putIfAbsent(profile.getContractId(), profile);
            }
        }
        return new BatchContext(complaints, trainings, consultings, stability,
                workRecordsByContract, dailiesByRecordId, contractsByEngineer,
                profileByContractId);
    }

    public DispatchLedgerData assemble(Contract contract, ContractComplianceProfile profile,
                                       ContractComplianceSnapshot snapshot,
                                       ContractComplianceWorkerSnapshot worker,
                                       LocalDate today, boolean stored) {
        return assembleBatch(prepareBatch(List.of(contract)), contract, profile, snapshot,
                worker, today, stored);
    }

    /** prepareBatch 済みの材料で1契約ぶんを組み立てる（追加SQLなし、#1243）。 */
    public DispatchLedgerData assembleBatch(BatchContext context, Contract contract,
                                            ContractComplianceProfile profile,
                                            ContractComplianceSnapshot snapshot,
                                            ContractComplianceWorkerSnapshot worker,
                                            LocalDate today, boolean stored) {
        Long contractId = contract.getId();
        Long workerId = contract.getEngineerId();

        List<ComplianceComplaintHistory> complaintRows = context.complaints.stream()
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

        List<DispatchLedgerData.Training> trainings = context.trainings.stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .sorted(Comparator.comparing(TrainingHistory::getStartedAt,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(TrainingHistory::getId))
                .map(row -> new DispatchLedgerData.Training(row.getStartedAt(), row.getEndedAt(),
                        row.getMinutes(), row.getContent(), row.getMethod(), row.getCategory(),
                        row.getPaidFlag(), row.getFreeFlag(), row.getAtHiringFlag()))
                .toList();

        List<DispatchLedgerData.Consulting> consultings = context.consultings.stream()
                .filter(row -> belongs(row.getContractId(), row.getWorkerId(), contractId, workerId))
                .sorted(Comparator.comparing(CareerConsultingHistory::getConsultingDate,
                                Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(CareerConsultingHistory::getId))
                .map(row -> new DispatchLedgerData.Consulting(row.getConsultingDate(),
                        row.getRequestedOn(), row.getConsultantName(), row.getMethod(),
                        row.getContent()))
                .toList();

        List<EmploymentStabilityHistory> stabilityRows = context.stability.stream()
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

        List<DispatchLedgerData.WorkMonth> workMonths = workMonths(context, contract, snapshot, today);
        DispatchLedgerRetention.Result retention = retention(context, contract, profile, worker,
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
    private List<DispatchLedgerData.WorkMonth> workMonths(BatchContext context, Contract contract,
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
        List<WorkRecord> records = context.workRecordsByContract
                .getOrDefault(contract.getId(), List.of());
        java.util.Map<String, WorkRecord> byMonth = records.stream()
                .collect(Collectors.toMap(WorkRecord::getWorkMonth, Function.identity(),
                        (a, b) -> a));
        Integer plannedBreak = plannedBreakMinutes(snapshot);
        List<DispatchLedgerData.WorkMonth> months = new ArrayList<>();
        for (YearMonth month = YearMonth.from(from);
             !month.isAfter(YearMonth.from(last)); month = month.plusMonths(1)) {
            WorkRecord record = byMonth.get(month.toString());
            List<WorkRecordDaily> dailies = record == null ? List.of()
                    : context.dailiesByRecordId.getOrDefault(record.getId(), List.of());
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
        return retentionForBatch(prepareBatch(List.of(contract)), contract, profile,
                employmentEnd, today);
    }

    /** prepareBatch 済みの材料で保存期限を出す（追加SQLなし、#1243）。 */
    public DispatchLedgerRetention.Result retentionForBatch(BatchContext context, Contract contract,
                                                            ContractComplianceProfile profile,
                                                            LocalDate employmentEnd,
                                                            LocalDate today) {
        boolean hasTrainingOrConsulting = hasEffectiveRecord(context, contract);
        ContractComplianceWorkerSnapshot worker = new ContractComplianceWorkerSnapshot();
        worker.setEmploymentTo(employmentEnd);
        return retention(context, contract, profile, worker, hasTrainingOrConsulting, today);
    }

    private boolean hasEffectiveRecord(BatchContext context, Contract contract) {
        boolean training = context.trainings.stream()
                .anyMatch(row -> belongs(row.getContractId(), row.getWorkerId(),
                        contract.getId(), contract.getEngineerId()));
        if (training) {
            return true;
        }
        return context.consultings.stream()
                .anyMatch(row -> belongs(row.getContractId(), row.getWorkerId(),
                        contract.getId(), contract.getEngineerId()));
    }

    private DispatchLedgerRetention.Result retention(BatchContext context, Contract contract,
                                                     ContractComplianceProfile profile,
                                                     ContractComplianceWorkerSnapshot worker,
                                                     boolean hasTrainingOrConsulting,
                                                     LocalDate today) {
        DispatchLedgerRetention.Period current = period(contract, profile);
        List<DispatchLedgerRetention.Period> periods = new ArrayList<>();
        periods.add(current);
        if (contract.getEngineerId() != null) {
            List<Contract> contracts = context.contractsByEngineer
                    .getOrDefault(contract.getEngineerId(), List.of());
            for (Contract other : contracts) {
                if (Objects.equals(other.getId(), contract.getId())) {
                    continue;
                }
                periods.add(period(other, context.profileByContractId.get(other.getId())));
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
