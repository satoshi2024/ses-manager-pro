package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.dto.dispatch.DispatchAnnualReportDtos.Adjustment;
import com.ses.dto.dispatch.DispatchAnnualReportDtos.Cell;
import com.ses.dto.dispatch.DispatchAnnualReportDtos.FaceTable;
import com.ses.dto.dispatch.DispatchAnnualReportDtos.Missing;
import com.ses.dto.dispatch.DispatchAnnualReportDtos.SourceItem;
import com.ses.entity.Customer;
import com.ses.entity.DispatchAnnualReportDraft;
import com.ses.entity.DispatchAnnualReportSnapshot;
import com.ses.entity.DispatchBusinessClassification;
import com.ses.entity.DispatchMarginPublication;
import com.ses.entity.DispatchMarginSnapshot;
import com.ses.entity.DispatchOffice;
import com.ses.entity.DispatchReportFieldLayout;
import com.ses.entity.DispatchReportSubmission;
import com.ses.entity.EngineerDispatchEmployment;
import com.ses.entity.LaborAgreement;
import com.ses.entity.SysUser;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchAnnualReportDraftMapper;
import com.ses.mapper.DispatchAnnualReportQueryMapper;
import com.ses.mapper.DispatchAnnualReportQueryMapper.ContractRow;
import com.ses.mapper.DispatchAnnualReportQueryMapper.RecordRow;
import com.ses.mapper.DispatchAnnualReportQueryMapper.WageRow;
import com.ses.mapper.DispatchAnnualReportQueryMapper.WorkRecordRow;
import com.ses.mapper.DispatchAnnualReportSnapshotMapper;
import com.ses.mapper.DispatchBusinessClassificationMapper;
import com.ses.mapper.DispatchMarginPublicationMapper;
import com.ses.mapper.DispatchMarginSnapshotMapper;
import com.ses.mapper.DispatchOfficeMapper;
import com.ses.mapper.DispatchReportFieldLayoutMapper;
import com.ses.mapper.DispatchReportSubmissionMapper;
import com.ses.mapper.EngineerDispatchEmploymentMapper;
import com.ses.mapper.LaborAgreementMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.DispatchAnnualReportService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.compliance.ComplianceWorkerSnapshotWriter;
import com.ses.service.compliance.InsuranceSubmissionStatus;
import com.ses.service.compliance.LimitationDateCalculator;
import com.ses.service.compliance.LimitationExemptionPeriods;
import com.ses.service.compliance.LimitationExemptionType;
import com.ses.service.dispatch.DispatchAnnualReportCalculator;
import com.ses.service.dispatch.DispatchAnnualReportExcelService;
import com.ses.service.dispatch.DispatchFiscalYear;
import com.ses.service.dispatch.DispatchWorkMonthCoverage;
import com.ses.service.dispatch.EmploymentStabilityOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 労働者派遣事業報告書（様式第11号）の集計と年3報告の期限（#1028）。
 *
 * <p>1〜6面は直前に終わった事業年度の実績、7〜9面は6月1日（土曜は6月3日、
 * 日曜は6月2日）の状況。第2面の人数は事業年度の末日にいる人の数。
 * 数えられないものは推測で埋めず不足一覧に先に出し、不足が残る間は確定できない。
 * 手で直した数字は理由と一緒に残し、計算した数字と並べて見せる。</p>
 *
 * <p>紹介予定派遣・日雇派遣は行わない初期値（#1019要判断5）のため、
 * その欄は手入力の既定0で出す。記録・集計は管理者とHRだけ。</p>
 *
 * <p>料金は税込み（税抜き前提の billing_amount を設定税率で換算）、
 * 賃金は手当・賞与を含む賃金月次（#1027）から数える。</p>
 */
@Service
@RequiredArgsConstructor
public class DispatchAnnualReportServiceImpl implements DispatchAnnualReportService {

    /** 期限前通知の段階（日数）。#1218: ちょうどの日でなく「以内」で判定する。 */
    static final List<Integer> REPORT_DEADLINE_NOTICE_DAYS = List.of(60, 30, 7);
    /** 期限後通知を出す上限（期限の翌日からこの日数以内に1回だけ）。 */
    static final int REPORT_DEADLINE_OVERDUE_NOTICE_DAYS = 30;

    private static final String CONFIG_TAX_RATE = "dispatch.margin.fee-tax-rate-percent";
    /** 締結し直さずに使っている協定は、一般賃金の確認書も報告書へ添付する（#1519）。 */
    private static final String WAGE_CONFIRMATION_ATTACH =
            "一般賃金と同等以上と確かめて協定をそのまま使っている場合は、その確認書も添付してください";
    private static final DateTimeFormatter CONFIRMED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 手入力欄の既定値（紹介予定・海外などは既定0。全労働者・請負売上は既定なし）。 */
    private static final Map<String, String> MANUAL_DEFAULTS = new LinkedHashMap<>();
    static {
        MANUAL_DEFAULTS.put("registeredWorkers", "0");
        MANUAL_DEFAULTS.put("registeredWorkersJune1", "0");
        MANUAL_DEFAULTS.put("overseasWorkers", "0");
        MANUAL_DEFAULTS.put("plannedIntroApplications", "0");
        MANUAL_DEFAULTS.put("plannedIntroDispatched", "0");
        MANUAL_DEFAULTS.put("plannedIntroIntroduced", "0");
        MANUAL_DEFAULTS.put("plannedIntroHired", "0");
        MANUAL_DEFAULTS.put("specificManufacturingWorkers", "0");
        MANUAL_DEFAULTS.put("consultationDeskTotal", "0");
        MANUAL_DEFAULTS.put("consultationDeskInternal", "0");
        MANUAL_DEFAULTS.put("consultationDeskExternal", "0");
        MANUAL_DEFAULTS.put("consultationDeskConcurrent", "0");
        MANUAL_DEFAULTS.put("consultationDeskConsultants", "0");
        MANUAL_DEFAULTS.put("relatedExcludedRetireeHours", "0");
    }

    private final DispatchAnnualReportQueryMapper queryMapper;
    private final DispatchOfficeMapper officeMapper;
    private final EngineerDispatchEmploymentMapper employmentMapper;
    private final DispatchBusinessClassificationMapper classificationMapper;
    private final DispatchReportFieldLayoutMapper layoutMapper;
    private final DispatchAnnualReportDraftMapper draftMapper;
    private final DispatchAnnualReportSnapshotMapper snapshotMapper;
    private final DispatchReportSubmissionMapper submissionMapper;
    private final CustomerMapper customerMapper;
    private final LaborAgreementMapper laborAgreementMapper;
    private final DispatchMarginSnapshotMapper marginSnapshotMapper;
    private final DispatchMarginPublicationMapper marginPublicationMapper;
    private final SysUserMapper sysUserMapper;
    private final ComplianceTenantResolver tenantResolver;
    private final SystemConfigService systemConfigService;
    private final AuditLogService auditLogService;
    private final NotificationService notificationService;
    private final DispatchAnnualReportExcelService excelService;
    private final Clock clock;

    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper =
            new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();

    // ---------------------------------------------------------------- 集計

    /** 集計の中間結果。 */
    private record Aggregation(DispatchOffice office, int fiscalYear, int formYear,
                               LocalDate periodStart, LocalDate periodEnd, LocalDate june1,
                               List<ContractRow> contracts,
                               List<WorkRecordRow> records, List<WorkRecordRow> confirmed,
                               List<WageRow> wages,
                               Map<Long, List<EngineerDispatchEmployment>> employments,
                               List<RecordRow> trainings, List<RecordRow> consultings,
                               List<RecordRow> stability,
                               List<DispatchBusinessClassification> classifications,
                               Map<String, String> manual, List<Adjustment> adjustments,
                               List<Missing> missing,
                               List<DispatchAnnualReportDtos.TrainingShortfall> shortfalls,
                               DispatchAnnualReportDtos.RelatedClient relatedClient,
                               boolean noResult, boolean agreementValidOnJune1) {
    }

    @Override
    public DispatchAnnualReportDtos.Summary summary(Long officeId, int fiscalYear) {
        assertAdminOrHr();
        requireFiscalYear(fiscalYear);
        DispatchAnnualReportDraft draft = findDraft(officeId, fiscalYear);
        Map<String, String> manual = draft == null ? Map.of() : readManual(draft.getManualJson());
        List<Adjustment> adjustments = draft == null ? List.of() : readAdjustments(draft.getAdjustmentJson());
        DispatchAnnualReportDtos.Summary summary =
                toSummary(aggregate(officeId, fiscalYear, manual, adjustments));
        summary.setDraftVersion(draft == null ? null : draft.getVersion());
        return summary;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchAnnualReportDtos.Summary saveDraft(DispatchAnnualReportDtos.SaveRequest request) {
        assertAdminOrHr();
        requireFiscalYear(request.getFiscalYear());
        validateAdjustments(request.getAdjustments());
        DispatchOffice office = requireOffice(request.getDispatchOfficeId());
        DispatchAnnualReportDraft draft = findDraft(office.getId(), request.getFiscalYear());
        if (draft == null) {
            draft = new DispatchAnnualReportDraft();
            draft.setTenantId(tenantId());
            draft.setDispatchOfficeId(office.getId());
            draft.setFiscalYear(request.getFiscalYear());
            draft.setVersion(0);
            draft.setManualJson(writeJson(request.getManual()));
            draft.setAdjustmentJson(writeJson(request.getAdjustments()));
            draftMapper.insert(draft);
        } else {
            // 版の無い保存も拒む（下書きが無いときに開いた画面から、先に作られた下書きを消さない）。
            if (!Objects.equals(request.getVersion(), draft.getVersion())) {
                throw BusinessException.of(409, "dispatchReport.error.versionConflict");
            }
            draft.setManualJson(writeJson(request.getManual()));
            draft.setAdjustmentJson(writeJson(request.getAdjustments()));
            if (draftMapper.updateById(draft) == 0) {
                throw BusinessException.of(409, "dispatchReport.error.versionConflict");
            }
        }
        DispatchAnnualReportDtos.Summary summary = toSummary(aggregate(office.getId(),
                request.getFiscalYear(), request.getManual(), request.getAdjustments()));
        summary.setDraftVersion(draft.getVersion());
        return summary;
    }

    /** 事業年度は画面の入力範囲（2000〜2100）だけ受け付ける（#1117）。 */
    private void requireFiscalYear(Integer fiscalYear) {
        DispatchFiscalYear.requireInRange(fiscalYear,
                "dispatchReport.error.fiscalYearRange");
    }

    private Aggregation aggregate(Long officeId, int fiscalYear,
                                  Map<String, String> manualInput,
                                  List<Adjustment> adjustments) {
        requireFiscalYear(fiscalYear);
        DispatchOffice office = requireOffice(officeId);
        if (office.getFiscalYearEndMonth() == null) {
            throw BusinessException.of(400, "dispatchReport.error.fiscalYearEndMonthMissing");
        }
        int endMonth = office.getFiscalYearEndMonth();
        int formYear = DispatchAnnualReportCalculator.formYear(fiscalYear, endMonth);
        LocalDate periodStart = DispatchAnnualReportCalculator.periodStartDate(fiscalYear, endMonth);
        LocalDate periodEnd = DispatchAnnualReportCalculator.periodEndDate(fiscalYear, endMonth);
        LocalDate june1 = DispatchAnnualReportCalculator.june1AsOf(formYear);
        YearMonth[] period = DispatchAnnualReportCalculator.fiscalPeriod(fiscalYear, endMonth);

        Map<String, String> manual = new LinkedHashMap<>(MANUAL_DEFAULTS);
        if (manualInput != null) {
            manualInput.forEach((k, v) -> {
                if (StringUtils.hasText(v)) {
                    manual.put(k, v.trim());
                }
            });
        }

        List<WorkRecordRow> records = queryMapper.selectWorkRecords(
                tenantId(), officeId, period[0].toString(), period[1].toString());
        // 稼働した契約だけを数える。実績のある契約は状態を問わず残す（#1272 HD-69）。
        Set<Long> recordedContractIds = records.stream()
                .map(WorkRecordRow::getContractId).collect(Collectors.toSet());
        List<ContractRow> contracts = queryMapper.selectOfficeContracts(tenantId(), officeId).stream()
                .filter(c -> dispatched(c) || recordedContractIds.contains(c.getContractId()))
                .toList();
        List<WorkRecordRow> confirmed = records.stream()
                .filter(r -> StatusConstants.WORK_RECORD_CONFIRMED.equals(r.getStatus()))
                .toList();
        List<WageRow> wages = queryMapper.selectWages(
                tenantId(), officeId, period[0].toString(), period[1].toString());
        Map<Long, List<EngineerDispatchEmployment>> employments = loadEmployments();
        List<RecordRow> trainings = effective(queryMapper.selectTrainings(tenantId()));
        List<RecordRow> consultings = effective(queryMapper.selectConsultings(tenantId()));
        List<RecordRow> stability = effective(queryMapper.selectStability(tenantId()));
        List<DispatchBusinessClassification> classifications = classifications(formYear);

        List<Missing> missing = new ArrayList<>();
        collectMissing(office, fiscalYear, periodStart, periodEnd, june1, contracts, records,
                confirmed, wages, employments, trainings, stability, manual, missing);

        DispatchAnnualReportDtos.RelatedClient related =
                relatedClient(period, manual, missing);
        List<DispatchAnnualReportDtos.TrainingShortfall> shortfalls =
                trainingShortfalls(contracts, trainings, employments, periodStart, periodEnd);
        boolean noResult = confirmed.stream()
                .map(r -> nz(r.getActualHours())).reduce(BigDecimal.ZERO, BigDecimal::add)
                .signum() <= 0;
        boolean agreementValid = laborAgreementMapper.selectList(
                        new LambdaQueryWrapper<LaborAgreement>()
                                .eq(LaborAgreement::getTenantId, tenantId())
                                .eq(LaborAgreement::getDispatchOfficeId, officeId)
                                .eq(LaborAgreement::getStatus, LaborAgreement.STATUS_ACTIVE)
                                .le(LaborAgreement::getValidFrom, june1)
                                .ge(LaborAgreement::getValidTo, june1))
                .stream().anyMatch(a -> a.getValidFrom() != null && a.getValidTo() != null);
        return new Aggregation(office, fiscalYear, formYear, periodStart, periodEnd, june1,
                contracts, records, confirmed, wages, employments, trainings, consultings,
                stability, classifications, manual,
                adjustments == null ? List.of() : adjustments,
                missing, shortfalls, related, noResult, agreementValid);
    }

    private Map<Long, List<EngineerDispatchEmployment>> loadEmployments() {
        return employmentMapper.selectList(new LambdaQueryWrapper<EngineerDispatchEmployment>()
                        .eq(EngineerDispatchEmployment::getTenantId, tenantId())
                        .orderByAsc(EngineerDispatchEmployment::getValidFrom))
                .stream().collect(Collectors.groupingBy(EngineerDispatchEmployment::getEngineerId));
    }

    /** 訂正・取消で置き換わった行と取消行を除く（#1022の記録の数え方）。 */
    static List<RecordRow> effective(List<RecordRow> all) {
        Set<String> superseded = all.stream()
                .map(RecordRow::getSupersedesEventId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return all.stream()
                .filter(row -> !"CANCELLED".equals(row.getEventType()))
                .filter(row -> !superseded.contains(row.getEventId()))
                .toList();
    }

    private List<DispatchBusinessClassification> classifications(int formYear) {
        List<DispatchBusinessClassification> rows = classificationMapper.selectList(
                new LambdaQueryWrapper<DispatchBusinessClassification>()
                        .eq(DispatchBusinessClassification::getTenantId, tenantId())
                        .eq(DispatchBusinessClassification::getFormYear, formYear)
                        .eq(DispatchBusinessClassification::getActiveFlag, 1)
                        .orderByAsc(DispatchBusinessClassification::getSortOrder));
        if (!rows.isEmpty()) {
            return rows;
        }
        // その年度の分類が無ければ、最も新しい年度の分類を使う（様式の版はsnapshotに残す）。
        List<DispatchBusinessClassification> all = classificationMapper.selectList(
                new LambdaQueryWrapper<DispatchBusinessClassification>()
                        .eq(DispatchBusinessClassification::getTenantId, tenantId())
                        .eq(DispatchBusinessClassification::getActiveFlag, 1)
                        .orderByDesc(DispatchBusinessClassification::getFormYear)
                        .orderByAsc(DispatchBusinessClassification::getSortOrder));
        if (all.isEmpty()) {
            return List.of();
        }
        int latest = all.get(0).getFormYear();
        return all.stream().filter(r -> r.getFormYear() == latest).toList();
    }

    // ---------------------------------------------------------------- 不足一覧

    private void collectMissing(DispatchOffice office, int fiscalYear,
                                LocalDate periodStart, LocalDate periodEnd, LocalDate june1,
                                List<ContractRow> contracts, List<WorkRecordRow> records,
                                List<WorkRecordRow> confirmed, List<WageRow> wages,
                                Map<Long, List<EngineerDispatchEmployment>> employments,
                                List<RecordRow> trainings, List<RecordRow> stability,
                                Map<String, String> manual, List<Missing> missing) {
        // 実績未確定の月
        for (WorkRecordRow record : records) {
            if (!StatusConstants.WORK_RECORD_CONFIRMED.equals(record.getStatus())) {
                Missing m = new Missing("UNCONFIRMED_RECORD", "作業実績が未確定",
                        record.getEngineerName() + " " + record.getWorkMonth()
                                + "（" + record.getStatus() + "）");
                m.setEngineerId(record.getEngineerId());
                m.setContractId(record.getContractId());
                m.setTargetMonth(record.getWorkMonth());
                missing.add(m);
            }
        }
        // 実績行そのものが無い月（契約ごとにまとめて出す）
        Set<String> recordKeys = records.stream()
                .map(r -> DispatchWorkMonthCoverage.key(r.getContractId(), r.getWorkMonth()))
                .collect(Collectors.toSet());
        for (ContractRow contract : contracts) {
            List<String> months = DispatchWorkMonthCoverage.missingMonths(contract,
                    YearMonth.from(periodStart), YearMonth.from(periodEnd), recordKeys);
            if (!months.isEmpty()) {
                Missing m = new Missing("MISSING_RECORD",
                        "作業実績が未作成の月（稼働が無い月は0時間で作成）",
                        contractLabel(contract) + " " + String.join("、", months));
                m.setEngineerId(contract.getEngineerId());
                m.setContractId(contract.getContractId());
                m.setTargetMonth(months.get(0));
                missing.add(m);
            }
        }
        // 派遣元事業所が決まっていない契約（どの事業所の集計にも入らない）
        for (ContractRow contract : queryMapper.selectContractsWithoutOffice(tenantId())) {
            if (!dispatched(contract)) {
                continue;
            }
            if (overlaps(contract, periodStart, periodEnd) || activeOn(contract, june1)) {
                Missing m = new Missing("MISSING_OFFICE", "派遣元事業所の無い契約",
                        contractLabel(contract));
                m.setEngineerId(contract.getEngineerId());
                m.setContractId(contract.getContractId());
                missing.add(m);
            }
        }
        // 業務の分類が決まらない賃金（業務別の平均に入れられない）
        for (WageRow wage : wages) {
            if (!StringUtils.hasText(wageClassification(contracts, wage))) {
                Missing m = new Missing("WAGE_CLASSIFICATION_UNDECIDED", "業務の分類が決まらない賃金",
                        engineerName(contracts, wage.getEngineerId()) + " " + wage.getTargetMonth()
                                + "（賃金に契約を指定するか、契約の業務の分類を登録してください）");
                m.setEngineerId(wage.getEngineerId());
                m.setContractId(wage.getContractId());
                m.setTargetMonth(wage.getTargetMonth());
                missing.add(m);
            }
        }
        // 賃金の無い月
        Map<String, Missing> missingWages = new LinkedHashMap<>();
        for (WorkRecordRow record : confirmed) {
            boolean covered = wages.stream().anyMatch(w ->
                    w.getEngineerId().equals(record.getEngineerId())
                            && w.getTargetMonth().equals(record.getWorkMonth())
                            && (w.getContractId() == null
                            || w.getContractId().equals(record.getContractId())));
            if (!covered) {
                String key = record.getEngineerId() + "|" + record.getWorkMonth();
                missingWages.computeIfAbsent(key, k -> {
                    Missing m = new Missing("MISSING_WAGE", "賃金の無い月",
                            record.getEngineerName() + " " + record.getWorkMonth());
                    m.setEngineerId(record.getEngineerId());
                    m.setTargetMonth(record.getWorkMonth());
                    return m;
                });
            }
        }
        missing.addAll(missingWages.values());

        // 期間に重なる契約・6月1日に続く契約の不足
        for (ContractRow contract : contracts) {
            boolean overlapsYear = overlaps(contract, periodStart, periodEnd);
            boolean activeJune1 = activeOn(contract, june1);
            if (!overlapsYear && !activeJune1) {
                continue;
            }
            if (!StringUtils.hasText(contract.getClassificationCode())) {
                Missing m = new Missing("MISSING_CLASSIFICATION", "業務の分類の無い契約",
                        contractLabel(contract));
                m.setContractId(contract.getContractId());
                m.setEngineerId(contract.getEngineerId());
                missing.add(m);
            }
            if (contract.getWorkplaceId() == null && overlapsYear) {
                Missing m = new Missing("MISSING_WORKPLACE", "就業事業所の無い契約",
                        contractLabel(contract));
                m.setContractId(contract.getContractId());
                missing.add(m);
            }
        }

        // 雇用条件の無い人（年度末日・6月1日・実績のある月）
        Set<Long> workerIds = new LinkedHashSet<>();
        contracts.stream().filter(c -> activeOn(c, periodEnd) || activeOn(c, june1))
                .forEach(c -> workerIds.add(c.getEngineerId()));
        confirmed.forEach(r -> workerIds.add(r.getEngineerId()));
        for (Long engineerId : workerIds) {
            if (employmentAt(employments, engineerId, periodEnd) == null
                    && employmentAt(employments, engineerId, june1) == null
                    && confirmed.stream().filter(r -> r.getEngineerId().equals(engineerId))
                    .noneMatch(r -> employmentAt(employments, engineerId,
                            YearMonth.parse(r.getWorkMonth()).atEndOfMonth()) != null)) {
                Missing m = new Missing("MISSING_EMPLOYMENT", "雇用条件の無い人",
                        engineerName(contracts, engineerId));
                m.setEngineerId(engineerId);
                missing.add(m);
            }
        }

        // 組織単位が分からず「同じ職場に1年以上派遣見込み」を判定できない人（#1521）
        contracts.stream().filter(c -> activeOn(c, periodEnd))
                .map(ContractRow::getEngineerId).distinct()
                .forEach(id -> {
                    WorkplaceProspectResult result = evaluateWorkplaceProspect(
                            contracts, employments, periodEnd, id);
                    if (result.prospect() != WorkplaceProspect.UNDECIDED) {
                        return;
                    }
                    Set<Long> undecidedIds = new LinkedHashSet<>(result.undecidedContractIds());
                    List<ContractRow> unknown = contracts.stream()
                            .filter(c -> undecidedIds.contains(c.getContractId()))
                            .toList();
                    Missing m = new Missing("MISSING_WORKPLACE_UNIT",
                            "組織単位が無く、同じ職場に1年以上派遣見込みかを判定できない人",
                            unknown.stream().map(this::contractLabel)
                                    .collect(Collectors.joining("、")));
                    m.setEngineerId(id);
                    m.setContractId(unknown.get(0).getContractId());
                    missing.add(m);
                });

        // 雇用安定措置の希望の期間（区分）の無い措置・希望聴取
        // （聴取も区分ごとに数えるため、区分が無いと内訳に入らない。#1101）
        for (RecordRow row : stability) {
            boolean hearing = "HEARING".equals(row.getRecordKind());
            if (!hearing && !"MEASURE".equals(row.getRecordKind())) {
                continue;
            }
            java.time.LocalDate recordOn = hearing ? row.getHearingOn() : row.getImplementedOn();
            if (recordOn == null
                    || recordOn.isBefore(periodStart)
                    || recordOn.isAfter(periodEnd)) {
                continue;
            }
            // 契約に付けていない記録も、要員がこの事業所の契約を持つなら
            // 集計・不足の両方に入れる（訓練と同じ officeWorker。片方だけ
            // 外すと計と内訳・不足が食い違う。#1101）。
            if (!officeWorker(contracts, row)) {
                continue;
            }
            if (!Set.of("A", "B", "C").contains(
                    row.getExpectedPeriodBand() == null ? "" : row.getExpectedPeriodBand())) {
                Missing m = new Missing("MISSING_EXPECTED_BAND",
                        "同じ組織単位で働く見込みの期間の区分（A・B・C）の無い"
                                + (hearing ? "希望聴取" : "措置"),
                        row.getWorkerName() + " " + recordOn);
                m.setEngineerId(row.getWorkerId());
                m.setContractId(row.getContractId());
                missing.add(m);
            }
        }

        // 2号措置の結果（就業した／しなかった）の無い・自由文のままの記録
        // （#1112・#1113）。結果が無いと「うち就業」が0のまま確定できてしまう。
        for (RecordRow row : stability) {
            if (!"MEASURE".equals(row.getRecordKind())
                    || !"NEW_DISPATCH_DESTINATION".equals(row.getMeasureType())
                    || row.getImplementedOn() == null
                    || row.getImplementedOn().isBefore(periodStart)
                    || row.getImplementedOn().isAfter(periodEnd)
                    || !officeWorker(contracts, row)) {
                continue;
            }
            if (!EmploymentStabilityOutcome.isDecidable(row.getOutcome())) {
                Missing m = new Missing("MISSING_MEASURE2_OUTCOME",
                        "2号措置（新たな派遣先の提供）の結果（就業した・就業しなかった）"
                                + "が選ばれていない措置",
                        row.getWorkerName() + " " + row.getImplementedOn());
                m.setEngineerId(row.getWorkerId());
                m.setContractId(row.getContractId());
                missing.add(m);
            }
        }

        // 訓練の区分・方法・有給・無償の不足
        for (RecordRow row : trainingsInYear(contracts, trainings, periodStart, periodEnd)) {
            if (!StringUtils.hasText(row.getCategory())) {
                missing.add(trainingMissing(row, "訓練の区分（キャリアアップ・安全衛生・その他）の無い記録"));
            } else if ("CAREER_PLAN".equals(row.getCategory())
                    && (row.getPaidFlag() == null || row.getFreeFlag() == null
                    || !StringUtils.hasText(row.getMethod()))) {
                missing.add(trainingMissing(row, "方法・有給・無償の無いキャリアアップ訓練"));
            }
            if (row.getMinutes() == null) {
                missing.add(trainingMissing(row, "実施時間（分）の無い訓練"));
            }
        }

        // 手入力の必須欄
        if (!StringUtils.hasText(manual.get("allWorkers"))) {
            missing.add(new Missing("MISSING_MANUAL", "全労働者の人数（手入力）",
                    "派遣労働者以外の者も含めた事業所の全労働者数を入れてください"));
        }
        if (!StringUtils.hasText(manual.get("contractingSales"))) {
            missing.add(new Missing("MISSING_MANUAL", "請負事業の売上高（手入力）",
                    "請負事業を行っていない場合は0を入れてください"));
        }
        boolean hasCareerTraining = trainingsInYear(contracts, trainings, periodStart, periodEnd)
                .stream().anyMatch(r -> "CAREER_PLAN".equals(r.getCategory())
                        && Integer.valueOf(1).equals(r.getPaidFlag())
                        && Integer.valueOf(1).equals(r.getFreeFlag()));
        if (hasCareerTraining && !StringUtils.hasText(manual.get("trainingCategory"))) {
            missing.add(new Missing("MISSING_MANUAL", "キャリアアップ訓練の対象の区分（手入力）",
                    "1 フルタイム（1年以上雇用見込み）・2 短時間勤務（1年以上雇用見込み）"
                            + "・3 1年未満雇用見込み の別を入れてください"));
        }
        if (!confirmed.isEmpty() && !StringUtils.hasText(manual.get("informationMethod"))
                && !informationMethodFromMargin(office.getId(), fiscalYear).isPresent()) {
            missing.add(new Missing("MISSING_MANUAL", "マージン率等の情報提供の方法（手入力）",
                    "インターネット・書類の備付け・その他 の別を入れてください"));
        }
    }

    private Missing trainingMissing(RecordRow row, String label) {
        Missing m = new Missing("MISSING_TRAINING", label,
                row.getWorkerName() + " " + row.getRecordDate() + " " + nzText(row.getContent()));
        m.setEngineerId(row.getWorkerId());
        m.setContractId(row.getContractId());
        return m;
    }

    /**
     * 情報提供の方法。公開した日のある記録を持つ最新の版を見て、その版にURLのある記録が
     * 1件でもあればインターネット、無ければその他（#1523）。
     */
    private java.util.Optional<String> informationMethodFromMargin(Long officeId, int fiscalYear) {
        List<DispatchMarginSnapshot> snapshots = marginSnapshotMapper.selectList(
                new LambdaQueryWrapper<DispatchMarginSnapshot>()
                        .eq(DispatchMarginSnapshot::getTenantId, tenantId())
                        .eq(DispatchMarginSnapshot::getDispatchOfficeId, officeId)
                        .eq(DispatchMarginSnapshot::getFiscalYear, fiscalYear)
                        .orderByDesc(DispatchMarginSnapshot::getVersionNo));
        for (DispatchMarginSnapshot snapshot : snapshots) {
            List<DispatchMarginPublication> publications = marginPublicationMapper.selectList(
                    new LambdaQueryWrapper<DispatchMarginPublication>()
                            .eq(DispatchMarginPublication::getTenantId, tenantId())
                            .eq(DispatchMarginPublication::getSnapshotId, snapshot.getId())
                            .isNotNull(DispatchMarginPublication::getPublishedDate));
            if (!publications.isEmpty()) {
                return java.util.Optional.of(publications.stream()
                        .anyMatch(p -> StringUtils.hasText(p.getPublishedUrl()))
                        ? "インターネット" : "その他");
            }
        }
        return java.util.Optional.empty();
    }

    // ---------------------------------------------------------------- 関係派遣先

    private DispatchAnnualReportDtos.RelatedClient relatedClient(YearMonth[] period,
                                                                 Map<String, String> manual,
                                                                 List<Missing> missing) {
        List<WorkRecordRow> all = queryMapper.selectAllConfirmedWorkRecords(
                tenantId(), period[0].toString(), period[1].toString());
        DispatchAnnualReportDtos.RelatedClient related =
                new DispatchAnnualReportDtos.RelatedClient();
        Map<Long, DispatchAnnualReportDtos.CustomerHours> byCustomer = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal relatedHours = BigDecimal.ZERO;
        for (WorkRecordRow record : all) {
            BigDecimal hours = nz(record.getActualHours());
            total = total.add(hours);
            boolean isRelated = Integer.valueOf(1).equals(record.getRelatedFlag());
            if (isRelated) {
                relatedHours = relatedHours.add(hours);
            }
            DispatchAnnualReportDtos.CustomerHours customer = byCustomer.computeIfAbsent(
                    record.getCustomerId(), id -> {
                        DispatchAnnualReportDtos.CustomerHours c =
                                new DispatchAnnualReportDtos.CustomerHours();
                        c.setCustomerId(id);
                        c.setCustomerName(record.getCustomerName());
                        c.setRelated(isRelated);
                        return c;
                    });
            customer.setHours(customer.getHours().add(hours));
        }
        BigDecimal excluded = parseDecimal(manual.get("relatedExcludedRetireeHours"));
        if (excluded.compareTo(relatedHours) > 0) {
            missing.add(new Missing("RELATED_EXCLUDED_TOO_LARGE",
                    "60歳以上の定年退職者分の除外時間が関係派遣先の時間を超えています",
                    "除外時間 " + plain(excluded) + "時間 / 関係派遣先 " + plain(relatedHours) + "時間"));
        }
        related.setTotalHours(total);
        related.setRelatedHours(relatedHours);
        related.setExcludedRetireeHours(excluded);
        related.setRatioPercent(DispatchAnnualReportCalculator
                .relatedRatioPercent(relatedHours, excluded, total));
        related.setOverLimit(related.getRatioPercent() != null
                && related.getRatioPercent()
                .compareTo(DispatchAnnualReportCalculator.RELATED_RATIO_LIMIT_PERCENT) > 0);
        related.setCustomers(byCustomer.values().stream()
                .sorted(Comparator.comparing(
                        DispatchAnnualReportDtos.CustomerHours::getHours).reversed())
                .toList());
        return related;
    }

    // ---------------------------------------------------------------- 年8時間不足

    private List<DispatchAnnualReportDtos.TrainingShortfall> trainingShortfalls(
            List<ContractRow> contracts, List<RecordRow> trainings,
            Map<Long, List<EngineerDispatchEmployment>> employments,
            LocalDate periodStart, LocalDate periodEnd) {
        Map<Long, BigDecimal> hoursByWorker = new HashMap<>();
        for (RecordRow row : trainingsInYear(contracts, trainings, periodStart, periodEnd)) {
            if (!"CAREER_PLAN".equals(row.getCategory())
                    || !Integer.valueOf(1).equals(row.getPaidFlag())
                    || !Integer.valueOf(1).equals(row.getFreeFlag())
                    || row.getWorkerId() == null) {
                continue;
            }
            hoursByWorker.merge(row.getWorkerId(),
                    BigDecimal.valueOf(row.getMinutes() == null ? 0 : row.getMinutes())
                            .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP),
                    BigDecimal::add);
        }
        Set<Long> workers = new LinkedHashSet<>();
        contracts.stream().filter(c -> overlaps(c, periodStart, periodEnd))
                .forEach(c -> workers.add(c.getEngineerId()));
        List<DispatchAnnualReportDtos.TrainingShortfall> result = new ArrayList<>();
        for (Long engineerId : workers) {
            EngineerDispatchEmployment employment =
                    employmentAt(employments, engineerId, periodEnd);
            if (employment == null || !oneYearProspect(employment, periodStart)) {
                continue;
            }
            BigDecimal hours = hoursByWorker.getOrDefault(engineerId, BigDecimal.ZERO);
            if (hours.compareTo(BigDecimal.valueOf(8)) < 0) {
                DispatchAnnualReportDtos.TrainingShortfall dto =
                        new DispatchAnnualReportDtos.TrainingShortfall();
                dto.setEngineerId(engineerId);
                dto.setEngineerName(engineerName(contracts, engineerId));
                dto.setCareerTrainingHours(hours);
                dto.setNote("1年以上の雇用見込み。フルタイムの別は雇用条件に無いため確認してください");
                result.add(dto);
            }
        }
        return result;
    }

    /** 開始日から終了日まで1年以上あるか。終了日も含めて数える（4月1日〜翌年3月31日は1年）。 */
    private static boolean coversOneYear(LocalDate start, LocalDate end) {
        return !end.isBefore(start.plusYears(1).minusDays(1));
    }

    /** 1年以上の雇用見込みか（無期、または雇用期間の終わりが年度の始めから1年以上先）。 */
    private boolean oneYearProspect(EngineerDispatchEmployment employment, LocalDate periodStart) {
        if (EngineerDispatchEmployment.TERM_INDEFINITE.equals(employment.getEmploymentTermType())) {
            return true;
        }
        return employment.getEmploymentEndDate() != null
                && coversOneYear(periodStart, employment.getEmploymentEndDate());
    }

    // ---------------------------------------------------------------- 面ごとの表

    private DispatchAnnualReportDtos.Summary toSummary(Aggregation agg) {
        DispatchAnnualReportDtos.Summary summary = new DispatchAnnualReportDtos.Summary();
        summary.setDispatchOfficeId(agg.office().getId());
        summary.setOfficeName(agg.office().getName());
        summary.setFiscalYear(agg.fiscalYear());
        summary.setFormYear(agg.formYear());
        summary.setPeriodStartDate(agg.periodStart());
        summary.setPeriodEndDate(agg.periodEnd());
        summary.setJune1AsOfDate(agg.june1());
        summary.setNoResult(agg.noResult());
        summary.setNoResultLabel(agg.noResult() ? "労働者派遣事業の実績無" : null);
        summary.setAgreementValidOnJune1(agg.agreementValidOnJune1());
        summary.setAgreementAttachmentNote(agg.agreementValidOnJune1()
                ? "6月1日の時点で有効な労使協定があります。写しを添付してください。" + WAGE_CONFIRMATION_ATTACH
                : "6月1日の時点で有効な労使協定はありません");
        summary.setFaces(buildFaces(agg));
        summary.setMissing(agg.missing());
        summary.setTrainingShortfalls(agg.shortfalls());
        summary.setDeadlines(deadlines(agg.office(), agg.fiscalYear()));
        summary.setRelatedClient(agg.relatedClient());
        summary.setManual(agg.manual());
        summary.setAdjustments(agg.adjustments());
        summary.setConfirmable(agg.missing().isEmpty());
        summary.setTranscriptionNote(DispatchAnnualReportExcelService.TRANSCRIPTION_NOTE);
        return summary;
    }

    private List<FaceTable> buildFaces(Aggregation agg) {
        Map<Integer, FaceTable> faces = new TreeMap<>();
        for (int face = 1; face <= 9; face++) {
            FaceTable table = new FaceTable();
            table.setFace(face);
            table.setTitle(faceTitle(agg, face));
            faces.put(face, table);
        }
        face1(agg, faces.get(1));
        face2(agg, faces.get(2));
        face3And4(agg, faces);
        face5(agg, faces.get(5));
        face6(agg, faces.get(6));
        face7And8(agg, faces);
        face9(agg, faces.get(9));
        // 手修正を計算値と並べて付ける。
        Map<String, Adjustment> byKey = agg.adjustments().stream()
                .collect(Collectors.toMap(Adjustment::getFieldKey, a -> a, (a, b) -> b));
        for (FaceTable table : faces.values()) {
            for (Cell cell : table.getCells()) {
                Adjustment adjustment = byKey.get(cell.getFieldKey());
                if (adjustment != null) {
                    cell.setComputedValue(cell.getValue());
                    cell.setAdjustedValue(adjustment.getValue());
                    cell.setAdjustmentReason(adjustment.getReason());
                    cell.setValue(adjustment.getValue());
                } else {
                    cell.setComputedValue(cell.getValue());
                }
            }
        }
        // 欄並び設定表の面の順に並べる（設定が無ければ面の番号順）。
        List<DispatchReportFieldLayout> layout = layoutMapper.selectList(
                new LambdaQueryWrapper<DispatchReportFieldLayout>()
                        .eq(DispatchReportFieldLayout::getTenantId, tenantId())
                        .eq(DispatchReportFieldLayout::getFormYear, agg.formYear())
                        .eq(DispatchReportFieldLayout::getReportKind,
                                DispatchReportSubmission.KIND_FORM11)
                        .orderByAsc(DispatchReportFieldLayout::getSortOrder));
        if (layout.isEmpty()) {
            return new ArrayList<>(faces.values());
        }
        List<FaceTable> ordered = new ArrayList<>();
        for (DispatchReportFieldLayout row : layout) {
            FaceTable table = faces.remove(row.getFaceNo());
            if (table != null) {
                if (StringUtils.hasText(row.getLabel())) {
                    table.setTitle(row.getLabel());
                }
                ordered.add(table);
            }
        }
        ordered.addAll(faces.values());
        return ordered;
    }

    private String faceTitle(Aggregation agg, int face) {
        return switch (face) {
            case 1 -> "第1面 事業所・報告対象期間";
            case 2 -> "第2面 年度報告（人数・売上・派遣先・訓練・紹介予定・雇用安定措置）";
            case 3 -> "第3面 （9）① 業務別派遣料金及び派遣労働者の賃金";
            case 4 -> "第4面 （9）① 業務別派遣料金及び派遣労働者の賃金（続）";
            case 5 -> "第5面 （9）② 日雇派遣・（10）マージン率等の情報提供の状況";
            case 6 -> "第6面 （11）キャリアアップ措置の実績";
            case 7 -> "第7面 6月1日現在の状況（" + agg.june1() + "）";
            case 8 -> "第8面 6月1日現在の状況（続）";
            default -> "第9面 6月1日現在の状況（日雇・登録者・保険）";
        };
    }

    private void face1(Aggregation agg, FaceTable table) {
        addCell(table, "1.4", "4 事業所の名称", agg.office().getName(), null, List.of());
        addCell(table, "1.license", "許可番号", nzText(agg.office().getLicenseNumber()), null, List.of());
        addCell(table, "1.8", "8 事業年度の開始の日及び当該事業年度の終了の日",
                agg.periodStart() + " ～ " + agg.periodEnd(), null, List.of());
        addCell(table, "1.deadline", "提出期限",
                String.valueOf(DispatchAnnualReportCalculator.form11Deadline(agg.formYear())),
                null, List.of());
        addCell(table, "1.agreement", "労使協定の写しの添付",
                agg.agreementValidOnJune1()
                        ? "6月1日の時点で有効な労使協定の写しを添付してください。" + WAGE_CONFIRMATION_ATTACH
                        : "6月1日の時点で有効な労使協定はありません", null, List.of());
        if (agg.noResult()) {
            addCell(table, "1.noResult", "実績", "労働者派遣事業の実績無", null, List.of());
        }
    }

    private void face2(Aggregation agg, FaceTable table) {
        // （1）派遣労働者数等雇用実績（報告対象期間末日現在）
        List<ContractRow> activeEnd = agg.contracts().stream()
                .filter(c -> activeOn(c, agg.periodEnd())).toList();
        Map<Long, ContractRow> workerContract = new LinkedHashMap<>();
        activeEnd.forEach(c -> workerContract.putIfAbsent(c.getEngineerId(), c));
        addCell(table, "2.1.all", "（1）①全労働者（手入力）",
                nzText(agg.manual().get("allWorkers")), "人", List.of());
        for (String[] row : new String[][]{
                {"total", "②派遣労働者総計", null},
                {"indefinite", "③無期雇用派遣労働者", EngineerDispatchEmployment.TERM_INDEFINITE},
                {"fixed", "④有期雇用派遣労働者", EngineerDispatchEmployment.TERM_FIXED_TERM}}) {
            List<Long> workers = workerContract.keySet().stream()
                    .filter(id -> row[2] == null
                            || row[2].equals(termAt(agg, id, agg.periodEnd())))
                    .toList();
            List<Long> over1y = workers.stream()
                    .filter(id -> continuousOver1Year(agg, id, agg.periodEnd())).toList();
            List<Long> under1y = workers.stream()
                    .filter(id -> !continuousOver1Year(agg, id, agg.periodEnd())
                            && continuousStart(agg, id, agg.periodEnd()) != null).toList();
            addCountCell(table, "2.1." + row[0] + ".total", "（1）" + row[1] + " 計",
                    workers, agg);
            addCountCell(table, "2.1." + row[0] + ".over1y",
                    "（1）" + row[1] + " 通算雇用期間が1年以上の派遣労働者", over1y, agg);
            addCountCell(table, "2.1." + row[0] + ".over1yProspect",
                    "（1）" + row[1] + " うち同じ職場に1年以上派遣見込みの者",
                    over1y.stream().filter(id -> sameWorkplaceProspect(agg, id)).toList(), agg);
            addCountCell(table, "2.1." + row[0] + ".under1y",
                    "（1）" + row[1] + " 通算雇用期間が1年未満の派遣労働者", under1y, agg);
            addCountCell(table, "2.1." + row[0] + ".under1yProspect",
                    "（1）" + row[1] + " うち同じ職場に1年以上派遣見込みの者",
                    under1y.stream().filter(id -> sameWorkplaceProspect(agg, id)).toList(), agg);
        }
        addCell(table, "2.1.daily", "（1）⑤日雇派遣労働者（行わない初期値）", "0", "人", List.of());
        addCell(table, "2.1.registered", "（1）⑥登録者（手入力）",
                agg.manual().get("registeredWorkers"), "人", List.of());

        // （2）売上高（税込み）・（3）請負売上・（4）海外派遣
        BigDecimal sales = DispatchAnnualReportCalculator.taxIncluded(
                agg.confirmed().stream().map(r -> nz(r.getBillingAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add),
                taxRatePercent());
        addCell(table, "2.2.sales", "（2）労働者派遣事業の売上高（税込み）",
                plain(sales), "円", workRecordSources(agg.confirmed()));
        addCell(table, "2.3.contractingSales", "（3）請負事業の売上高（手入力）",
                nzText(agg.manual().get("contractingSales")), "円", List.of());
        addCell(table, "2.4.overseas", "（4）海外派遣労働者数（手入力）",
                agg.manual().get("overseasWorkers"), "人", List.of());

        // （5）派遣先に関する事項
        List<ContractRow> yearContracts = agg.contracts().stream()
                .filter(c -> overlaps(c, agg.periodStart(), agg.periodEnd())).toList();
        Map<Long, ContractRow> workplaces = new LinkedHashMap<>();
        yearContracts.stream().filter(c -> c.getWorkplaceId() != null)
                .forEach(c -> workplaces.putIfAbsent(c.getWorkplaceId(), c));
        addCell(table, "2.5.workplaceCount", "（5）①派遣先事業所数（実数）",
                String.valueOf(workplaces.size()), "事業所",
                workplaces.values().stream().map(c -> new SourceItem("WORKPLACE",
                        c.getWorkplaceId(), nzText(c.getWorkplaceName()),
                        nzText(c.getCustomerName()))).toList());
        List<ContractRow> concluded = agg.contracts().stream()
                .filter(c -> {
                    LocalDate concludedOn = c.getContractDate() != null
                            ? c.getContractDate() : c.getStartDate();
                    return concludedOn != null
                            && !concludedOn.isBefore(agg.periodStart())
                            && !concludedOn.isAfter(agg.periodEnd());
                }).toList();
        addCell(table, "2.5.contractCount", "（5）②労働者派遣契約の期間別件数 総件数（延べ件数）",
                String.valueOf(concluded.size()), "件", contractSources(concluded));
        String[][] bands = {
                {"le1d", "1日以下のもの"}, {"le7d", "1日を超え7日以下のもの"},
                {"le1m", "7日を超え1月以下のもの"}, {"le2m", "1月を超え2月以下のもの"},
                {"le3m", "2月を超え3月以下のもの"}, {"le6m", "3月を超え6月以下のもの"},
                {"le12m", "6月を超え12月以下のもの"}, {"le3y", "1年を超え3年以下のもの"},
                {"over3y", "3年を超えるもの"}};
        for (int i = 0; i < bands.length; i++) {
            int band = i;
            List<ContractRow> inBand = concluded.stream()
                    .filter(c -> contractPeriodBand(c) == band).toList();
            addCell(table, "2.5.contractBand." + bands[i][0],
                    "（5）②労働者派遣契約の期間別件数 " + bands[i][1],
                    String.valueOf(inBand.size()), "件", contractSources(inBand));
        }
        // ③主な派遣先事業主（取引額上位5社）
        Map<Long, BigDecimal> byCustomer = new LinkedHashMap<>();
        Map<Long, ContractRow> customerContract = new HashMap<>();
        for (WorkRecordRow record : agg.confirmed()) {
            byCustomer.merge(record.getCustomerId(), nz(record.getBillingAmount()),
                    BigDecimal::add);
        }
        agg.contracts().forEach(c -> customerContract.putIfAbsent(c.getCustomerId(), c));
        List<Map.Entry<Long, BigDecimal>> top5 = byCustomer.entrySet().stream()
                .sorted(Map.Entry.<Long, BigDecimal>comparingByValue().reversed())
                .limit(5).toList();
        for (int i = 0; i < top5.size(); i++) {
            Long topCustomerId = top5.get(i).getKey();
            ContractRow contract = customerContract.get(topCustomerId);
            addCell(table, "2.5.topCustomer." + (i + 1),
                    "（5）③主な派遣先事業主（取引額上位5社）" + (i + 1) + "位",
                    (contract == null ? "" : nzText(contract.getCustomerName()))
                            + "（" + (contract == null ? "" : nzText(contract.getCustomerAddress()))
                            + "）取引額（税込み）"
                            + plain(DispatchAnnualReportCalculator.taxIncluded(
                            top5.get(i).getValue(), taxRatePercent())) + "円",
                    null,
                    agg.confirmed().stream()
                            .filter(r -> r.getCustomerId().equals(topCustomerId))
                            .map(this::workRecordSource).toList());
        }

        // （6）教育訓練（キャリアアップに資するものを除く）
        trainingFace2(agg, table, "SAFETY_HEALTH", "2.6.safety",
                "（6）①労働安全衛生法第59条の規定に基づく安全衛生教育", 5);
        trainingFace2(agg, table, "OTHER", "2.6.other",
                "（6）②その他の教育訓練", 3);

        // （7）紹介予定派遣（行わない初期値・手入力）
        addCell(table, "2.7.applications", "（7）イ 紹介予定派遣に係る労働者派遣契約の申込人数（手入力）",
                agg.manual().get("plannedIntroApplications"), "人", List.of());
        addCell(table, "2.7.dispatched", "（7）ロ 紹介予定派遣により労働者派遣をした労働者数（手入力）",
                agg.manual().get("plannedIntroDispatched"), "人", List.of());
        addCell(table, "2.7.introduced", "（7）ハ 紹介予定派遣において職業紹介を実施した労働者数（手入力）",
                agg.manual().get("plannedIntroIntroduced"), "人", List.of());
        addCell(table, "2.7.hired", "（7）ニ 紹介予定派遣により職業紹介を経て直接雇用に結びついた労働者数（手入力）",
                agg.manual().get("plannedIntroHired"), "人", List.of());

        // （8）雇用安定措置
        stabilityCells(agg, table);
    }

    /** 契約期間の区分（0=1日以下 … 8=3年超、-1=終了日なしで不明）。 */
    private int contractPeriodBand(ContractRow contract) {
        if (contract.getStartDate() == null || contract.getEndDate() == null) {
            return -1;
        }
        LocalDate start = contract.getStartDate();
        LocalDate end = contract.getEndDate();
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days <= 1) {
            return 0;
        }
        if (days <= 7) {
            return 1;
        }
        if (!end.isAfter(start.plusMonths(1).minusDays(1))) {
            return 2;
        }
        if (!end.isAfter(start.plusMonths(2).minusDays(1))) {
            return 3;
        }
        if (!end.isAfter(start.plusMonths(3).minusDays(1))) {
            return 4;
        }
        if (!end.isAfter(start.plusMonths(6).minusDays(1))) {
            return 5;
        }
        if (!end.isAfter(start.plusMonths(12).minusDays(1))) {
            return 6;
        }
        if (!end.isAfter(start.plusYears(3).minusDays(1))) {
            return 7;
        }
        return 8;
    }

    private void trainingFace2(Aggregation agg, FaceTable table, String category,
                               String keyPrefix, String label, int maxCourses) {
        List<RecordRow> rows = trainingsInYear(agg.contracts(), agg.trainings(),
                agg.periodStart(), agg.periodEnd()).stream()
                .filter(r -> category.equals(r.getCategory())).toList();
        Map<String, List<RecordRow>> courses = new LinkedHashMap<>();
        rows.forEach(r -> courses.computeIfAbsent(nzText(r.getContent()),
                k -> new ArrayList<>()).add(r));
        int index = 0;
        for (Map.Entry<String, List<RecordRow>> course : courses.entrySet()) {
            index++;
            if (index > maxCourses) {
                addCell(table, keyPrefix + ".overflow",
                        label + "（" + maxCourses + "コースを超える分は別紙）",
                        String.valueOf(courses.size() - maxCourses), "コース", List.of());
                break;
            }
            List<RecordRow> courseRows = course.getValue();
            Set<Long> persons = courseRows.stream().map(RecordRow::getWorkerId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            BigDecimal totalHours = courseRows.stream()
                    .map(r -> BigDecimal.valueOf(r.getMinutes() == null ? 0 : r.getMinutes())
                            .divide(BigDecimal.valueOf(60), 4, RoundingMode.HALF_UP))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal perPerson = DispatchAnnualReportCalculator
                    .face2TrainingHoursPerPerson(totalHours, persons.size());
            String method = courseRows.stream().map(RecordRow::getMethod)
                    .filter(StringUtils::hasText).findFirst().orElse("");
            addCell(table, keyPrefix + "." + index,
                    label + " " + course.getKey()
                            + "（方法 " + methodLabel(method) + "）",
                    "受講した派遣労働者数 " + persons.size() + "人 / 1人当たりの平均実施時間 "
                            + (perPerson == null ? "-" : perPerson.toPlainString()) + "時間",
                    null, recordSources(courseRows));
        }
        if (courses.isEmpty()) {
            addCell(table, keyPrefix + ".none", label, "0", "コース", List.of());
        }
    }

    private void stabilityCells(Aggregation agg, FaceTable table) {
        List<RecordRow> measures = agg.stability().stream()
                .filter(r -> "MEASURE".equals(r.getRecordKind()))
                .filter(r -> r.getImplementedOn() != null
                        && !r.getImplementedOn().isBefore(agg.periodStart())
                        && !r.getImplementedOn().isAfter(agg.periodEnd()))
                .filter(r -> officeWorker(agg.contracts(), r))
                .toList();
        List<RecordRow> hearings = agg.stability().stream()
                .filter(r -> "HEARING".equals(r.getRecordKind()))
                .filter(r -> r.getHearingOn() != null
                        && !r.getHearingOn().isBefore(agg.periodStart())
                        && !r.getHearingOn().isAfter(agg.periodEnd()))
                .filter(r -> officeWorker(agg.contracts(), r))
                .toList();
        String[][] bandRows = {
                {"A", "A 同一の組織単位に継続して3年間派遣される見込みがある者"},
                {"B", "B 同一の組織単位に継続して1年以上3年未満派遣される見込みがある者"},
                {"C", "C A及びB以外の者で派遣元に雇用された期間が通算1年以上の者"},
                {"TOTAL", "計"}};
        String[][] columns = {
                {"target", "対象派遣労働者数"},
                {"measure1", "第1号の措置（派遣先への直接雇用の依頼）を講じた人数"},
                {"measure1Hired", "うち、派遣先で雇用された人数"},
                {"measure2", "第2号の措置（新たな派遣先の提供）を講じた人数"},
                {"measure2Started", "うち、新たな派遣先で就業した人数"},
                {"measure3", "第3号の措置（派遣元で派遣労働者以外の労働者として無期雇用）を講じた人数"},
                {"measure4Training", "第4号の措置 教育訓練（雇用を維持したままのものに限る）"},
                {"measure4PlannedIntro", "第4号の措置 紹介予定派遣"},
                {"measure4Other", "第4号の措置 左記以外のその他の措置"},
                {"none", "第1号から第4号までのいずれの措置も講じなかった人数"}};
        for (String[] bandRow : bandRows) {
            String band = bandRow[0];
            List<RecordRow> bandMeasures = measures.stream()
                    .filter(r -> "TOTAL".equals(band) || band.equals(r.getExpectedPeriodBand()))
                    .toList();
            Set<Long> target = new LinkedHashSet<>();
            hearings.stream()
                    .filter(r -> "TOTAL".equals(band) || band.equals(r.getExpectedPeriodBand()))
                    .forEach(r -> {
                        if (r.getWorkerId() != null) {
                            target.add(r.getWorkerId());
                        }
                    });
            bandMeasures.forEach(r -> {
                if (r.getWorkerId() != null) {
                    target.add(r.getWorkerId());
                }
            });
            Set<Long> anyMeasure = bandMeasures.stream().map(RecordRow::getWorkerId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            for (String[] column : columns) {
                List<Long> workers = switch (column[0]) {
                    case "target" -> new ArrayList<>(target);
                    case "none" -> target.stream()
                            .filter(id -> !anyMeasure.contains(id)).toList();
                    case "measure1" -> measureWorkers(bandMeasures, "DIRECT_HIRE_REQUEST", false);
                    case "measure1Hired" -> measureWorkers(bandMeasures, "DIRECT_HIRE_REQUEST", true);
                    case "measure2" -> measureWorkers(bandMeasures, "NEW_DISPATCH_DESTINATION", false);
                    case "measure2Started" -> bandMeasures.stream()
                            .filter(r -> "NEW_DISPATCH_DESTINATION".equals(r.getMeasureType()))
                            // 自由文の部分一致では数えない（#1113）。
                            .filter(r -> EmploymentStabilityOutcome.isStarted(r.getOutcome()))
                            .map(RecordRow::getWorkerId).filter(Objects::nonNull)
                            .distinct().toList();
                    case "measure3" -> measureWorkers(bandMeasures,
                            "INDEFINITE_EMPLOYMENT_SOURCE", false);
                    case "measure4Training" -> measureWorkers(bandMeasures,
                            "CONTINUED_EMPLOYMENT_TRAINING", false);
                    case "measure4PlannedIntro" -> measureWorkers(bandMeasures,
                            "PLANNED_INTRODUCTION_DISPATCH", false);
                    default -> measureWorkers(bandMeasures, "OTHER_MEASURE", false);
                };
                addCountCell(table, "2.8." + band + "." + column[0],
                        "（8）雇用安定措置 " + bandRow[1] + " " + column[1], workers, agg);
            }
        }
    }

    private List<Long> measureWorkers(List<RecordRow> measures, String measureType,
                                      boolean clientAcceptedOnly) {
        return measures.stream()
                .filter(r -> measureType.equals(r.getMeasureType()))
                .filter(r -> !clientAcceptedOnly
                        || Integer.valueOf(1).equals(r.getClientAccepted()))
                .map(RecordRow::getWorkerId).filter(Objects::nonNull)
                .distinct().toList();
    }

    private void face3And4(Aggregation agg, Map<Integer, FaceTable> faces) {
        // 業務別の料金（税込み）と賃金。分類の無い実績・賃金は不足一覧に出し、ここには入れない。
        Map<String, List<WorkRecordRow>> feeByCode = new LinkedHashMap<>();
        agg.confirmed().stream()
                .filter(r -> StringUtils.hasText(r.getClassificationCode()))
                .forEach(r -> feeByCode.computeIfAbsent(r.getClassificationCode(),
                        k -> new ArrayList<>()).add(r));
        Map<String, List<WageRow>> wageByCode = new LinkedHashMap<>();
        for (WageRow wage : agg.wages()) {
            String code = wageClassification(agg.contracts(), wage);
            if (StringUtils.hasText(code)) {
                wageByCode.computeIfAbsent(code, k -> new ArrayList<>()).add(wage);
            }
        }
        Map<String, DispatchBusinessClassification> master = agg.classifications().stream()
                .collect(Collectors.toMap(DispatchBusinessClassification::getCode, c -> c,
                        (a, b) -> a));
        Set<String> codes = new LinkedHashSet<>();
        agg.classifications().forEach(c -> codes.add(c.getCode()));
        codes.addAll(feeByCode.keySet());
        codes.addAll(wageByCode.keySet());

        Map<String, List<Long>> averagesByColumn = new LinkedHashMap<>();
        for (String code : codes) {
            List<WorkRecordRow> feeRows = feeByCode.getOrDefault(code, List.of());
            List<WageRow> wageRows = wageByCode.getOrDefault(code, List.of());
            if (feeRows.isEmpty() && wageRows.isEmpty()) {
                continue;
            }
            DispatchBusinessClassification classification = master.get(code);
            int face = classification == null ? 3 : classification.getFaceNo();
            String name = classification == null ? code : classification.getName();
            FaceTable table = faces.get(face);
            String prefix = face + ".9." + code;
            String labelPrefix = "（9）① " + code + " " + name + " ";

            addAverageCell(table, averagesByColumn, "feeAverage", prefix + ".feeAverage",
                    labelPrefix + "派遣料金 派遣労働者平均（税込み）",
                    feeAverage(agg, feeRows, null), workRecordSources(feeRows));
            addAverageCell(table, averagesByColumn, "feeIndefinite", prefix + ".feeIndefinite",
                    labelPrefix + "派遣料金 無期雇用派遣労働者（税込み）",
                    feeAverage(agg, feeRows, EngineerDispatchEmployment.TERM_INDEFINITE),
                    workRecordSources(feeRows));
            addAverageCell(table, averagesByColumn, "feeFixed", prefix + ".feeFixed",
                    labelPrefix + "派遣料金 有期雇用派遣労働者（税込み）",
                    feeAverage(agg, feeRows, EngineerDispatchEmployment.TERM_FIXED_TERM),
                    workRecordSources(feeRows));
            addAverageCell(table, averagesByColumn, "wageAverage", prefix + ".wageAverage",
                    labelPrefix + "派遣労働者の賃金 派遣労働者平均",
                    wageAverage(agg, wageRows, null, null), wageSources(wageRows));
            addAverageCell(table, averagesByColumn, "wageIndefinite", prefix + ".wageIndefinite",
                    labelPrefix + "派遣労働者の賃金 無期雇用派遣労働者",
                    wageAverage(agg, wageRows, EngineerDispatchEmployment.TERM_INDEFINITE, null),
                    wageSources(wageRows));
            addAverageCell(table, averagesByColumn, "wageFixed", prefix + ".wageFixed",
                    labelPrefix + "派遣労働者の賃金 有期雇用派遣労働者",
                    wageAverage(agg, wageRows, EngineerDispatchEmployment.TERM_FIXED_TERM, null),
                    wageSources(wageRows));
            addAverageCell(table, averagesByColumn, "wageAgreementIndefinite",
                    prefix + ".wageAgreementIndefinite",
                    labelPrefix + "協定対象無期雇用派遣労働者の賃金",
                    wageAverage(agg, wageRows, EngineerDispatchEmployment.TERM_INDEFINITE, true),
                    wageSources(wageRows));
            addAverageCell(table, averagesByColumn, "wageAgreementFixed",
                    prefix + ".wageAgreementFixed",
                    labelPrefix + "協定対象有期雇用派遣労働者の賃金",
                    wageAverage(agg, wageRows, EngineerDispatchEmployment.TERM_FIXED_TERM, true),
                    wageSources(wageRows));
        }
        // 全業務平均は業務ごとの平均の単純平均（第3面の先頭に出す）。
        String[][] columns = {
                {"feeAverage", "派遣料金 派遣労働者平均（税込み）"},
                {"feeIndefinite", "派遣料金 無期雇用派遣労働者（税込み）"},
                {"feeFixed", "派遣料金 有期雇用派遣労働者（税込み）"},
                {"wageAverage", "派遣労働者の賃金 派遣労働者平均"},
                {"wageIndefinite", "派遣労働者の賃金 無期雇用派遣労働者"},
                {"wageFixed", "派遣労働者の賃金 有期雇用派遣労働者"},
                {"wageAgreementIndefinite", "協定対象無期雇用派遣労働者の賃金"},
                {"wageAgreementFixed", "協定対象有期雇用派遣労働者の賃金"}};
        List<Cell> totalCells = new ArrayList<>();
        for (String[] column : columns) {
            Long average = DispatchAnnualReportCalculator.simpleAverage(
                    averagesByColumn.getOrDefault(column[0], List.of()));
            Cell cell = new Cell();
            cell.setFace(3);
            cell.setFieldKey("3.9.all." + column[0]);
            cell.setLabel("（9）① 全業務平均（業務ごとの平均の単純平均） " + column[1]);
            cell.setValue(average == null ? "" : String.valueOf(average));
            cell.setUnit("円");
            totalCells.add(cell);
        }
        faces.get(3).getCells().addAll(0, totalCells);
    }

    private void addAverageCell(FaceTable table, Map<String, List<Long>> averagesByColumn,
                                String column, String fieldKey, String label, Long average,
                                List<SourceItem> sources) {
        if (average != null) {
            averagesByColumn.computeIfAbsent(column, k -> new ArrayList<>()).add(average);
        }
        addCell(table, fieldKey, label, average == null ? "" : String.valueOf(average),
                "円", sources);
    }

    private Long feeAverage(Aggregation agg, List<WorkRecordRow> rows, String termType) {
        List<WorkRecordRow> filtered = rows.stream()
                .filter(r -> termType == null || termType.equals(termInMonth(agg, r.getEngineerId(),
                        YearMonth.parse(r.getWorkMonth()))))
                .toList();
        BigDecimal total = DispatchAnnualReportCalculator.taxIncluded(
                filtered.stream().map(r -> nz(r.getBillingAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add),
                taxRatePercent());
        BigDecimal hours = filtered.stream().map(r -> nz(r.getActualHours()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return DispatchAnnualReportCalculator.average8h(total, hours);
    }

    private Long wageAverage(Aggregation agg, List<WageRow> rows, String termType,
                             Boolean agreementTargetOnly) {
        List<WageRow> filtered = rows.stream()
                .filter(w -> termType == null || termType.equals(termInMonth(agg, w.getEngineerId(),
                        YearMonth.parse(w.getTargetMonth()))))
                .filter(w -> agreementTargetOnly == null || !agreementTargetOnly
                        || agreementTargetInMonth(agg, w.getEngineerId(),
                        YearMonth.parse(w.getTargetMonth())))
                .toList();
        BigDecimal total = filtered.stream().map(WageRow::getWageAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal hours = filtered.stream().map(WageRow::getLaborHours)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return DispatchAnnualReportCalculator.average8h(total, hours);
    }

    /** 賃金の業務分類。契約指定が無ければ、その月に続く契約の分類が1つに決まるときだけ使う。 */
    private String wageClassification(List<ContractRow> contracts, WageRow wage) {
        if (StringUtils.hasText(wage.getClassificationCode())) {
            return wage.getClassificationCode();
        }
        LocalDate monthEnd = YearMonth.parse(wage.getTargetMonth()).atEndOfMonth();
        Set<String> codes = contracts.stream()
                .filter(c -> c.getEngineerId().equals(wage.getEngineerId()))
                .filter(c -> activeOn(c, monthEnd)
                        || overlaps(c, YearMonth.parse(wage.getTargetMonth()).atDay(1), monthEnd))
                .map(ContractRow::getClassificationCode)
                .filter(StringUtils::hasText)
                .collect(Collectors.toSet());
        return codes.size() == 1 ? codes.iterator().next() : null;
    }

    private void face5(Aggregation agg, FaceTable table) {
        addCell(table, "5.9.daily", "（9）②日雇派遣労働者の業務別派遣料金及び賃金（行わない初期値）",
                "0", "円", List.of());
        String method = agg.manual().get("informationMethod");
        if (!StringUtils.hasText(method)) {
            method = informationMethodFromMargin(agg.office().getId(), agg.fiscalYear())
                    .orElse("");
        }
        addCell(table, "5.10.method", "（10）マージン率等の情報提供の状況 提供方法",
                method, null, List.of());
        addCell(table, "5.10.note", "（10）マージン率等の情報提供の状況 備考（手入力）",
                nzText(agg.manual().get("informationNote")), null, List.of());
    }

    private void face6(Aggregation agg, FaceTable table) {
        // （11）① キャリアコンサルティングの窓口担当者の人数（手入力）
        addCell(table, "6.11.deskTotal", "（11）①キャリアコンサルティングの窓口担当者の人数 計（手入力）",
                agg.manual().get("consultationDeskTotal"), "人", List.of());
        addCell(table, "6.11.deskInternal", "（11）①うち社内の者（手入力）",
                agg.manual().get("consultationDeskInternal"), "人", List.of());
        addCell(table, "6.11.deskExternal", "（11）①うち社外の者（手入力）",
                agg.manual().get("consultationDeskExternal"), "人", List.of());
        addCell(table, "6.11.deskConcurrent", "（11）①うち派遣元責任者との兼任状況（手入力）",
                agg.manual().get("consultationDeskConcurrent"), "人", List.of());
        addCell(table, "6.11.deskConsultants", "（11）①キャリアコンサルタント（手入力）",
                agg.manual().get("consultationDeskConsultants"), "人", List.of());

        // （11）② キャリアコンサルティングの実施状況
        Set<Long> allWorkers = agg.contracts().stream()
                .filter(c -> overlaps(c, agg.periodStart(), agg.periodEnd()))
                .map(ContractRow::getEngineerId).collect(Collectors.toSet());
        List<RecordRow> consultings = agg.consultings().stream()
                .filter(r -> officeWorker(agg.contracts(), r))
                .toList();
        addConsultingCells(agg, table, "all", "全派遣労働者数",
                new ArrayList<>(allWorkers), agg.periodEnd());
        addConsultingCells(agg, table, "requested", "実施を希望した者の人数",
                distinctWorkers(consultings.stream()
                        .filter(r -> r.getRequestedOn() != null
                                && !r.getRequestedOn().isBefore(agg.periodStart())
                                && !r.getRequestedOn().isAfter(agg.periodEnd()))
                        .toList()),
                agg.periodEnd());
        addConsultingCells(agg, table, "implemented", "実施した者の人数",
                distinctWorkers(consultings.stream()
                        .filter(r -> r.getRecordDate() != null
                                && !r.getRecordDate().isBefore(agg.periodStart())
                                && !r.getRecordDate().isAfter(agg.periodEnd()))
                        .toList()),
                agg.periodEnd());

        // （11）③ キャリアアップに資する教育訓練（計画・有給・無償のみを基準の合計に入れる）
        String category = agg.manual().get("trainingCategory");
        addCell(table, "6.11.trainingCategory",
                "（11）③対象となる派遣労働者の区分（1 フルタイム・2 短時間勤務・3 1年未満雇用見込み）",
                nzText(category), null, List.of());
        List<RecordRow> career = trainingsInYear(agg.contracts(), agg.trainings(),
                agg.periodStart(), agg.periodEnd()).stream()
                .filter(r -> "CAREER_PLAN".equals(r.getCategory()))
                .toList();
        List<RecordRow> qualifying = career.stream()
                .filter(r -> Integer.valueOf(1).equals(r.getPaidFlag())
                        && Integer.valueOf(1).equals(r.getFreeFlag())
                        && StringUtils.hasText(r.getMethod()))
                .toList();
        Map<String, List<RecordRow>> courses = new LinkedHashMap<>();
        career.forEach(r -> courses.computeIfAbsent(nzText(r.getContent()),
                k -> new ArrayList<>()).add(r));
        int index = 0;
        for (Map.Entry<String, List<RecordRow>> course : courses.entrySet()) {
            index++;
            List<RecordRow> rows = course.getValue();
            Set<Long> persons = rows.stream().map(RecordRow::getWorkerId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            BigDecimal totalHours = trainingHours(rows);
            String method = rows.stream().map(RecordRow::getMethod)
                    .filter(StringUtils::hasText).findFirst().orElse("");
            String paid = rows.stream().allMatch(r -> Integer.valueOf(1).equals(r.getPaidFlag()))
                    ? "有給" : "有給でないものを含む";
            String free = rows.stream().allMatch(r -> Integer.valueOf(1).equals(r.getFreeFlag()))
                    ? "無償" : "無償でないものを含む";
            addCell(table, "6.11.course." + index,
                    "（11）③キャリアアップに資する教育訓練 " + course.getKey()
                            + "（方法 " + methodLabel(method) + "・" + paid + "・" + free + "）",
                    "実施時間の総計 " + plain(totalHours) + "時間 / 受講者の実人数 "
                            + persons.size() + "人",
                    null, recordSources(rows));
        }
        // 年次別（1年目〜4年目以降）の基準を満たす訓練の合計と1人当たり平均（切捨て）
        for (int year = 1; year <= 4; year++) {
            int y = year;
            List<RecordRow> rows = qualifying.stream()
                    .filter(r -> trainingYearBand(agg, r) == y).toList();
            Set<Long> persons = rows.stream().map(RecordRow::getWorkerId)
                    .filter(Objects::nonNull).collect(Collectors.toSet());
            BigDecimal totalHours = trainingHours(rows);
            BigDecimal perPerson = DispatchAnnualReportCalculator
                    .careerTrainingHoursPerPerson(totalHours, persons.size());
            String yearLabel = year == 4 ? "4年目以降" : year + "年目";
            addCell(table, "6.11.year" + year,
                    "（11）③基準を満たす教育訓練 " + yearLabel
                            + " 実施時間の総計（a）・受講者の実人数（b）・1人当たりの平均実施時間（a÷b）",
                    plain(totalHours) + "時間 / " + persons.size() + "人 / "
                            + (perPerson == null ? "-" : perPerson.toPlainString()) + "時間",
                    null, recordSources(rows));
        }
        List<RecordRow> years1to3 = qualifying.stream()
                .filter(r -> trainingYearBand(agg, r) >= 1 && trainingYearBand(agg, r) <= 3)
                .toList();
        Set<Long> persons1to3 = years1to3.stream().map(RecordRow::getWorkerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        BigDecimal hours1to3 = trainingHours(years1to3);
        BigDecimal perPerson1to3 = DispatchAnnualReportCalculator
                .careerTrainingHoursPerPerson(hours1to3, persons1to3.size());
        addCell(table, "6.11.years1to3",
                "（11）③1～3年目のaの合計（c）・bの合計（d）・1人当たりの平均実施時間（c÷d）",
                plain(hours1to3) + "時間 / " + persons1to3.size() + "人 / "
                        + (perPerson1to3 == null ? "-" : perPerson1to3.toPlainString()) + "時間",
                null, recordSources(years1to3));
    }

    private void addConsultingCells(Aggregation agg, FaceTable table, String key,
                                    String label, List<Long> workers, LocalDate asOf) {
        addCountCell(table, "6.11.consulting." + key + ".total",
                "（11）②キャリアコンサルティングの実施状況 " + label + " 計", workers, agg);
        addCountCell(table, "6.11.consulting." + key + ".indefinite",
                "（11）②キャリアコンサルティングの実施状況 " + label + " うち無期雇用派遣労働者",
                workers.stream().filter(id -> EngineerDispatchEmployment.TERM_INDEFINITE
                        .equals(termInYear(agg, id, asOf))).toList(), agg);
        addCountCell(table, "6.11.consulting." + key + ".fixed",
                "（11）②キャリアコンサルティングの実施状況 " + label + " うち有期雇用派遣労働者",
                workers.stream().filter(id -> EngineerDispatchEmployment.TERM_FIXED_TERM
                        .equals(termInYear(agg, id, asOf))).toList(), agg);
    }

    /** 訓練を受けた人の通算雇用年数の区分（1〜4。雇用条件が無ければ0）。 */
    private int trainingYearBand(Aggregation agg, RecordRow row) {
        if (row.getWorkerId() == null || row.getRecordDate() == null) {
            return 0;
        }
        LocalDate start = continuousStart(agg, row.getWorkerId(), row.getRecordDate());
        if (start == null) {
            return 0;
        }
        long years = ChronoUnit.YEARS.between(start, row.getRecordDate());
        return (int) Math.min(4, years + 1);
    }

    private BigDecimal trainingHours(List<RecordRow> rows) {
        return rows.stream()
                .map(r -> BigDecimal.valueOf(r.getMinutes() == null ? 0 : r.getMinutes())
                        .divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void face7And8(Aggregation agg, Map<Integer, FaceTable> faces) {
        List<ContractRow> active = agg.contracts().stream()
                .filter(c -> activeOn(c, agg.june1())).toList();
        Map<Long, ContractRow> workerContract = new LinkedHashMap<>();
        active.forEach(c -> workerContract.putIfAbsent(c.getEngineerId(), c));
        List<Long> workers = new ArrayList<>(workerContract.keySet());
        FaceTable face7 = faces.get(7);
        addCountCell(face7, "7.1.total", "1 ①派遣労働者（日雇派遣労働者を除く）の実人数 派遣労働者計",
                workers, agg);
        for (String[] row : new String[][]{
                {"over1y", "うち、通算雇用期間が1年以上の派遣労働者", "over"},
                {"under1y", "うち、通算雇用期間が1年未満の派遣労働者", "under"}}) {
            List<Long> band = workers.stream()
                    .filter(id -> "over".equals(row[2])
                            ? continuousOver1Year(agg, id, agg.june1())
                            : !continuousOver1Year(agg, id, agg.june1())
                            && continuousStart(agg, id, agg.june1()) != null)
                    .toList();
            addCountCell(face7, "7.1." + row[0] + ".total",
                    "1 ①" + row[1] + " 計", band, agg);
            for (String[] term : new String[][]{
                    {"indefinite", "無期雇用派遣労働者",
                            EngineerDispatchEmployment.TERM_INDEFINITE},
                    {"fixed", "有期雇用派遣労働者",
                            EngineerDispatchEmployment.TERM_FIXED_TERM}}) {
                List<Long> termWorkers = band.stream()
                        .filter(id -> term[2].equals(termAt(agg, id, agg.june1()))).toList();
                addCountCell(face7, "7.1." + row[0] + "." + term[0],
                        "1 ①" + row[1] + " " + term[1], termWorkers, agg);
                addCountCell(face7, "7.1." + row[0] + "." + term[0] + "Agreement",
                        "1 ①" + row[1] + " " + term[1] + " うち協定対象派遣労働者",
                        termWorkers.stream()
                                .filter(id -> agreementTargetAt(agg, id, agg.june1()))
                                .toList(), agg);
            }
        }
        // ②業務別（主たる業務は6月1日に続く契約の分類）
        Map<String, List<Long>> byCode = new LinkedHashMap<>();
        workerContract.forEach((engineerId, contract) -> {
            if (StringUtils.hasText(contract.getClassificationCode())) {
                byCode.computeIfAbsent(contract.getClassificationCode(),
                        k -> new ArrayList<>()).add(engineerId);
            }
        });
        Map<String, DispatchBusinessClassification> master = agg.classifications().stream()
                .collect(Collectors.toMap(DispatchBusinessClassification::getCode, c -> c,
                        (a, b) -> a));
        for (Map.Entry<String, List<Long>> entry : byCode.entrySet()) {
            DispatchBusinessClassification classification = master.get(entry.getKey());
            int face = classification != null && classification.getFaceNo() == 4 ? 8 : 7;
            String name = classification == null ? entry.getKey() : classification.getName();
            FaceTable table = faces.get(face);
            String prefix = face + ".1.business." + entry.getKey();
            String labelPrefix = "1 ②業務別派遣労働者の実人数 " + entry.getKey() + " " + name + " ";
            addCountCell(table, prefix + ".total", labelPrefix + "計", entry.getValue(), agg);
            for (String[] term : new String[][]{
                    {"indefinite", "無期雇用派遣労働者",
                            EngineerDispatchEmployment.TERM_INDEFINITE},
                    {"fixed", "有期雇用派遣労働者",
                            EngineerDispatchEmployment.TERM_FIXED_TERM}}) {
                List<Long> termWorkers = entry.getValue().stream()
                        .filter(id -> term[2].equals(termAt(agg, id, agg.june1()))).toList();
                addCountCell(table, prefix + "." + term[0],
                        labelPrefix + term[1], termWorkers, agg);
                addCountCell(table, prefix + "." + term[0] + "Agreement",
                        labelPrefix + term[1] + " うち協定対象派遣労働者",
                        termWorkers.stream()
                                .filter(id -> agreementTargetAt(agg, id, agg.june1()))
                                .toList(), agg);
            }
        }
        FaceTable face8 = faces.get(8);
        addCell(face8, "8.1.specificManufacturing",
                "1 ③特定製造業務従事者の実人数（手入力）",
                agg.manual().get("specificManufacturingWorkers"), "人", List.of());
        // ④期間制限の対象外（法40条の2第1項第2号〜第5号。無期雇用は含めない）
        String[][] reasons = {
                {"AGE_60_OR_OVER", "法第40条の2第1項第2号（高齢者）"},
                {"FIXED_TERM_PROJECT", "法第40条の2第1項第3号イ（有期プロジェクト業務）"},
                {"LOW_FREQUENCY_WORK", "法第40条の2第1項第3号ロ（日数限定業務）"},
                {"CHILDCARE_CARE_LEAVE_SUBSTITUTE",
                        "法第40条の2第1項第4号・第5号（育児休業等・介護休業取得者の代替）"}};
        Map<Long, String> exemptionByWorker = new LinkedHashMap<>();
        workerContract.forEach((engineerId, contract) ->
                exemptionByWorker.put(engineerId, exemptionTypeOnJune1(agg, contract)));
        for (String[] reason : reasons) {
            List<Long> reasonWorkers = workerContract.keySet().stream()
                    .filter(id -> reason[0].equals(exemptionByWorker.get(id)))
                    .toList();
            addCountCell(face8, "8.1.exemption." + reason[0] + ".total",
                    "1 ④期間制限の対象外となる労働者派遣に係る派遣労働者の実人数 "
                            + reason[1] + " 計", reasonWorkers, agg);
            addCountCell(face8, "8.1.exemption." + reason[0] + ".indefinite",
                    "1 ④期間制限の対象外 " + reason[1] + " 無期雇用派遣労働者",
                    reasonWorkers.stream().filter(id -> EngineerDispatchEmployment
                            .TERM_INDEFINITE.equals(termAt(agg, id, agg.june1()))).toList(), agg);
            addCountCell(face8, "8.1.exemption." + reason[0] + ".fixed",
                    "1 ④期間制限の対象外 " + reason[1] + " 有期雇用派遣労働者",
                    reasonWorkers.stream().filter(id -> EngineerDispatchEmployment
                            .TERM_FIXED_TERM.equals(termAt(agg, id, agg.june1()))).toList(), agg);
        }
    }

    /**
     * 6月1日時点の期間制限の対象外の理由（#1518）。
     * 無期・60歳以上は派遣情報を保存した時点の値ではなく、6月1日の雇用条件・生年月日から自動で判定する。
     * 自動の理由が無いときだけ、保存済みの手入力の理由（有期プロジェクト等）を使う。
     */
    private String exemptionTypeOnJune1(Aggregation agg, ContractRow contract) {
        LocalDate start = contract.getStartDate();
        LocalDate end = contract.getEndDate();
        LimitationExemptionPeriods.AutomaticExemption automatic = start == null ? null
                : LimitationExemptionPeriods.automaticAt(
                        agg.employments().get(contract.getEngineerId()),
                        contract.getBirthDate(), start, end,
                        ComplianceWorkerSnapshotWriter.clampToDispatch(start, end, agg.june1()));
        if (automatic != null) {
            return automatic.type().name();
        }
        LimitationExemptionType manual =
                LimitationExemptionType.fromCode(contract.getLimitationExemptionType());
        return manual != null && !manual.automatic() ? manual.name() : null;
    }

    private void face9(Aggregation agg, FaceTable table) {
        addCell(table, "9.1.daily", "1 ⑤日雇派遣労働者の実人数（行わない初期値）",
                "0", "人", List.of());
        addCell(table, "9.2.registered",
                "2 過去1年以内に労働者派遣されたことのある登録者の数（手入力）",
                agg.manual().get("registeredWorkersJune1"), "人", List.of());
        // 3 雇用保険及び社会保険の適用状況（6月1日に派遣していた人）
        List<ContractRow> active = agg.contracts().stream()
                .filter(c -> activeOn(c, agg.june1())).toList();
        Map<Long, ContractRow> workerContract = new LinkedHashMap<>();
        active.forEach(c -> workerContract.putIfAbsent(c.getEngineerId(), c));
        String[][] insurances = {
                {"employment", "雇用保険"}, {"health", "健康保険"}, {"pension", "厚生年金保険"}};
        for (String[] insurance : insurances) {
            for (String[] prospect : new String[][]{
                    {"over1y", "雇用見込みが1年以上の労働者"},
                    {"under1y", "雇用見込みが1年未満の労働者"}}) {
                for (String[] term : new String[][]{
                        {"indefinite", "無期雇用派遣労働者",
                                EngineerDispatchEmployment.TERM_INDEFINITE},
                        {"fixed", "有期雇用派遣労働者",
                                EngineerDispatchEmployment.TERM_FIXED_TERM}}) {
                    List<Long> workers = workerContract.entrySet().stream()
                            .filter(e -> InsuranceSubmissionStatus.SUBMITTED.equals(
                                    insuranceStatus(e.getValue(), insurance[0])))
                            .filter(e -> term[2].equals(termAt(agg, e.getKey(), agg.june1())))
                            .filter(e -> "over1y".equals(prospect[0])
                                    == employmentProspectOver1Year(agg, e.getKey(), agg.june1()))
                            .map(Map.Entry::getKey).toList();
                    addCountCell(table,
                            "9.3." + insurance[0] + "." + prospect[0] + "." + term[0],
                            "3 雇用保険及び社会保険の派遣労働者への適用状況 " + insurance[1]
                                    + " " + prospect[1] + " " + term[1],
                            workers, agg);
                }
            }
        }
    }

    private String insuranceStatus(ContractRow contract, String kind) {
        return switch (kind) {
            case "health" -> contract.getHealthInsuranceStatus();
            case "pension" -> contract.getPensionInsuranceStatus();
            default -> contract.getEmploymentInsuranceStatus();
        };
    }

    /** 雇用見込み（通算雇用期間＋雇用契約の残り）が1年以上か。 */
    private boolean employmentProspectOver1Year(Aggregation agg, Long engineerId, LocalDate asOf) {
        EngineerDispatchEmployment employment = employmentAt(agg.employments(), engineerId, asOf);
        if (employment == null) {
            return false;
        }
        if (EngineerDispatchEmployment.TERM_INDEFINITE.equals(employment.getEmploymentTermType())) {
            return true;
        }
        LocalDate continuousStart = employment.getContinuousEmploymentStartDate();
        LocalDate employmentEnd = employment.getEmploymentEndDate();
        if (continuousStart == null || employmentEnd == null) {
            return false;
        }
        return coversOneYear(continuousStart, employmentEnd);
    }

    // ---------------------------------------------------------------- 期限・提出記録

    private List<DispatchAnnualReportDtos.Deadline> deadlines(DispatchOffice office,
                                                              int fiscalYear) {
        int endMonth = office.getFiscalYearEndMonth();
        int formYear = DispatchAnnualReportCalculator.formYear(fiscalYear, endMonth);
        List<DispatchAnnualReportDtos.Deadline> result = new ArrayList<>();
        result.add(deadline(office, fiscalYear, DispatchReportSubmission.KIND_FORM11,
                "労働者派遣事業報告書（様式第11号）",
                DispatchAnnualReportCalculator.form11Deadline(formYear),
                "派遣元の事業所ごと。実績が無くても提出する。"
                        + "6月1日の時点で有効な労使協定があれば写しを付ける"));
        result.add(deadline(office, fiscalYear, DispatchReportSubmission.KIND_FORM12,
                "労働者派遣事業収支決算書（様式第12号）",
                DispatchAnnualReportCalculator.fiscalDeadline(fiscalYear, endMonth),
                "事業所ごと。期限の表示だけ（中身は会計の数字）"));
        result.add(deadline(office, fiscalYear, DispatchReportSubmission.KIND_FORM12_2,
                "関係派遣先派遣割合報告書（様式第12号-2）",
                DispatchAnnualReportCalculator.fiscalDeadline(fiscalYear, endMonth),
                "事業主単位。関係派遣先が無い場合の書き方は労働局へ確認する"));
        return result;
    }

    private DispatchAnnualReportDtos.Deadline deadline(DispatchOffice office, int fiscalYear,
                                                       String kind, String label,
                                                       LocalDate deadlineDate, String note) {
        DispatchAnnualReportDtos.Deadline dto = new DispatchAnnualReportDtos.Deadline();
        dto.setReportKind(kind);
        dto.setLabel(label);
        dto.setDeadline(deadlineDate);
        dto.setNote(note);
        DispatchReportSubmission submission = findSubmission(office.getId(), fiscalYear, kind);
        if (submission != null) {
            dto.setSubmitted(true);
            dto.setSubmittedDate(submission.getSubmittedDate());
            dto.setReceiptNumber(submission.getReceiptNumber());
        }
        return dto;
    }

    private DispatchReportSubmission findSubmission(Long officeId, int fiscalYear, String kind) {
        return submissionMapper.selectOne(new LambdaQueryWrapper<DispatchReportSubmission>()
                .eq(DispatchReportSubmission::getTenantId, tenantId())
                .eq(DispatchReportSubmission::getDispatchOfficeId, officeId)
                .eq(DispatchReportSubmission::getFiscalYear, fiscalYear)
                .eq(DispatchReportSubmission::getReportKind, kind));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchAnnualReportDtos.Deadline recordSubmission(
            DispatchAnnualReportDtos.SubmissionRequest request) {
        assertAdminOrHr();
        requireFiscalYear(request.getFiscalYear());
        // 提出した日が未来になることはない。間違えた記録は取消しで直す（#1115）。
        if (request.getSubmittedDate() != null
                && request.getSubmittedDate().isAfter(LocalDate.now(clock))) {
            throw BusinessException.of(400, "dispatchReport.error.submittedDateFuture");
        }
        DispatchOffice office = requireOffice(request.getDispatchOfficeId());
        if (office.getFiscalYearEndMonth() == null) {
            throw BusinessException.of(400, "dispatchReport.error.fiscalYearEndMonthMissing");
        }
        if (!List.of(DispatchReportSubmission.KIND_FORM11,
                DispatchReportSubmission.KIND_FORM12,
                DispatchReportSubmission.KIND_FORM12_2).contains(request.getReportKind())) {
            throw BusinessException.of(400, "dispatchReport.error.reportKindInvalid");
        }
        DispatchAnnualReportDtos.Deadline deadline = deadlines(office, request.getFiscalYear())
                .stream().filter(d -> d.getReportKind().equals(request.getReportKind()))
                .findFirst().orElseThrow();
        DispatchReportSubmission submission =
                findSubmission(office.getId(), request.getFiscalYear(), request.getReportKind());
        if (submission == null) {
            submission = new DispatchReportSubmission();
            submission.setTenantId(tenantId());
            submission.setDispatchOfficeId(office.getId());
            submission.setFiscalYear(request.getFiscalYear());
            submission.setReportKind(request.getReportKind());
            submission.setVersion(0);
        }
        submission.setDeadlineDate(deadline.getDeadline());
        submission.setSubmittedDate(request.getSubmittedDate());
        submission.setReceiptNumber(request.getReceiptNumber().trim());
        submission.setSubmittedBy(SecurityUtils.currentUserId());
        submission.setSubmittedByName(SecurityUtils.currentUsername());
        submission.setNote(StringUtils.hasText(request.getNote())
                ? request.getNote().trim() : null);
        if (submission.getId() == null) {
            try {
                submissionMapper.insert(submission);
            } catch (DuplicateKeyException e) {
                // 同じ提出記録を並行して初めて記録したとき。保存されていないのに
                // 成功と出さず、再読み込みを促す（#1697）。
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } else if (submissionMapper.updateById(submission) != 1) {
            // 版違いで0件（#1697）。提出日・受付番号が保存されていないのに
            // 成功と出さない。
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return deadlines(office, request.getFiscalYear()).stream()
                .filter(d -> d.getReportKind().equals(request.getReportKind()))
                .findFirst().orElseThrow();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSubmission(Long officeId, int fiscalYear, String reportKind) {
        assertAdminOrHr();
        requireFiscalYear(fiscalYear);
        DispatchReportSubmission submission = findSubmission(officeId, fiscalYear, reportKind);
        if (submission != null) {
            submissionMapper.deleteById(submission.getId());
        }
    }

    @Override
    public int notifyReportDeadlines() {
        return notifyReportDeadlines(LocalDate.now(clock));
    }

    @Override
    public int notifyReportDeadlines(LocalDate today) {
        int notified = 0;
        List<DispatchOffice> offices = officeMapper.selectList(
                new LambdaQueryWrapper<DispatchOffice>()
                        .eq(DispatchOffice::getTenantId, tenantId())
                        .eq(DispatchOffice::getStatus, "ACTIVE")
                        .isNotNull(DispatchOffice::getFiscalYearEndMonth));
        List<SysUser> recipients = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId())
                .in(SysUser::getRole, StatusConstants.ROLE_ADMIN, StatusConstants.ROLE_HR)
                .eq(SysUser::getStatus, 1));
        for (DispatchOffice office : offices) {
            for (int fiscalYear : fiscalYearsAround(office.getFiscalYearEndMonth(), today)) {
                for (DispatchAnnualReportDtos.Deadline deadline
                        : deadlines(office, fiscalYear)) {
                    if (deadline.isSubmitted()) {
                        continue;
                    }
                    long days = ChronoUnit.DAYS.between(today, deadline.getDeadline());
                    // #1218: ちょうど60・30・7日前の日だけ出すと、その朝に通知生成が
                    // 止まっていた段は二度と出ない。労使協定の期限通知と同じく
                    // 「60日以内・30日以内・7日以内」の段階で見て、最も近い段階を
                    // dedupe key（従来の -60 / -30 / -7 を流用）で1回だけ知らせる。
                    // 段階を複数またいで再開した場合は最も近い段階だけ出す
                    // （過ぎた段階の通知をまとめて出しても判断材料にならないため）。
                    // 期限後も未提出なら30日以内に限り1回だけ知らせる（-overdue）。
                    // 期限を大きく過ぎた旧年度分まで一斉に出さないための上限で、
                    // 提出済みを記録すれば止まる点は期限前と同じ。
                    String stage;
                    String messageKey;
                    long messageDays;
                    if (days >= 0) {
                        Integer noticeStage = REPORT_DEADLINE_NOTICE_DAYS.stream()
                                .filter(d -> days <= d)
                                .min(Integer::compareTo)
                                .orElse(null);
                        if (noticeStage == null) {
                            continue;
                        }
                        stage = String.valueOf(noticeStage);
                        messageKey = "dispatchReport.notify.message";
                        messageDays = days;
                    } else if (days >= -REPORT_DEADLINE_OVERDUE_NOTICE_DAYS) {
                        stage = "overdue";
                        messageKey = "dispatchReport.notify.overdueMessage";
                        messageDays = -days;
                    } else {
                        continue;
                    }
                    String message = "[\"" + messageKey + "\", \""
                            + office.getName().replace("\\", "").replace("\"", "")
                            + "\", \"" + deadline.getLabel() + "\", \""
                            + deadline.getDeadline() + "\", \"" + messageDays + "\"]";
                    for (SysUser user : recipients) {
                        // 題名も本文と同じkey形式で保存し、表示時に閲覧者の言語で訳す（#1215）。
                        notificationService.publishToUser(user.getId(),
                                "DISPATCH_REPORT_DEADLINE",
                                "[\"dispatchReport.notify.title\"]",
                                message, NotificationLinks.DISPATCH_MANAGEMENT,
                                "dispatch-report-deadline-" + office.getId() + "-"
                                        + deadline.getReportKind() + "-" + fiscalYear
                                        + "-" + stage,
                                "dispatch-management");
                        notified++;
                    }
                }
            }
        }
        return notified;
    }

    /** 期限が近い事業年度（直近に終わった年度とその前後）。 */
    private List<Integer> fiscalYearsAround(int fiscalYearEndMonth, LocalDate today) {
        int latest = today.getYear();
        while (DispatchAnnualReportCalculator.periodEndDate(latest, fiscalYearEndMonth)
                .isAfter(today)) {
            latest--;
        }
        return List.of(latest - 1, latest, latest + 1);
    }

    // ---------------------------------------------------------------- 確定snapshot

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchAnnualReportDtos.Snapshot confirm(DispatchAnnualReportDtos.SaveRequest request) {
        assertAdminOrHr();
        requireFiscalYear(request.getFiscalYear());
        validateAdjustments(request.getAdjustments());
        // 二度押し・同時確定で古い版のまま進まないよう、snapshotを作る前に版を確かめる（#1118）。
        DispatchAnnualReportDraft currentDraft =
                findDraft(request.getDispatchOfficeId(), request.getFiscalYear());
        if (currentDraft != null
                && !Objects.equals(request.getVersion(), currentDraft.getVersion())) {
            throw BusinessException.of(409, "dispatchReport.error.versionConflict");
        }
        Aggregation agg = aggregate(request.getDispatchOfficeId(), request.getFiscalYear(),
                request.getManual(), request.getAdjustments());
        if (!agg.missing().isEmpty()) {
            throw BusinessException.of(409, "dispatchReport.error.notConfirmable");
        }
        DispatchAnnualReportDtos.Summary summary = toSummary(agg);
        DispatchAnnualReportSnapshot snapshot = new DispatchAnnualReportSnapshot();
        snapshot.setTenantId(tenantId());
        snapshot.setDispatchOfficeId(agg.office().getId());
        snapshot.setOfficeName(agg.office().getName());
        snapshot.setFiscalYear(agg.fiscalYear());
        snapshot.setFormYear(agg.formYear());
        snapshot.setVersionNo(nextVersionNo(agg.office().getId(), agg.fiscalYear()));
        snapshot.setNoResultFlag(agg.noResult() ? 1 : 0);
        snapshot.setPeriodStartDate(agg.periodStart());
        snapshot.setPeriodEndDate(agg.periodEnd());
        snapshot.setJune1AsOfDate(agg.june1());
        snapshot.setDeadlineDate(DispatchAnnualReportCalculator.form11Deadline(agg.formYear()));
        snapshot.setCellsJson(writeJson(summary.getFaces()));
        snapshot.setManualJson(writeJson(agg.manual()));
        snapshot.setAdjustmentJson(writeJson(agg.adjustments()));
        snapshot.setLayoutJson(writeJson(layoutRows(agg.formYear())));
        snapshot.setSourceHash(sourceHash(agg, true));
        snapshot.setConfirmedBy(SecurityUtils.currentUserId());
        snapshot.setConfirmedByName(SecurityUtils.currentUsername());
        snapshot.setConfirmedAt(LocalDateTime.now(clock));
        snapshot.setVersion(0);
        try {
            snapshotMapper.insert(snapshot);
            // 下書きにも同じ手入力・手修正を残す。
            saveDraft(request);
        } catch (DuplicateKeyException duplicate) {
            // 同時確定で版番号（または下書き）の一意キーがぶつかった場合。
            // 新しい版を黙って作り直す冪等化は、意図した再確定（新版）と区別できないため、
            // 409で読み直しを促す。transactionはrollbackされ、版は増えない（#1118）。
            throw BusinessException.of(409, "dispatchReport.error.confirmConflict");
        }
        return toSnapshotDto(snapshot, agg);
    }

    private List<Map<String, Object>> layoutRows(int formYear) {
        return layoutMapper.selectList(new LambdaQueryWrapper<DispatchReportFieldLayout>()
                        .eq(DispatchReportFieldLayout::getTenantId, tenantId())
                        .eq(DispatchReportFieldLayout::getFormYear, formYear)
                        .orderByAsc(DispatchReportFieldLayout::getReportKind)
                        .orderByAsc(DispatchReportFieldLayout::getSortOrder))
                .stream().map(row -> {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("reportKind", row.getReportKind());
                    map.put("faceNo", row.getFaceNo());
                    map.put("fieldKey", row.getFieldKey());
                    map.put("label", row.getLabel());
                    map.put("sortOrder", row.getSortOrder());
                    return map;
                }).toList();
    }

    private int nextVersionNo(Long officeId, int fiscalYear) {
        List<DispatchAnnualReportSnapshot> existing = snapshotMapper.selectList(
                new LambdaQueryWrapper<DispatchAnnualReportSnapshot>()
                        .eq(DispatchAnnualReportSnapshot::getTenantId, tenantId())
                        .eq(DispatchAnnualReportSnapshot::getDispatchOfficeId, officeId)
                        .eq(DispatchAnnualReportSnapshot::getFiscalYear, fiscalYear)
                        .orderByDesc(DispatchAnnualReportSnapshot::getVersionNo));
        return existing.isEmpty() ? 1 : existing.get(0).getVersionNo() + 1;
    }

    @Override
    public List<DispatchAnnualReportDtos.Snapshot> listSnapshots(Long officeId,
                                                                 Integer fiscalYear) {
        assertAdminOrHr();
        DispatchFiscalYear.requireInRangeIfPresent(fiscalYear,
                "dispatchReport.error.fiscalYearRange");
        LambdaQueryWrapper<DispatchAnnualReportSnapshot> wrapper =
                new LambdaQueryWrapper<DispatchAnnualReportSnapshot>()
                        .eq(DispatchAnnualReportSnapshot::getTenantId, tenantId())
                        .orderByDesc(DispatchAnnualReportSnapshot::getFiscalYear)
                        .orderByDesc(DispatchAnnualReportSnapshot::getVersionNo);
        if (officeId != null) {
            wrapper.eq(DispatchAnnualReportSnapshot::getDispatchOfficeId, officeId);
        }
        if (fiscalYear != null) {
            wrapper.eq(DispatchAnnualReportSnapshot::getFiscalYear, fiscalYear);
        }
        List<DispatchAnnualReportSnapshot> snapshots = snapshotMapper.selectList(wrapper);
        Map<String, Aggregation> aggregations = new HashMap<>();
        List<DispatchAnnualReportDtos.Snapshot> result = new ArrayList<>();
        for (DispatchAnnualReportSnapshot snapshot : snapshots) {
            String key = snapshot.getDispatchOfficeId() + "|" + snapshot.getFiscalYear();
            Aggregation agg = aggregations.computeIfAbsent(key, k -> {
                try {
                    DispatchAnnualReportDraft draft =
                            findDraft(snapshot.getDispatchOfficeId(), snapshot.getFiscalYear());
                    return aggregate(snapshot.getDispatchOfficeId(), snapshot.getFiscalYear(),
                            draft == null ? Map.of() : readManual(draft.getManualJson()),
                            draft == null ? List.of()
                                    : readAdjustments(draft.getAdjustmentJson()));
                } catch (BusinessException e) {
                    return null;
                }
            });
            result.add(toSnapshotDto(snapshot, agg));
        }
        return result;
    }

    @Override
    public DispatchAnnualReportSnapshot requireSnapshotForExport(Long snapshotId) {
        assertAdminOrHr();
        DispatchAnnualReportSnapshot snapshot = snapshotId == null ? null
                : snapshotMapper.selectOne(new LambdaQueryWrapper<DispatchAnnualReportSnapshot>()
                .eq(DispatchAnnualReportSnapshot::getTenantId, tenantId())
                .eq(DispatchAnnualReportSnapshot::getId, snapshotId));
        if (snapshot == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // Excelの出力は監査ログに残す。金額は書かない。
        auditLogService.record(SecurityUtils.currentUsername(), "GET",
                "/api/dispatch-management/annual-report/snapshots/" + snapshotId + "/excel",
                200);
        return snapshot;
    }

    private DispatchAnnualReportDtos.Snapshot toSnapshotDto(
            DispatchAnnualReportSnapshot snapshot, Aggregation agg) {
        DispatchAnnualReportDtos.Snapshot dto = new DispatchAnnualReportDtos.Snapshot();
        dto.setId(snapshot.getId());
        dto.setDispatchOfficeId(snapshot.getDispatchOfficeId());
        dto.setOfficeName(snapshot.getOfficeName());
        dto.setFiscalYear(snapshot.getFiscalYear());
        dto.setFormYear(snapshot.getFormYear());
        dto.setVersionNo(snapshot.getVersionNo());
        dto.setNoResult(Integer.valueOf(1).equals(snapshot.getNoResultFlag()));
        dto.setPeriodStartDate(snapshot.getPeriodStartDate());
        dto.setPeriodEndDate(snapshot.getPeriodEndDate());
        dto.setJune1AsOfDate(snapshot.getJune1AsOfDate());
        dto.setDeadlineDate(snapshot.getDeadlineDate());
        dto.setConfirmedByName(snapshot.getConfirmedByName());
        dto.setConfirmedAt(snapshot.getConfirmedAt() == null ? null
                : snapshot.getConfirmedAt().format(CONFIRMED_AT_FORMAT));
        // 確定後に元の記録が変わったら知らせる。確定した数字は変えない。
        // #1531: #1521 で組織単位をhashへ足す前の確定版は旧計算式で保存されている。
        // 版を上げただけで「変わっています」と出さないよう、旧計算式でも照合する。
        // 旧版は組織単位の変更だけは検知できない（確定時に記録していないため）。
        dto.setSourceChanged(agg != null
                && !snapshot.getSourceHash().equals(sourceHash(agg, true))
                && !snapshot.getSourceHash().equals(sourceHash(agg, false)));
        dto.setFaces(excelService.readFaces(snapshot.getCellsJson()));
        return dto;
    }

    /**
     * 元データのhash。契約・雇用条件・実績・賃金・記録・関係派遣先の時間・手入力・手修正が
     * 変われば変わる。集計で新しい項目を読むときは、ここにも足す。
     */
    private String sourceHash(Aggregation agg, boolean includeOrganizationUnit) {
        StringBuilder sb = new StringBuilder();
        sb.append(agg.office().getId()).append('|').append(agg.fiscalYear()).append('|')
                .append(agg.formYear()).append('|').append(plain(taxRatePercent())).append('\n');
        agg.contracts().stream().sorted(Comparator.comparing(ContractRow::getContractId))
                .forEach(c -> sb.append("C|").append(c.getContractId()).append('|')
                        .append(c.getEngineerId()).append('|').append(c.getCustomerId())
                        .append('|').append(c.getStartDate()).append('|').append(c.getEndDate())
                        .append('|').append(c.getClassificationCode()).append('|')
                        .append(c.getWorkplaceId()).append('|')
                        .append(c.getLimitationExemptionType()).append('|')
                        .append(c.getContractDate()).append('|')
                        .append(c.getWorkplaceUnitId()).append('|')
                        .append(includeOrganizationUnit ? c.getOrganizationUnit() + "|" : "")
                        .append(c.getWorkplaceName()).append('|')
                        .append(c.getCustomerName()).append('|')
                        .append(c.getCustomerAddress()).append('|')
                        .append(c.getRelatedFlag()).append('|')
                        .append(c.getEngineerName()).append('|')
                        .append(c.getBirthDate()).append('|')
                        .append(c.getAgreementTargetFlag()).append('|')
                        .append(c.getHealthInsuranceStatus()).append('|')
                        .append(c.getPensionInsuranceStatus()).append('|')
                        .append(c.getEmploymentInsuranceStatus()).append('\n'));
        agg.contracts().stream().map(ContractRow::getEngineerId).filter(Objects::nonNull)
                .distinct().sorted()
                .flatMap(id -> agg.employments().getOrDefault(id, List.of()).stream()
                        .sorted(Comparator.comparing(EngineerDispatchEmployment::getId)))
                .forEach(e -> sb.append("E|").append(e.getEngineerId()).append('|')
                        .append(e.getValidFrom()).append('|').append(e.getValidTo()).append('|')
                        .append(e.getEmploymentTermType()).append('|')
                        .append(e.getEmploymentStartDate()).append('|')
                        .append(e.getEmploymentEndDate()).append('|')
                        .append(e.getContinuousEmploymentStartDate()).append('|')
                        .append(e.getAgreementTargetFlag()).append('\n'));
        sb.append("RC|").append(plain(agg.relatedClient().getTotalHours())).append('|')
                .append(plain(agg.relatedClient().getRelatedHours())).append('\n');
        sb.append("LA|").append(agg.agreementValidOnJune1()).append('\n');
        if (!StringUtils.hasText(agg.manual().get("informationMethod"))) {
            sb.append("IM|").append(informationMethodFromMargin(
                    agg.office().getId(), agg.fiscalYear()).orElse("")).append('\n');
        }
        agg.records().stream().sorted(Comparator.comparing(WorkRecordRow::getId))
                .forEach(r -> sb.append("WR|").append(r.getId()).append('|')
                        .append(r.getContractId()).append('|').append(r.getWorkMonth())
                        .append('|').append(plain(r.getActualHours())).append('|')
                        .append(plain(r.getBillingAmount())).append('|').append(r.getStatus())
                        .append('\n'));
        agg.wages().stream().sorted(Comparator.comparing(WageRow::getId))
                .forEach(w -> sb.append("WG|").append(w.getId()).append('|')
                        .append(w.getEngineerId()).append('|').append(w.getContractId())
                        .append('|').append(w.getTargetMonth()).append('|')
                        .append(plain(w.getWageAmount())).append('|')
                        .append(plain(w.getLaborHours())).append('\n'));
        for (List<RecordRow> rows : List.of(agg.trainings(), agg.consultings(), agg.stability())) {
            rows.stream().sorted(Comparator.comparing(RecordRow::getId))
                    .forEach(r -> sb.append("R|").append(r.getEventId()).append('|')
                            .append(r.getContractId()).append('|').append(r.getWorkerId())
                            .append('|').append(r.getRecordDate()).append('|')
                            .append(r.getMinutes()).append('|').append(r.getCategory())
                            .append('|').append(r.getMeasureType()).append('|')
                            .append(r.getImplementedOn()).append('|')
                            .append(r.getExpectedPeriodBand()).append('|')
                            .append(r.getContent()).append('|').append(r.getMethod())
                            .append('|').append(r.getPaidFlag()).append('|')
                            .append(r.getFreeFlag()).append('|').append(r.getAtHiringFlag())
                            .append('|').append(r.getRequestedOn()).append('|')
                            .append(r.getRecordKind()).append('|').append(r.getHearingOn())
                            .append('|').append(r.getClientAccepted()).append('|')
                            .append(r.getOutcome()).append('\n'));
        }
        new TreeMap<>(agg.manual()).forEach((k, v) ->
                sb.append("M|").append(k).append('|').append(v).append('\n'));
        agg.adjustments().forEach(a -> sb.append("A|").append(a.getFieldKey()).append('|')
                .append(a.getValue()).append('|').append(a.getReason()).append('\n'));
        return sha256(sb.toString());
    }

    // ---------------------------------------------------------------- 関係派遣先の印・分類

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setRelatedFlag(Long customerId, boolean related) {
        assertAdminOrHr();
        Customer customer = customerId == null ? null
                : customerMapper.selectOne(new LambdaQueryWrapper<Customer>()
                .eq(Customer::getTenantId, tenantId())
                .eq(Customer::getId, customerId));
        if (customer == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 印の1列だけを書く（#1697）。全列の書き戻しでは顧客の並行編集と重なると
        // 版違いで0件になり、印が保存されないまま成功と出る。版を条件にして
        // 0件は409で断り、他列は並行編集の値を残す。
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Customer> wrapper =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Customer>()
                        .eq(Customer::getTenantId, tenantId())
                        .eq(Customer::getId, customer.getId())
                        .set(Customer::getRelatedDispatchClientFlag, related ? 1 : 0)
                        .set(Customer::getUpdatedAt, LocalDateTime.now(clock));
        if (customer.getVersion() == null) {
            wrapper.isNull(Customer::getVersion).set(Customer::getVersion, 1);
        } else {
            wrapper.eq(Customer::getVersion, customer.getVersion())
                    .set(Customer::getVersion, customer.getVersion() + 1);
        }
        if (customerMapper.update(null, wrapper) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    public DispatchAnnualReportDtos.ClassificationOptions classificationOptions(
            Long officeId, int fiscalYear) {
        assertAdminOrHr();
        requireFiscalYear(fiscalYear);
        DispatchOffice office = requireOffice(officeId);
        if (office.getFiscalYearEndMonth() == null) {
            throw BusinessException.of(400, "dispatchReport.error.fiscalYearEndMonthMissing");
        }
        int formYear = DispatchAnnualReportCalculator.formYear(
                fiscalYear, office.getFiscalYearEndMonth());
        DispatchAnnualReportDtos.ClassificationOptions dto =
                new DispatchAnnualReportDtos.ClassificationOptions();
        dto.setFormYear(formYear);
        dto.setOptions(classifications(formYear).stream().map(c -> {
            DispatchAnnualReportDtos.ClassificationOption option =
                    new DispatchAnnualReportDtos.ClassificationOption();
            option.setCode(c.getCode());
            option.setName(c.getName());
            option.setFaceNo(c.getFaceNo());
            return option;
        }).toList());
        LocalDate periodStart = DispatchAnnualReportCalculator.periodStartDate(
                fiscalYear, office.getFiscalYearEndMonth());
        LocalDate periodEnd = DispatchAnnualReportCalculator.periodEndDate(
                fiscalYear, office.getFiscalYearEndMonth());
        dto.setUnclassifiedContracts(queryMapper.selectOfficeContracts(tenantId(), officeId)
                .stream()
                .filter(this::dispatched)
                .filter(c -> overlaps(c, periodStart, periodEnd)
                        || activeOn(c, DispatchAnnualReportCalculator.june1AsOf(formYear)))
                .filter(c -> !StringUtils.hasText(c.getClassificationCode()))
                .map(c -> new SourceItem("CONTRACT", c.getContractId(),
                        contractLabel(c), "業務の分類が空です"))
                .toList());
        return dto;
    }

    // ---------------------------------------------------------------- 共通

    private void validateAdjustments(List<Adjustment> adjustments) {
        if (adjustments == null) {
            return;
        }
        for (Adjustment adjustment : adjustments) {
            if (!StringUtils.hasText(adjustment.getFieldKey())
                    || !StringUtils.hasText(adjustment.getValue())
                    || !StringUtils.hasText(adjustment.getReason())) {
                throw BusinessException.of(400, "dispatchReport.error.adjustmentReasonRequired");
            }
        }
    }

    private DispatchAnnualReportDraft findDraft(Long officeId, int fiscalYear) {
        if (officeId == null) {
            return null;
        }
        return draftMapper.selectOne(new LambdaQueryWrapper<DispatchAnnualReportDraft>()
                .eq(DispatchAnnualReportDraft::getTenantId, tenantId())
                .eq(DispatchAnnualReportDraft::getDispatchOfficeId, officeId)
                .eq(DispatchAnnualReportDraft::getFiscalYear, fiscalYear));
    }

    private Map<String, String> readManual(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {
                    });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<Adjustment> readAdjustments(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<List<Adjustment>>() {
                    });
        } catch (Exception e) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            throw new IllegalStateException("JSONへ変換できませんでした", e);
        }
    }

    private DispatchOffice requireOffice(Long officeId) {
        DispatchOffice office = officeId == null ? null
                : officeMapper.selectOne(new LambdaQueryWrapper<DispatchOffice>()
                .eq(DispatchOffice::getTenantId, tenantId())
                .eq(DispatchOffice::getId, officeId));
        if (office == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return office;
    }

    /** 管理者・HR以外は403。menu・action権限の層と重ねる最終防衛。 */
    private void assertAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }

    private BigDecimal taxRatePercent() {
        return systemConfigService.getDecimal(CONFIG_TAX_RATE, new BigDecimal("10"));
    }

    private boolean overlaps(ContractRow contract, LocalDate from, LocalDate to) {
        return DispatchWorkMonthCoverage.overlaps(contract, from, to);
    }

    /** 派遣が始まった契約か。準備中の契約と、始まる前に解約した契約は人数に入れない。 */
    private boolean dispatched(ContractRow contract) {
        if (StatusConstants.CONTRACT_PREPARING.equals(contract.getContractStatus())) {
            return false;
        }
        return !(StatusConstants.CONTRACT_CANCELLED.equals(contract.getContractStatus())
                && contract.getStartDate() != null && contract.getEndDate() != null
                && contract.getEndDate().isBefore(contract.getStartDate()));
    }

    private boolean activeOn(ContractRow contract, LocalDate date) {
        return contract.getStartDate() != null
                && !contract.getStartDate().isAfter(date)
                && (contract.getEndDate() == null || !contract.getEndDate().isBefore(date));
    }

    private boolean officeContract(List<ContractRow> contracts, Long contractId) {
        return contractId != null && contracts.stream()
                .anyMatch(c -> c.getContractId().equals(contractId));
    }

    /** 記録の対象がこの事業所の人か（契約指定があればその契約、無ければ年度に重なる契約）。 */
    private boolean officeWorker(List<ContractRow> contracts, RecordRow row) {
        if (row.getContractId() != null) {
            return officeContract(contracts, row.getContractId());
        }
        return row.getWorkerId() != null && contracts.stream()
                .anyMatch(c -> c.getEngineerId().equals(row.getWorkerId()));
    }

    private List<RecordRow> trainingsInYear(List<ContractRow> contracts,
                                            List<RecordRow> trainings,
                                            LocalDate periodStart, LocalDate periodEnd) {
        return trainings.stream()
                .filter(r -> r.getRecordDate() != null
                        && !r.getRecordDate().isBefore(periodStart)
                        && !r.getRecordDate().isAfter(periodEnd))
                .filter(r -> officeWorker(contracts, r))
                .toList();
    }

    private EngineerDispatchEmployment employmentAt(
            Map<Long, List<EngineerDispatchEmployment>> employments,
            Long engineerId, LocalDate date) {
        if (engineerId == null || date == null) {
            return null;
        }
        return employments.getOrDefault(engineerId, List.of()).stream()
                .filter(e -> e.getValidFrom() != null && !e.getValidFrom().isAfter(date))
                .filter(e -> e.getValidTo() == null || !e.getValidTo().isBefore(date))
                .max(Comparator.comparing(EngineerDispatchEmployment::getValidFrom))
                .orElse(null);
    }

    /**
     * 期間内の雇用形態。年度末日に雇用が終わっている人（退職者）も内訳に入れるため、
     * 基準日に無ければ期間と重なる最新の雇用条件で判定する。
     */
    private String termInYear(Aggregation agg, Long engineerId, LocalDate asOf) {
        String term = termAt(agg, engineerId, asOf);
        if (term != null) {
            return term;
        }
        return agg.employments().getOrDefault(engineerId, List.of()).stream()
                .filter(e -> e.getValidFrom() != null
                        && !e.getValidFrom().isAfter(agg.periodEnd()))
                .filter(e -> e.getValidTo() == null
                        || !e.getValidTo().isBefore(agg.periodStart()))
                .max(Comparator.comparing(EngineerDispatchEmployment::getValidFrom))
                .map(EngineerDispatchEmployment::getEmploymentTermType)
                .orElse(null);
    }

    /** その月の雇用条件。月末日に無ければ（月の途中の退職）、その月と重なる最新の行を使う。 */
    private EngineerDispatchEmployment employmentInMonth(Aggregation agg, Long engineerId,
                                                         YearMonth month) {
        EngineerDispatchEmployment atMonthEnd =
                employmentAt(agg.employments(), engineerId, month.atEndOfMonth());
        if (atMonthEnd != null) {
            return atMonthEnd;
        }
        return agg.employments().getOrDefault(engineerId, List.of()).stream()
                .filter(e -> e.getValidFrom() != null
                        && !e.getValidFrom().isAfter(month.atEndOfMonth()))
                .filter(e -> e.getValidTo() == null
                        || !e.getValidTo().isBefore(month.atDay(1)))
                .max(Comparator.comparing(EngineerDispatchEmployment::getValidFrom))
                .orElse(null);
    }

    private String termInMonth(Aggregation agg, Long engineerId, YearMonth month) {
        EngineerDispatchEmployment employment = employmentInMonth(agg, engineerId, month);
        return employment == null ? null : employment.getEmploymentTermType();
    }

    /** その月に協定対象か。雇用条件に無ければ、その月と重なる契約の値で決める。 */
    private boolean agreementTargetInMonth(Aggregation agg, Long engineerId, YearMonth month) {
        EngineerDispatchEmployment employment = employmentInMonth(agg, engineerId, month);
        if (employment != null && employment.getAgreementTargetFlag() != null) {
            return Integer.valueOf(1).equals(employment.getAgreementTargetFlag());
        }
        return agg.contracts().stream()
                .filter(c -> c.getEngineerId().equals(engineerId))
                .filter(c -> overlaps(c, month.atDay(1), month.atEndOfMonth()))
                .anyMatch(c -> Integer.valueOf(1).equals(c.getAgreementTargetFlag()));
    }

    private String termAt(Aggregation agg, Long engineerId, LocalDate date) {
        EngineerDispatchEmployment employment =
                employmentAt(agg.employments(), engineerId, date);
        return employment == null ? null : employment.getEmploymentTermType();
    }

    private LocalDate continuousStart(Aggregation agg, Long engineerId, LocalDate date) {
        EngineerDispatchEmployment employment =
                employmentAt(agg.employments(), engineerId, date);
        return employment == null ? null : employment.getContinuousEmploymentStartDate();
    }

    private boolean continuousOver1Year(Aggregation agg, Long engineerId, LocalDate date) {
        LocalDate start = continuousStart(agg, engineerId, date);
        return start != null && !start.plusYears(1).isAfter(date);
    }

    private boolean agreementTargetAt(Aggregation agg, Long engineerId, LocalDate date) {
        EngineerDispatchEmployment employment =
                employmentAt(agg.employments(), engineerId, date);
        if (employment != null && employment.getAgreementTargetFlag() != null) {
            return Integer.valueOf(1).equals(employment.getAgreementTargetFlag());
        }
        return agg.contracts().stream()
                .filter(c -> c.getEngineerId().equals(engineerId))
                .filter(c -> activeOn(c, date))
                .anyMatch(c -> Integer.valueOf(1).equals(c.getAgreementTargetFlag()));
    }

    /** 「同じ職場に1年以上派遣見込み」の判定結果（#1521）。 */
    private enum WorkplaceProspect { YES, NO, UNDECIDED }

    private record WorkplaceProspectResult(WorkplaceProspect prospect, List<Long> undecidedContractIds) {
    }

    private boolean sameWorkplaceProspect(Aggregation agg, Long engineerId) {
        return evaluateWorkplaceProspect(agg.contracts(), agg.employments(), agg.periodEnd(), engineerId)
                .prospect() == WorkplaceProspect.YES;
    }

    /**
     * 同じ職場に1年以上派遣見込みか。雇用契約期間が通算1年以上で、年度末に派遣中の職場
     * （就業事業所と組織単位の組）への派遣契約の期間を足して1年以上の人。重なる期間は1回だけ数え、
     * 派遣していない期間は足さない。空白が3か月を超えても前の期間は捨てない（初期値。#1521）。
     * 組織単位の分からない契約の扱いしだいで結果が変わる人は、判定できないものとして返す。
     */
    private WorkplaceProspectResult evaluateWorkplaceProspect(
            List<ContractRow> contracts, Map<Long, List<EngineerDispatchEmployment>> employments,
            LocalDate periodEnd, Long engineerId) {
        EngineerDispatchEmployment employment = employmentAt(employments, engineerId, periodEnd);
        if (employment == null) {
            return new WorkplaceProspectResult(WorkplaceProspect.NO, List.of());
        }
        boolean employmentProspect =
                EngineerDispatchEmployment.TERM_INDEFINITE.equals(employment.getEmploymentTermType())
                        || (employment.getContinuousEmploymentStartDate() != null
                        && employment.getEmploymentEndDate() != null
                        && coversOneYear(employment.getContinuousEmploymentStartDate(),
                        employment.getEmploymentEndDate()));
        if (!employmentProspect) {
            return new WorkplaceProspectResult(WorkplaceProspect.NO, List.of());
        }
        List<LimitationDateCalculator.ChainContract> chain = contracts.stream()
                .filter(c -> c.getEngineerId().equals(engineerId) && c.getWorkplaceId() != null)
                .map(c -> new LimitationDateCalculator.ChainContract(
                        c.getContractId(), c.getEngineerId(), "派遣", c.getContractStatus(),
                        c.getStartDate(), c.getEndDate() == null ? periodEnd : c.getEndDate(),
                        c.getCustomerId(), c.getWorkplaceId(), c.getWorkplaceUnitId(),
                        c.getOrganizationUnit()))
                .filter(LimitationDateCalculator::isCountable)
                .toList();
        List<LimitationDateCalculator.ChainContract> targets = chain.stream()
                .filter(c -> !c.start().isAfter(periodEnd) && !c.end().isBefore(periodEnd))
                .toList();
        Set<Long> undecidedContractIds = new LinkedHashSet<>();
        for (LimitationDateCalculator.ChainContract target : targets) {
            List<LimitationDateCalculator.ChainContract> same = sameScopeContracts(chain, target);
            if (!unitUnknown(target) && totalsOneYear(same)) {
                return new WorkplaceProspectResult(WorkplaceProspect.YES, List.of());
            }
            // 同じ事業所の、組織単位の分からない契約も同じ職場だったとしたら1年に届くか。
            List<LimitationDateCalculator.ChainContract> unknownAtWorkplace = chain.stream()
                    .filter(c -> unitUnknown(c) && c.workplaceId().equals(target.workplaceId()))
                    .toList();
            if (unknownAtWorkplace.isEmpty()) {
                continue;
            }
            boolean targetUndecided;
            if (!unitUnknown(target)) {
                List<LimitationDateCalculator.ChainContract> possible = chain.stream()
                        .filter(c -> same.contains(c) || unknownAtWorkplace.contains(c))
                        .toList();
                targetUndecided = totalsOneYear(possible);
            } else {
                targetUndecided = totalsOneYear(unknownAtWorkplace)
                        || chain.stream()
                        .filter(c -> !unitUnknown(c) && c.workplaceId().equals(target.workplaceId()))
                        .anyMatch(known -> {
                            List<LimitationDateCalculator.ChainContract> knownSame =
                                    sameScopeContracts(chain, known);
                            List<LimitationDateCalculator.ChainContract> possible = chain.stream()
                                    .filter(c -> knownSame.contains(c) || unknownAtWorkplace.contains(c))
                                    .toList();
                            return totalsOneYear(possible);
                        });
            }
            if (targetUndecided) {
                unknownAtWorkplace.forEach(c -> undecidedContractIds.add(c.contractId()));
            }
        }
        return !undecidedContractIds.isEmpty()
                ? new WorkplaceProspectResult(WorkplaceProspect.UNDECIDED, List.copyOf(undecidedContractIds))
                : new WorkplaceProspectResult(WorkplaceProspect.NO, List.of());
    }

    private List<LimitationDateCalculator.ChainContract> sameScopeContracts(
            List<LimitationDateCalculator.ChainContract> chain,
            LimitationDateCalculator.ChainContract base) {
        return chain.stream()
                .filter(c -> c == base || LimitationDateCalculator.samePersonalScope(base, c))
                .toList();
    }

    private boolean unitUnknown(LimitationDateCalculator.ChainContract contract) {
        return contract.workplaceUnitId() == null
                && !StringUtils.hasText(contract.organizationUnit());
    }

    private static boolean totalsOneYear(List<LimitationDateCalculator.ChainContract> contracts) {
        return DispatchAnnualReportCalculator.totalsOneYear(contracts.stream()
                .map(c -> new LocalDate[] {c.start(), c.end()}).toList());
    }

    private List<Long> distinctWorkers(List<RecordRow> rows) {
        return rows.stream().map(RecordRow::getWorkerId).filter(Objects::nonNull)
                .distinct().toList();
    }

    private String engineerName(List<ContractRow> contracts, Long engineerId) {
        return contracts.stream()
                .filter(c -> c.getEngineerId().equals(engineerId))
                .map(ContractRow::getEngineerName)
                .filter(StringUtils::hasText)
                .findFirst().orElse("要員ID " + engineerId);
    }

    private String contractLabel(ContractRow contract) {
        return nzText(contract.getEngineerName()) + " / " + nzText(contract.getCustomerName())
                + " / 契約ID " + contract.getContractId();
    }

    private String methodLabel(String method) {
        return switch (nzText(method)) {
            case "OFF_JT" -> "OFF-JT";
            case "OJT" -> "OJT";
            default -> nzText(method);
        };
    }

    private void addCell(FaceTable table, String fieldKey, String label, String value,
                         String unit, List<SourceItem> sources) {
        Cell cell = new Cell();
        cell.setFace(table.getFace());
        cell.setFieldKey(fieldKey);
        cell.setLabel(label);
        cell.setValue(value == null ? "" : value);
        cell.setUnit(unit);
        cell.setSourceItems(sources == null ? new ArrayList<>() : new ArrayList<>(sources));
        table.getCells().add(cell);
    }

    /** 人数の欄。元の一覧の件数が表の数字と合うよう、人の一覧を付ける。 */
    private void addCountCell(FaceTable table, String fieldKey, String label,
                              List<Long> workerIds, Aggregation agg) {
        List<Long> distinct = workerIds.stream().distinct().toList();
        addCell(table, fieldKey, label, String.valueOf(distinct.size()), "人",
                distinct.stream().map(id -> new SourceItem("ENGINEER", id,
                        engineerName(agg.contracts(), id), null)).toList());
    }

    private List<SourceItem> contractSources(List<ContractRow> contracts) {
        return contracts.stream().map(c -> new SourceItem("CONTRACT", c.getContractId(),
                contractLabel(c), c.getStartDate() + " ～ " + c.getEndDate())).toList();
    }

    private SourceItem workRecordSource(WorkRecordRow record) {
        return new SourceItem("WORK_RECORD", record.getId(),
                nzText(record.getEngineerName()) + " " + record.getWorkMonth(),
                plain(record.getActualHours()) + "時間");
    }

    private List<SourceItem> workRecordSources(List<WorkRecordRow> records) {
        return records.stream().map(this::workRecordSource).toList();
    }

    private List<SourceItem> wageSources(List<WageRow> wages) {
        return wages.stream().map(w -> new SourceItem("WAGE", w.getId(),
                "要員ID " + w.getEngineerId() + " " + w.getTargetMonth(),
                plain(w.getLaborHours()) + "時間")).toList();
    }

    private List<SourceItem> recordSources(List<RecordRow> rows) {
        return rows.stream().map(r -> new SourceItem("RECORD", r.getId(),
                nzText(r.getWorkerName()) + " " + r.getRecordDate(),
                nzText(r.getContent()))).toList();
    }

    private BigDecimal parseDecimal(String value) {
        if (!StringUtils.hasText(value)) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(value.trim().replace(",", ""));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private String nzText(String value) {
        return value == null ? "" : value;
    }

    private String plain(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString();
    }

    private String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("hashの計算に失敗しました", e);
        }
    }
}
