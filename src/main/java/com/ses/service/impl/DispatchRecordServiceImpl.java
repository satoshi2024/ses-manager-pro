package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.dispatch.DispatchRecordBulkTrainingRequest;
import com.ses.dto.dispatch.DispatchRecordDto;
import com.ses.dto.dispatch.DispatchRecordListKey;
import com.ses.dto.dispatch.DispatchRecordOptionsDto;
import com.ses.dto.dispatch.DispatchRecordSaveRequest;
import com.ses.entity.CareerConsultingHistory;
import com.ses.entity.ComplianceComplaintHistory;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.EmploymentStabilityHistory;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.entity.TrainingCourse;
import com.ses.entity.TrainingHistory;
import com.ses.mapper.CareerConsultingHistoryMapper;
import com.ses.mapper.ComplianceComplaintHistoryMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DispatchRecordListMapper;
import com.ses.mapper.EmploymentStabilityHistoryMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.TrainingCourseMapper;
import com.ses.mapper.TrainingHistoryMapper;
import com.ses.service.DispatchRecordService;
import com.ses.service.compliance.ComplianceTenantResolver;
import com.ses.service.dispatch.EmploymentStabilityOutcome;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 派遣の記録の実装（#1022）。
 *
 * <p>4表とも追記専用。訂正・取消は新しい行を足し、元の行は変えない。
 * 同じ行への同時訂正は supersedes_event_id の一意制約（V244）でも止める。
 * event_id の再送は、内容が同じなら前の結果を返し、違えば409にする。</p>
 *
 * <p>本文（苦情・相談・希望の内容など）は、このクラスではログへ出さない。
 * 監査ログもURIとmethodだけを残す既存の仕組みのまま使う。</p>
 */
@Service
@RequiredArgsConstructor
public class DispatchRecordServiceImpl implements DispatchRecordService {

    static final String KIND_COMPLAINTS = "complaints";
    static final String KIND_TRAININGS = "trainings";
    static final String KIND_CONSULTINGS = "consultings";
    static final String KIND_STABILITY = "stability";
    private static final List<String> KINDS =
            List.of(KIND_COMPLAINTS, KIND_TRAININGS, KIND_CONSULTINGS, KIND_STABILITY);

    /** 全体の一覧の既定の件数。 */
    private static final long DEFAULT_LIST_SIZE = 20L;

    private static final String EVENT_CREATED = "CREATED";
    private static final String EVENT_CORRECTED = "CORRECTED";
    private static final String EVENT_CANCELLED = "CANCELLED";

    private static final Set<String> COMPLAINT_TYPES = Set.of("SOURCE", "CLIENT");
    private static final Set<String> TRAINING_METHODS = Set.of("OFF_JT", "OJT");
    private static final Set<String> TRAINING_CATEGORIES = Set.of("CAREER_PLAN", "SAFETY_HEALTH", "OTHER");
    private static final Set<String> RECORD_KINDS = Set.of("HEARING", "MEASURE");
    private static final Set<String> MEASURE_TYPES = Set.of(
            "DIRECT_HIRE_REQUEST", "NEW_DISPATCH_DESTINATION", "INDEFINITE_EMPLOYMENT_SOURCE",
            "CONTINUED_EMPLOYMENT_TRAINING", "PLANNED_INTRODUCTION_DISPATCH", "OTHER_MEASURE");
    private static final Set<String> PERIOD_BANDS = Set.of("A", "B", "C");

    private final ComplianceComplaintHistoryMapper complaintMapper;
    private final TrainingHistoryMapper trainingMapper;
    private final CareerConsultingHistoryMapper consultingMapper;
    private final EmploymentStabilityHistoryMapper stabilityMapper;
    private final DispatchRecordListMapper listMapper;
    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final CustomerMapper customerMapper;
    private final TrainingCourseMapper trainingCourseMapper;
    private final SysUserMapper sysUserMapper;
    private final DataScopeService dataScopeService;
    private final ComplianceTenantResolver tenantResolver;

    // ---------------------------------------------------------------
    // 契約配下
    // ---------------------------------------------------------------

    @Override
    public List<DispatchRecordDto> listByContract(Long contractId, String kind) {
        assertRead();
        requireKind(kind);
        requireDispatchContract(contractId);
        List<DispatchRecordDto> rows = effectiveRows(kind, w -> w.eq("contract_id", contractId));
        sortForList(rows);
        return present(rows);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto createByContract(Long contractId, String kind, DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        Contract contract = requireDispatchContract(contractId);
        Long workerId = resolveWorkerForContract(contract, request);
        return create(kind, request, contract, workerId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto correctByContract(Long contractId, String kind, String eventId,
                                               DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        requireDispatchContract(contractId);
        DispatchRecordDto target = requireTarget(kind, eventId);
        if (!Objects.equals(target.getContractId(), contractId)) {
            throw notFound();
        }
        return correct(kind, target, request);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto cancelByContract(Long contractId, String kind, String eventId,
                                              DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        requireDispatchContract(contractId);
        DispatchRecordDto target = requireTarget(kind, eventId);
        if (!Objects.equals(target.getContractId(), contractId)) {
            throw notFound();
        }
        return cancel(kind, target, request);
    }

    @Override
    public List<DispatchRecordDto> historyByContract(Long contractId, String kind, String eventId) {
        assertRead();
        requireKind(kind);
        requireDispatchContract(contractId);
        DispatchRecordDto target = requireTarget(kind, eventId);
        if (!Objects.equals(target.getContractId(), contractId)) {
            throw notFound();
        }
        return present(historyChain(kind, target));
    }

    // ---------------------------------------------------------------
    // 全体（要員起点・一覧）
    // ---------------------------------------------------------------

    @Override
    public Page<DispatchRecordDto> listOverall(String kind, Long workerId, Long customerId, Long contractId,
                                               LocalDate from, LocalDate to, long current, long size) {
        assertRead();
        if (StringUtils.hasText(kind)) {
            requireKind(kind);
        }
        if (workerId != null) {
            requireWorker(workerId);
        }
        if (contractId != null) {
            requireContract(contractId);
        }
        boolean scoped = dataScopeService.isScoped();
        Page<DispatchRecordListKey> keys = listMapper.selectEffectivePage(
                PageUtils.safePage(current, size, DEFAULT_LIST_SIZE), tenantId(),
                StringUtils.hasText(kind) ? kind : null, workerId, customerId, contractId, from, to,
                scoped ? dataScopeService.allowedContractIds() : null,
                scoped ? dataScopeService.allowedEngineerIds() : null);
        Map<String, Map<String, DispatchRecordDto>> byKind = new HashMap<>();
        keys.getRecords().stream()
                .collect(Collectors.groupingBy(DispatchRecordListKey::getKind,
                        Collectors.mapping(DispatchRecordListKey::getEventId, Collectors.toList())))
                .forEach((k, eventIds) -> byKind.put(k, find(k, w -> w.in("event_id", eventIds)).stream()
                        .collect(Collectors.toMap(DispatchRecordDto::getEventId, Function.identity()))));
        List<DispatchRecordDto> rows = new ArrayList<>();
        for (DispatchRecordListKey key : keys.getRecords()) {
            DispatchRecordDto row = byKind.get(key.getKind()).get(key.getEventId());
            if (KIND_COMPLAINTS.equals(key.getKind())) {
                row.setResolved(!key.isUnresolved());
            }
            rows.add(row);
        }
        Page<DispatchRecordDto> page = new Page<>(keys.getCurrent(), keys.getSize(), keys.getTotal());
        page.setRecords(present(rows));
        return page;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto createOverall(String kind, DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        Contract contract = null;
        Long workerId;
        if (request.getContractId() != null) {
            contract = requireDispatchContract(request.getContractId());
            workerId = resolveWorkerForContract(contract, request);
        } else {
            if (KIND_COMPLAINTS.equals(kind) || KIND_STABILITY.equals(kind)) {
                throw BusinessException.of(400, "dispatchRecord.error.contractRequired");
            }
            if (request.getWorkerId() == null) {
                throw BusinessException.of(400, "dispatchRecord.error.workerRequired");
            }
            workerId = request.getWorkerId();
            requireWorker(workerId);
        }
        return create(kind, request, contract, workerId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto correctOverall(String kind, String eventId, DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        DispatchRecordDto target = requireTarget(kind, eventId);
        assertTargetScope(target);
        return correct(kind, target, request);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DispatchRecordDto cancelOverall(String kind, String eventId, DispatchRecordSaveRequest request) {
        assertWrite();
        requireKind(kind);
        DispatchRecordDto target = requireTarget(kind, eventId);
        assertTargetScope(target);
        return cancel(kind, target, request);
    }

    @Override
    public List<DispatchRecordDto> historyOverall(String kind, String eventId) {
        assertRead();
        requireKind(kind);
        DispatchRecordDto target = requireTarget(kind, eventId);
        assertTargetScope(target);
        return present(historyChain(kind, target));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<DispatchRecordDto> createTrainingsBulk(DispatchRecordBulkTrainingRequest request) {
        assertWrite();
        if (request.getContractId() != null) {
            // 複数要員の訓練は契約に付けない。契約に付ける分は契約配下から登録する。
            throw BusinessException.of(400, "dispatchRecord.error.bulkContract");
        }
        if (!StringUtils.hasText(request.getEventId()) || request.getEventId().trim().length() > 50) {
            throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
        }
        List<Long> workerIds = new ArrayList<>(new LinkedHashSet<>(request.getWorkerIds()));
        // 1人でも範囲外なら全部を取り消すため、書き込む前に全員を確かめる。
        for (Long workerId : workerIds) {
            if (workerId == null) {
                throw BusinessException.of(400, "dispatchRecord.error.workerRequired");
            }
            requireWorker(workerId);
        }
        List<DispatchRecordSaveRequest> normalizedList = new ArrayList<>();
        for (Long workerId : workerIds) {
            DispatchRecordSaveRequest single = copyOf(request);
            single.setEventId(request.getEventId().trim() + ":" + workerId);
            single.setWorkerId(workerId);
            single.setContractId(null);
            DispatchRecordSaveRequest normalized = normalize(KIND_TRAININGS, single, null, workerId, false);
            DispatchRecordDto existing = findByEventId(KIND_TRAININGS, normalized.getEventId());
            if (existing != null && !canonical(KIND_TRAININGS, normalized, EVENT_CREATED, null, null)
                    .equals(canonicalOfExisting(existing))) {
                throw BusinessException.of(409, "dispatchRecord.error.eventIdConflict");
            }
            normalizedList.add(normalized);
        }
        validate(KIND_TRAININGS, normalizedList.get(0), false);
        List<DispatchRecordDto> result = new ArrayList<>();
        for (DispatchRecordSaveRequest normalized : normalizedList) {
            DispatchRecordDto existing = findByEventId(KIND_TRAININGS, normalized.getEventId());
            result.add(existing != null ? existing
                    : insert(KIND_TRAININGS, normalized, EVENT_CREATED, null, null));
        }
        return present(result);
    }

    @Override
    public DispatchRecordOptionsDto options() {
        assertWrite();
        String tenantId = tenantId();
        DispatchRecordOptionsDto dto = new DispatchRecordOptionsDto();
        List<Engineer> workers = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                .eq(Engineer::getTenantId, tenantId)
                .apply(com.ses.common.constant.StatusConstants.ENGINEER_NOT_INTERNAL_SQL)
                .orderByAsc(Engineer::getFullName).orderByAsc(Engineer::getId)
                .last("LIMIT 1000"));
        if (dataScopeService.isScoped()) {
            Set<Long> allowed = dataScopeService.allowedEngineerIds();
            workers.removeIf(worker -> !allowed.contains(worker.getId()));
        }
        dto.setWorkers(workers.stream()
                .map(worker -> new DispatchRecordOptionsDto.Option(worker.getId(), worker.getFullName()))
                .toList());
        dto.setCustomers(customerMapper.selectList(new LambdaQueryWrapper<Customer>()
                        .eq(Customer::getTenantId, tenantId)
                        .orderByAsc(Customer::getCompanyName).orderByAsc(Customer::getId)
                        .last("LIMIT 1000")).stream()
                .map(customer -> new DispatchRecordOptionsDto.Option(customer.getId(), customer.getCompanyName()))
                .toList());
        List<Contract> contracts = contractMapper.selectList(new LambdaQueryWrapper<Contract>()
                .eq(Contract::getTenantId, tenantId)
                .eq(Contract::getContractType, "派遣")
                .orderByDesc(Contract::getId)
                .last("LIMIT 1000"));
        if (dataScopeService.isScoped()) {
            Set<Long> allowed = dataScopeService.allowedContractIds();
            contracts.removeIf(contract -> !allowed.contains(contract.getId()));
        }
        Map<Long, String> workerNames = workers.stream()
                .collect(Collectors.toMap(Engineer::getId, Engineer::getFullName, (a, b) -> a));
        dto.setContracts(contracts.stream().map(contract -> {
            String name = (contract.getContractNo() != null ? contract.getContractNo() : "#" + contract.getId())
                    + (workerNames.containsKey(contract.getEngineerId())
                    ? " / " + workerNames.get(contract.getEngineerId()) : "");
            DispatchRecordOptionsDto.Option option = new DispatchRecordOptionsDto.Option(contract.getId(), name);
            option.setWorkerId(contract.getEngineerId());
            option.setCustomerId(contract.getCustomerId());
            return option;
        }).toList());
        dto.setCourses(trainingCourseMapper.selectList(new LambdaQueryWrapper<TrainingCourse>()
                        .eq(TrainingCourse::getTenantId, tenantId)
                        .orderByAsc(TrainingCourse::getName).orderByAsc(TrainingCourse::getId)
                        .last("LIMIT 1000")).stream()
                .map(course -> new DispatchRecordOptionsDto.Option(course.getId(), course.getName()))
                .toList());
        return dto;
    }

    @Override
    public boolean hasAnyRecordForContract(Long contractId, String tenantId) {
        // 取消済みの行も数える。記録が残る契約は消さず「解約」にしてもらう。
        return complaintMapper.selectCount(new LambdaQueryWrapper<ComplianceComplaintHistory>()
                        .eq(ComplianceComplaintHistory::getTenantId, tenantId)
                        .eq(ComplianceComplaintHistory::getContractId, contractId)) > 0
                || trainingMapper.selectCount(new LambdaQueryWrapper<TrainingHistory>()
                        .eq(TrainingHistory::getTenantId, tenantId)
                        .eq(TrainingHistory::getContractId, contractId)) > 0
                || consultingMapper.selectCount(new LambdaQueryWrapper<CareerConsultingHistory>()
                        .eq(CareerConsultingHistory::getTenantId, tenantId)
                        .eq(CareerConsultingHistory::getContractId, contractId)) > 0
                || stabilityMapper.selectCount(new LambdaQueryWrapper<EmploymentStabilityHistory>()
                        .eq(EmploymentStabilityHistory::getTenantId, tenantId)
                        .eq(EmploymentStabilityHistory::getContractId, contractId)) > 0;
    }

    // ---------------------------------------------------------------
    // 追加・訂正・取消の共通処理
    // ---------------------------------------------------------------

    private DispatchRecordDto create(String kind, DispatchRecordSaveRequest request,
                                     Contract contract, Long workerId) {
        boolean existingCase = false;
        if (KIND_COMPLAINTS.equals(kind) && StringUtils.hasText(request.getCaseId())) {
            List<DispatchRecordDto> caseRows = find(kind, w -> w.eq("case_id", request.getCaseId().trim()));
            existingCase = !caseRows.isEmpty();
            for (DispatchRecordDto row : caseRows) {
                if (!Objects.equals(row.getContractId(), contract == null ? null : contract.getId())
                        || !Objects.equals(row.getWorkerId(), workerId)) {
                    throw BusinessException.of(400, "dispatchRecord.error.caseMismatch");
                }
            }
        }
        DispatchRecordSaveRequest normalized = normalize(kind, request,
                contract == null ? null : contract.getId(), workerId, true);
        DispatchRecordDto existing = findByEventId(kind, normalized.getEventId());
        if (existing != null) {
            if (canonical(kind, normalized, EVENT_CREATED, null, null).equals(canonicalOfExisting(existing))) {
                return presentOne(existing);
            }
            throw BusinessException.of(409, "dispatchRecord.error.eventIdConflict");
        }
        validate(kind, normalized, existingCase);
        return presentOne(insert(kind, normalized, EVENT_CREATED, null, null));
    }

    private DispatchRecordDto correct(String kind, DispatchRecordDto target, DispatchRecordSaveRequest request) {
        String reason = reasonOf(request);
        if (request.getContractId() != null && !Objects.equals(request.getContractId(), target.getContractId())) {
            throw BusinessException.of(400, "dispatchRecord.error.workerMismatch");
        }
        if (request.getWorkerId() != null && !Objects.equals(request.getWorkerId(), target.getWorkerId())) {
            throw BusinessException.of(400, "dispatchRecord.error.workerMismatch");
        }
        DispatchRecordSaveRequest normalized = normalize(kind, request,
                target.getContractId(), target.getWorkerId(), false);
        if (KIND_COMPLAINTS.equals(kind)) {
            normalized.setCaseId(target.getCaseId());
        }
        DispatchRecordDto existing = findByEventId(kind, normalized.getEventId());
        if (existing != null) {
            if (canonical(kind, normalized, EVENT_CORRECTED, target.getEventId(), reason)
                    .equals(canonicalOfExisting(existing))) {
                return presentOne(existing);
            }
            throw BusinessException.of(409, "dispatchRecord.error.eventIdConflict");
        }
        if (!StringUtils.hasText(reason)) {
            throw BusinessException.of(400, "dispatchRecord.error.reasonRequired");
        }
        assertNotSuperseded(kind, target);
        validate(kind, normalized, true);
        return presentOne(insert(kind, normalized, EVENT_CORRECTED, target.getEventId(), reason));
    }

    private DispatchRecordDto cancel(String kind, DispatchRecordDto target, DispatchRecordSaveRequest request) {
        String reason = reasonOf(request);
        if (!StringUtils.hasText(request.getEventId())) {
            throw BusinessException.of(400, "dispatchRecord.error.required");
        }
        // 取消行は元の内容を写し、event_typeと理由だけを変える。
        DispatchRecordSaveRequest normalized = normalize(kind, requestOf(target),
                target.getContractId(), target.getWorkerId(), false);
        normalized.setEventId(request.getEventId().trim());
        DispatchRecordDto existing = findByEventId(kind, normalized.getEventId());
        if (existing != null) {
            if (canonical(kind, normalized, EVENT_CANCELLED, target.getEventId(), reason)
                    .equals(canonicalOfExisting(existing))) {
                return presentOne(existing);
            }
            throw BusinessException.of(409, "dispatchRecord.error.eventIdConflict");
        }
        if (!StringUtils.hasText(reason)) {
            throw BusinessException.of(400, "dispatchRecord.error.reasonRequired");
        }
        assertNotSuperseded(kind, target);
        return presentOne(insert(kind, normalized, EVENT_CANCELLED, target.getEventId(), reason));
    }

    /** 訂正済み・取消済みの行をもう一度訂正・取消しようとしたら409。 */
    private void assertNotSuperseded(String kind, DispatchRecordDto target) {
        if (successorOf(kind, target.getEventId()) != null || EVENT_CANCELLED.equals(target.getEventType())) {
            throw BusinessException.of(409, "dispatchRecord.error.alreadyCorrected");
        }
    }

    private DispatchRecordDto insert(String kind, DispatchRecordSaveRequest normalized,
                                     String eventType, String supersedesEventId, String reason) {
        try {
            return switch (kind) {
                case KIND_COMPLAINTS -> {
                    ComplianceComplaintHistory entity = new ComplianceComplaintHistory();
                    fillCommon(entity, normalized, eventType, supersedesEventId, reason);
                    entity.setCaseId(normalized.getCaseId());
                    entity.setComplaintType(normalized.getComplaintType());
                    entity.setReceivedAt(normalized.getReceivedAt());
                    entity.setContent(normalized.getContent());
                    entity.setAction(normalized.getAction());
                    entity.setResolution(normalized.getResolution());
                    entity.setNotifiedAt(normalized.getNotifiedAt());
                    entity.setProcessedOn(normalized.getProcessedOn());
                    complaintMapper.insert(entity);
                    yield toDto(entity);
                }
                case KIND_TRAININGS -> {
                    TrainingHistory entity = new TrainingHistory();
                    fillCommon(entity, normalized, eventType, supersedesEventId, reason);
                    entity.setTrainingDate(normalized.getStartedAt() == null
                            ? null : normalized.getStartedAt().toLocalDate());
                    entity.setMinutes(normalized.getMinutes());
                    entity.setContent(normalized.getContent());
                    entity.setStartedAt(normalized.getStartedAt());
                    entity.setEndedAt(normalized.getEndedAt());
                    entity.setMethod(normalized.getMethod());
                    entity.setPaidFlag(toFlag(normalized.getPaidFlag()));
                    entity.setFreeFlag(toFlag(normalized.getFreeFlag()));
                    entity.setCategory(normalized.getCategory());
                    entity.setAtHiringFlag(toFlag(normalized.getAtHiringFlag()));
                    entity.setCourseId(normalized.getCourseId());
                    trainingMapper.insert(entity);
                    yield toDto(entity);
                }
                case KIND_CONSULTINGS -> {
                    CareerConsultingHistory entity = new CareerConsultingHistory();
                    fillCommon(entity, normalized, eventType, supersedesEventId, reason);
                    entity.setConsultingDate(normalized.getConsultingDate());
                    entity.setContent(normalized.getContent());
                    entity.setRequestedOn(normalized.getRequestedOn());
                    entity.setConsultantName(normalized.getConsultantName());
                    entity.setMethod(normalized.getMethod());
                    consultingMapper.insert(entity);
                    yield toDto(entity);
                }
                default -> {
                    EmploymentStabilityHistory entity = new EmploymentStabilityHistory();
                    fillCommon(entity, normalized, eventType, supersedesEventId, reason);
                    entity.setRequestAt(normalized.getRequestAt());
                    entity.setRequestMethod(normalized.getRequestMethod());
                    entity.setResponseAt(normalized.getResponseAt());
                    entity.setResponseContent(normalized.getResponseContent());
                    entity.setAction(normalized.getAction());
                    entity.setOutcome(normalized.getOutcome());
                    entity.setRecordKind(normalized.getRecordKind());
                    entity.setHearingOn(normalized.getHearingOn());
                    entity.setHearingContent(normalized.getHearingContent());
                    entity.setMeasureType(normalized.getMeasureType());
                    entity.setImplementedOn(normalized.getImplementedOn());
                    entity.setClientAccepted(toFlag(normalized.getClientAccepted()));
                    entity.setExpectedPeriodBand(normalized.getExpectedPeriodBand());
                    stabilityMapper.insert(entity);
                    yield toDto(entity);
                }
            };
        } catch (DuplicateKeyException e) {
            // 同時送信で先に同じevent_idが入った場合は、内容が同じならその結果を返す。
            DispatchRecordDto existing = findByEventId(kind, normalized.getEventId());
            if (existing != null) {
                if (canonical(kind, normalized, eventType, supersedesEventId, reason)
                        .equals(canonicalOfExisting(existing))) {
                    return existing;
                }
                throw BusinessException.of(409, "dispatchRecord.error.eventIdConflict");
            }
            // supersedes_event_idの一意制約に当たった場合は同時訂正の競合。
            throw BusinessException.of(409, "dispatchRecord.error.alreadyCorrected");
        }
    }

    private void fillCommon(Object entity, DispatchRecordSaveRequest normalized,
                            String eventType, String supersedesEventId, String reason) {
        // 4表で共通の列。entityごとに型が違うためここで分ける。
        if (entity instanceof ComplianceComplaintHistory e) {
            e.setTenantId(tenantId());
            e.setContractId(normalized.getContractId());
            e.setWorkerId(normalized.getWorkerId());
            e.setEventId(normalized.getEventId());
            e.setEventType(eventType);
            e.setSupersedesEventId(supersedesEventId);
            e.setCorrectionReason(reason);
            e.setActorUserId(SecurityUtils.currentUserId());
            e.setOccurredAt(LocalDateTime.now());
            e.setVersion(0);
        } else if (entity instanceof TrainingHistory e) {
            e.setTenantId(tenantId());
            e.setContractId(normalized.getContractId());
            e.setWorkerId(normalized.getWorkerId());
            e.setEventId(normalized.getEventId());
            e.setEventType(eventType);
            e.setSupersedesEventId(supersedesEventId);
            e.setCorrectionReason(reason);
            e.setActorUserId(SecurityUtils.currentUserId());
            e.setOccurredAt(LocalDateTime.now());
            e.setVersion(0);
        } else if (entity instanceof CareerConsultingHistory e) {
            e.setTenantId(tenantId());
            e.setContractId(normalized.getContractId());
            e.setWorkerId(normalized.getWorkerId());
            e.setEventId(normalized.getEventId());
            e.setEventType(eventType);
            e.setSupersedesEventId(supersedesEventId);
            e.setCorrectionReason(reason);
            e.setActorUserId(SecurityUtils.currentUserId());
            e.setOccurredAt(LocalDateTime.now());
            e.setVersion(0);
        } else if (entity instanceof EmploymentStabilityHistory e) {
            e.setTenantId(tenantId());
            e.setContractId(normalized.getContractId());
            e.setWorkerId(normalized.getWorkerId());
            e.setEventId(normalized.getEventId());
            e.setEventType(eventType);
            e.setSupersedesEventId(supersedesEventId);
            e.setCorrectionReason(reason);
            e.setActorUserId(SecurityUtils.currentUserId());
            e.setOccurredAt(LocalDateTime.now());
            e.setVersion(0);
        }
    }

    // ---------------------------------------------------------------
    // 正規化・検証・冪等比較
    // ---------------------------------------------------------------

    /**
     * 区分に関係する項目だけを残し、空白を落として比較と保存の形をそろえる。
     * 値の無い法定項目は推測で埋めない（NULLのままにする）。
     */
    private DispatchRecordSaveRequest normalize(String kind, DispatchRecordSaveRequest request,
                                                Long contractId, Long workerId, boolean create) {
        DispatchRecordSaveRequest n = new DispatchRecordSaveRequest();
        n.setEventId(request.getEventId() == null ? null : request.getEventId().trim());
        n.setContractId(contractId);
        n.setWorkerId(workerId);
        switch (kind) {
            case KIND_COMPLAINTS -> {
                n.setCaseId(trimToNull(request.getCaseId()));
                if (n.getCaseId() == null && create) {
                    n.setCaseId(n.getEventId());
                }
                n.setComplaintType(trimToNull(request.getComplaintType()));
                n.setReceivedAt(request.getReceivedAt());
                n.setContent(trimToNull(request.getContent()));
                n.setAction(trimToNull(request.getAction()));
                n.setResolution(trimToNull(request.getResolution()));
                n.setNotifiedAt(request.getNotifiedAt());
                n.setProcessedOn(request.getProcessedOn());
            }
            case KIND_TRAININGS -> {
                n.setContent(trimToNull(request.getContent()));
                n.setStartedAt(request.getStartedAt());
                n.setEndedAt(request.getEndedAt());
                n.setMethod(trimToNull(request.getMethod()));
                n.setPaidFlag(request.getPaidFlag());
                n.setFreeFlag(request.getFreeFlag());
                n.setCategory(trimToNull(request.getCategory()));
                n.setAtHiringFlag(request.getAtHiringFlag());
                n.setCourseId(request.getCourseId());
                n.setMinutes(request.getMinutes());
                if (n.getMinutes() == null && n.getStartedAt() != null && n.getEndedAt() != null
                        && n.getEndedAt().isAfter(n.getStartedAt())) {
                    n.setMinutes((int) Duration.between(n.getStartedAt(), n.getEndedAt()).toMinutes());
                }
            }
            case KIND_CONSULTINGS -> {
                n.setConsultingDate(request.getConsultingDate());
                n.setContent(trimToNull(request.getContent()));
                n.setRequestedOn(request.getRequestedOn());
                n.setConsultantName(trimToNull(request.getConsultantName()));
                n.setMethod(trimToNull(request.getMethod()));
            }
            default -> {
                n.setRecordKind(trimToNull(request.getRecordKind()));
                n.setHearingOn(request.getHearingOn());
                n.setHearingContent(trimToNull(request.getHearingContent()));
                n.setMeasureType(trimToNull(request.getMeasureType()));
                n.setImplementedOn(request.getImplementedOn());
                n.setClientAccepted(request.getClientAccepted());
                n.setExpectedPeriodBand(trimToNull(request.getExpectedPeriodBand()));
                n.setRequestAt(request.getRequestAt());
                n.setRequestMethod(trimToNull(request.getRequestMethod()));
                n.setResponseAt(request.getResponseAt());
                n.setResponseContent(trimToNull(request.getResponseContent()));
                n.setAction(trimToNull(request.getAction()));
                // 2号の結果は就業した／しなかったの選択値だけ（#1112・#1113）。
                // 旧・完全一致値は確定値へ寄せる。他の措置の結果は台帳用の自由文のまま。
                String outcome = trimToNull(request.getOutcome());
                n.setOutcome("NEW_DISPATCH_DESTINATION".equals(n.getMeasureType())
                        ? EmploymentStabilityOutcome.normalizeForSave(outcome) : outcome);
            }
        }
        return n;
    }

    private void validate(String kind, DispatchRecordSaveRequest n, boolean existingCaseOrCorrection) {
        LocalDate today = LocalDate.now();
        switch (kind) {
            case KIND_COMPLAINTS -> {
                if (n.getReceivedAt() == null || n.getComplaintType() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.required");
                }
                if (!COMPLAINT_TYPES.contains(n.getComplaintType())) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                assertNotFuture(n.getReceivedAt(), today);
                assertNotFuture(n.getNotifiedAt(), today);
                assertNotFuture(n.getProcessedOn(), today);
                if (n.getProcessedOn() != null && n.getProcessedOn().isBefore(n.getReceivedAt())) {
                    // 処理日が申出を受けた日より前はあり得ない（#1102）。
                    throw BusinessException.of(400, "dispatchRecord.error.periodOrder");
                }
                if (existingCaseOrCorrection) {
                    if (n.getContent() == null && n.getAction() == null && n.getResolution() == null) {
                        throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                    }
                } else if (n.getContent() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                }
            }
            case KIND_TRAININGS -> {
                if (n.getStartedAt() == null || n.getEndedAt() == null || n.getMethod() == null
                        || n.getCategory() == null || n.getPaidFlag() == null || n.getFreeFlag() == null
                        || n.getAtHiringFlag() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.required");
                }
                if (n.getContent() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                }
                if (!TRAINING_METHODS.contains(n.getMethod()) || !TRAINING_CATEGORIES.contains(n.getCategory())) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                if (!n.getEndedAt().isAfter(n.getStartedAt())) {
                    throw BusinessException.of(400, "dispatchRecord.error.periodOrder");
                }
                if (n.getEndedAt().isAfter(LocalDateTime.now())) {
                    throw BusinessException.of(400, "dispatchRecord.error.future");
                }
                if (n.getMinutes() != null && n.getMinutes() <= 0) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                if (n.getCourseId() != null && trainingCourseMapper.selectCount(
                        new LambdaQueryWrapper<TrainingCourse>()
                                .eq(TrainingCourse::getTenantId, tenantId())
                                .eq(TrainingCourse::getId, n.getCourseId())) == 0) {
                    throw BusinessException.of(400, "dispatchRecord.error.courseNotFound");
                }
            }
            case KIND_CONSULTINGS -> {
                if (n.getConsultingDate() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.required");
                }
                if (n.getContent() == null) {
                    throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                }
                assertNotFuture(n.getConsultingDate(), today);
                assertNotFuture(n.getRequestedOn(), today);
            }
            default -> {
                if (n.getRecordKind() == null || !RECORD_KINDS.contains(n.getRecordKind())) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                if (n.getMeasureType() != null && !MEASURE_TYPES.contains(n.getMeasureType())) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                if (n.getExpectedPeriodBand() != null && !PERIOD_BANDS.contains(n.getExpectedPeriodBand())) {
                    throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                }
                assertNotFuture(n.getHearingOn(), today);
                assertNotFuture(n.getImplementedOn(), today);
                assertNotFuture(n.getRequestAt(), today);
                assertNotFuture(n.getResponseAt(), today);
                if ("HEARING".equals(n.getRecordKind())) {
                    if (n.getHearingOn() == null) {
                        throw BusinessException.of(400, "dispatchRecord.error.required");
                    }
                    if (n.getHearingContent() == null) {
                        throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                    }
                } else {
                    if (n.getMeasureType() == null || n.getImplementedOn() == null) {
                        throw BusinessException.of(400, "dispatchRecord.error.required");
                    }
                    // 2号の結果は自由文を受け付けない（「就業に至らなかった」の
                    // 部分一致誤集計を防ぐ。未入力は事業報告の不足一覧で止める）。
                    if ("NEW_DISPATCH_DESTINATION".equals(n.getMeasureType())
                            && n.getOutcome() != null
                            && !EmploymentStabilityOutcome.isCanonical(n.getOutcome())) {
                        throw BusinessException.of(400, "dispatchRecord.error.invalidValue");
                    }
                    if (n.getAction() == null) {
                        throw BusinessException.of(400, "dispatchRecord.error.contentRequired");
                    }
                }
            }
        }
    }

    private void assertNotFuture(LocalDate date, LocalDate today) {
        if (date != null && date.isAfter(today)) {
            throw BusinessException.of(400, "dispatchRecord.error.future");
        }
    }

    /** 冪等比較用の正規形。本文そのものはログやエラーへ出さず、比較だけに使う。 */
    private String canonical(String kind, DispatchRecordSaveRequest n,
                             String eventType, String supersedesEventId, String reason) {
        List<Object> parts = new ArrayList<>(List.of(kind, eventType,
                String.valueOf(supersedesEventId), String.valueOf(reason),
                String.valueOf(n.getContractId()), String.valueOf(n.getWorkerId())));
        switch (kind) {
            case KIND_COMPLAINTS -> parts.addAll(List.of(
                    String.valueOf(n.getCaseId()), String.valueOf(n.getComplaintType()),
                    String.valueOf(n.getReceivedAt()), String.valueOf(n.getContent()),
                    String.valueOf(n.getAction()), String.valueOf(n.getResolution()),
                    String.valueOf(n.getNotifiedAt()), String.valueOf(n.getProcessedOn())));
            case KIND_TRAININGS -> parts.addAll(List.of(
                    String.valueOf(n.getStartedAt()), String.valueOf(n.getEndedAt()),
                    String.valueOf(n.getMethod()), String.valueOf(n.getPaidFlag()),
                    String.valueOf(n.getFreeFlag()), String.valueOf(n.getCategory()),
                    String.valueOf(n.getAtHiringFlag()), String.valueOf(n.getCourseId()),
                    String.valueOf(n.getMinutes()), String.valueOf(n.getContent())));
            case KIND_CONSULTINGS -> parts.addAll(List.of(
                    String.valueOf(n.getConsultingDate()), String.valueOf(n.getRequestedOn()),
                    String.valueOf(n.getConsultantName()), String.valueOf(n.getMethod()),
                    String.valueOf(n.getContent())));
            default -> parts.addAll(List.of(
                    String.valueOf(n.getRecordKind()), String.valueOf(n.getHearingOn()),
                    String.valueOf(n.getHearingContent()), String.valueOf(n.getMeasureType()),
                    String.valueOf(n.getImplementedOn()), String.valueOf(n.getClientAccepted()),
                    String.valueOf(n.getExpectedPeriodBand()), String.valueOf(n.getRequestAt()),
                    String.valueOf(n.getRequestMethod()), String.valueOf(n.getResponseAt()),
                    String.valueOf(n.getResponseContent()), String.valueOf(n.getAction()),
                    String.valueOf(n.getOutcome())));
        }
        return parts.stream().map(String::valueOf).collect(Collectors.joining("\u0001"));
    }

    private String canonicalOfExisting(DispatchRecordDto existing) {
        DispatchRecordSaveRequest n = normalize(existing.getKind(), requestOf(existing),
                existing.getContractId(), existing.getWorkerId(), false);
        if (KIND_COMPLAINTS.equals(existing.getKind())) {
            n.setCaseId(existing.getCaseId());
        }
        return canonical(existing.getKind(), n, existing.getEventType(),
                existing.getSupersedesEventId(), existing.getCorrectionReason());
    }

    // ---------------------------------------------------------------
    // 読み取り・有効行・履歴・表示
    // ---------------------------------------------------------------

    /** tenant内の行を登録順に読む。条件を必ず付け、表を全件読まない（列名は4表で共通のものだけを使う）。 */
    private List<DispatchRecordDto> find(String kind, Consumer<QueryWrapper<?>> filter) {
        return switch (kind) {
            case KIND_COMPLAINTS -> complaintMapper.selectList(
                    this.<ComplianceComplaintHistory>filtered(filter)).stream().map(this::toDto).toList();
            case KIND_TRAININGS -> trainingMapper.selectList(
                    this.<TrainingHistory>filtered(filter)).stream().map(this::toDto).toList();
            case KIND_CONSULTINGS -> consultingMapper.selectList(
                    this.<CareerConsultingHistory>filtered(filter)).stream().map(this::toDto).toList();
            default -> stabilityMapper.selectList(
                    this.<EmploymentStabilityHistory>filtered(filter)).stream().map(this::toDto).toList();
        };
    }

    private <T> QueryWrapper<T> filtered(Consumer<QueryWrapper<?>> filter) {
        QueryWrapper<T> wrapper = new QueryWrapper<>();
        wrapper.eq("tenant_id", tenantId());
        filter.accept(wrapper);
        wrapper.orderByAsc("id");
        return wrapper;
    }

    /** 指定した行を訂正・取消した行。無ければnull（supersedes_event_id は一意）。 */
    private DispatchRecordDto successorOf(String kind, String eventId) {
        List<DispatchRecordDto> rows = find(kind, w -> w.eq("supersedes_event_id", eventId));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 最後の有効な行だけを返す。訂正・取消で置き換わった行と取消行は出さない。
     * 訂正・取消の行は元の行と同じ契約・案件を持つため、契約か案件で絞れば前後の行がそろう。
     */
    private List<DispatchRecordDto> effectiveRows(String kind, Consumer<QueryWrapper<?>> filter) {
        List<DispatchRecordDto> all = find(kind, filter);
        Set<String> superseded = all.stream()
                .map(DispatchRecordDto::getSupersedesEventId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<DispatchRecordDto> effective = all.stream()
                .filter(row -> !EVENT_CANCELLED.equals(row.getEventType()))
                .filter(row -> !superseded.contains(row.getEventId()))
                .collect(Collectors.toCollection(ArrayList::new));
        if (KIND_COMPLAINTS.equals(kind)) {
            Set<String> resolvedCases = effective.stream()
                    .filter(row -> StringUtils.hasText(row.getResolution()))
                    .map(this::caseKey)
                    .collect(Collectors.toSet());
            effective.forEach(row -> row.setResolved(resolvedCases.contains(caseKey(row))));
        }
        return effective;
    }

    /** 案件IDの無い旧行は、その行だけで1つの案件とみなす。 */
    private String caseKey(DispatchRecordDto row) {
        return row.getCaseId() != null ? "case:" + row.getCaseId() : "event:" + row.getEventId();
    }

    private List<DispatchRecordDto> historyChain(String kind, DispatchRecordDto target) {
        DispatchRecordDto root = target;
        Set<String> seen = new HashSet<>();
        while (root.getSupersedesEventId() != null && seen.add(root.getEventId())) {
            DispatchRecordDto previous = findByEventId(kind, root.getSupersedesEventId());
            if (previous == null) {
                break;
            }
            root = previous;
        }
        List<DispatchRecordDto> chain = new ArrayList<>();
        DispatchRecordDto current = root;
        seen.clear();
        while (current != null && seen.add(current.getEventId())) {
            chain.add(current);
            current = successorOf(kind, current.getEventId());
        }
        return chain;
    }

    private void sortForList(List<DispatchRecordDto> rows) {
        rows.sort(Comparator
                .comparing((DispatchRecordDto row) -> KIND_COMPLAINTS.equals(row.getKind())
                        && !Boolean.TRUE.equals(row.getResolved()) ? 0 : 1)
                .thenComparing(DispatchRecordDto::getRecordDate,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(DispatchRecordDto::getOccurredAt,
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(DispatchRecordDto::getEventId, Comparator.reverseOrder()));
    }

    /** 権限に応じて本文を落とし、表示名を付ける。 */
    private List<DispatchRecordDto> present(List<DispatchRecordDto> rows) {
        if (!isFullView()) {
            return rows.stream().map(this::redact).toList();
        }
        enrichNames(rows);
        return rows;
    }

    private DispatchRecordDto presentOne(DispatchRecordDto row) {
        if (KIND_COMPLAINTS.equals(row.getKind()) && row.getResolved() == null) {
            // 追加・訂正の応答でも案件の処理済みかどうかを返す。
            boolean resolved = effectiveRows(KIND_COMPLAINTS, w -> {
                if (row.getCaseId() != null) {
                    w.eq("case_id", row.getCaseId());
                } else {
                    w.eq("event_id", row.getEventId());
                }
            }).stream()
                    .anyMatch(effective -> Boolean.TRUE.equals(effective.getResolved()));
            row.setResolved(resolved);
        }
        return present(new ArrayList<>(List.of(row))).get(0);
    }

    /** マネージャー向けは区分と日付だけ。本文・氏名・理由・操作者は含めない。 */
    private DispatchRecordDto redact(DispatchRecordDto row) {
        DispatchRecordDto dto = new DispatchRecordDto();
        dto.setKind(row.getKind());
        dto.setEventId(row.getEventId());
        dto.setEventType(row.getEventType());
        dto.setRecordDate(row.getRecordDate());
        dto.setComplaintType(row.getComplaintType());
        dto.setStage(row.getStage());
        dto.setReceivedAt(row.getReceivedAt());
        dto.setNotifiedAt(row.getNotifiedAt());
        dto.setProcessedOn(row.getProcessedOn());
        // 処理済みかどうかは本文ではないのでマネージャーにも返す（#1103。
        // 以前は落としていたため画面が常に「未処理」と出していた）。
        dto.setResolved(row.getResolved());
        dto.setStartedAt(row.getStartedAt());
        dto.setEndedAt(row.getEndedAt());
        dto.setMethod(row.getMethod());
        dto.setPaidFlag(row.getPaidFlag());
        dto.setFreeFlag(row.getFreeFlag());
        dto.setCategory(row.getCategory());
        dto.setAtHiringFlag(row.getAtHiringFlag());
        dto.setConsultingDate(row.getConsultingDate());
        dto.setRequestedOn(row.getRequestedOn());
        dto.setRecordKind(row.getRecordKind());
        dto.setMeasureType(row.getMeasureType());
        dto.setExpectedPeriodBand(row.getExpectedPeriodBand());
        dto.setHearingOn(row.getHearingOn());
        dto.setImplementedOn(row.getImplementedOn());
        return dto;
    }

    private void enrichNames(List<DispatchRecordDto> rows) {
        if (rows.isEmpty()) {
            return;
        }
        Set<Long> workerIds = rows.stream().map(DispatchRecordDto::getWorkerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> workerNames = workerIds.isEmpty() ? Map.of()
                : engineerMapper.selectByIdsForTenant(workerIds, tenantId()).stream()
                .collect(Collectors.toMap(Engineer::getId, Engineer::getFullName, (a, b) -> a));
        Map<Long, Contract> contracts = contractsById(rows);
        Set<Long> customerIds = contracts.values().stream().map(Contract::getCustomerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> customerNames = customerIds.isEmpty() ? Map.of()
                : customerMapper.selectBatchIds(customerIds).stream()
                .filter(customer -> tenantId().equals(customer.getTenantId()))
                .collect(Collectors.toMap(Customer::getId, Customer::getCompanyName, (a, b) -> a));
        Set<Long> actorIds = rows.stream().map(DispatchRecordDto::getActorUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> actorNames = actorIds.isEmpty() ? Map.of()
                : sysUserMapper.selectBatchIds(actorIds).stream()
                .collect(Collectors.toMap(SysUser::getId,
                        user -> StringUtils.hasText(user.getRealName()) ? user.getRealName() : user.getUsername(),
                        (a, b) -> a));
        for (DispatchRecordDto row : rows) {
            row.setWorkerName(workerNames.get(row.getWorkerId()));
            Contract contract = row.getContractId() == null ? null : contracts.get(row.getContractId());
            if (contract != null) {
                row.setContractNo(contract.getContractNo());
                row.setCustomerId(contract.getCustomerId());
                row.setCustomerName(customerNames.get(contract.getCustomerId()));
            }
            row.setActorName(actorNames.get(row.getActorUserId()));
        }
    }

    private Map<Long, Contract> contractsById(List<DispatchRecordDto> rows) {
        Set<Long> contractIds = rows.stream().map(DispatchRecordDto::getContractId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        if (contractIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Contract> result = new LinkedHashMap<>();
        for (Contract contract : contractMapper.selectBatchIds(contractIds)) {
            if (tenantId().equals(contract.getTenantId())) {
                result.put(contract.getId(), contract);
            }
        }
        return result;
    }

    // ---------------------------------------------------------------
    // 対象の解決・権限
    // ---------------------------------------------------------------

    private Contract requireContract(Long contractId) {
        if (contractId == null) {
            throw notFound();
        }
        Contract contract = contractMapper.selectByIdForTenant(contractId, tenantId());
        if (contract == null) {
            throw notFound();
        }
        dataScopeService.assertAllowedContract(contractId);
        return contract;
    }

    private Contract requireDispatchContract(Long contractId) {
        Contract contract = requireContract(contractId);
        if (!"派遣".equals(contract.getContractType())) {
            throw BusinessException.of(400, "dispatchRecord.error.notDispatch");
        }
        return contract;
    }

    private Engineer requireWorker(Long workerId) {
        if (workerId == null) {
            throw notFound();
        }
        Engineer worker = engineerMapper.selectByIdForTenant(workerId, tenantId());
        if (worker == null) {
            throw notFound();
        }
        dataScopeService.assertAllowedEngineer(workerId);
        return worker;
    }

    private Long resolveWorkerForContract(Contract contract, DispatchRecordSaveRequest request) {
        if (request.getWorkerId() != null && !Objects.equals(request.getWorkerId(), contract.getEngineerId())) {
            throw BusinessException.of(400, "dispatchRecord.error.workerMismatch");
        }
        Long workerId = contract.getEngineerId();
        requireWorker(workerId);
        return workerId;
    }

    private DispatchRecordDto requireTarget(String kind, String eventId) {
        DispatchRecordDto target = findByEventId(kind, eventId);
        if (target == null) {
            throw notFound();
        }
        return target;
    }

    private void assertTargetScope(DispatchRecordDto target) {
        if (target.getContractId() != null) {
            dataScopeService.assertAllowedContract(target.getContractId());
        }
        if (target.getWorkerId() != null) {
            dataScopeService.assertAllowedEngineer(target.getWorkerId());
        }
    }

    private DispatchRecordDto findByEventId(String kind, String eventId) {
        if (!StringUtils.hasText(eventId)) {
            return null;
        }
        String tenantId = tenantId();
        String id = eventId.trim();
        return switch (kind) {
            case KIND_COMPLAINTS -> {
                ComplianceComplaintHistory e = complaintMapper.selectOne(
                        new LambdaQueryWrapper<ComplianceComplaintHistory>()
                                .eq(ComplianceComplaintHistory::getTenantId, tenantId)
                                .eq(ComplianceComplaintHistory::getEventId, id));
                yield e == null ? null : toDto(e);
            }
            case KIND_TRAININGS -> {
                TrainingHistory e = trainingMapper.selectOne(new LambdaQueryWrapper<TrainingHistory>()
                        .eq(TrainingHistory::getTenantId, tenantId)
                        .eq(TrainingHistory::getEventId, id));
                yield e == null ? null : toDto(e);
            }
            case KIND_CONSULTINGS -> {
                CareerConsultingHistory e = consultingMapper.selectOne(
                        new LambdaQueryWrapper<CareerConsultingHistory>()
                                .eq(CareerConsultingHistory::getTenantId, tenantId)
                                .eq(CareerConsultingHistory::getEventId, id));
                yield e == null ? null : toDto(e);
            }
            default -> {
                EmploymentStabilityHistory e = stabilityMapper.selectOne(
                        new LambdaQueryWrapper<EmploymentStabilityHistory>()
                                .eq(EmploymentStabilityHistory::getTenantId, tenantId)
                                .eq(EmploymentStabilityHistory::getEventId, id));
                yield e == null ? null : toDto(e);
            }
        };
    }

    private void requireKind(String kind) {
        if (!KINDS.contains(kind)) {
            throw BusinessException.of(400, "dispatchRecord.error.kindInvalid");
        }
    }

    private boolean isFullView() {
        String role = SecurityUtils.currentRole();
        return StatusConstants.ROLE_ADMIN.equals(role) || StatusConstants.ROLE_HR.equals(role);
    }

    private void assertRead() {
        String role = SecurityUtils.currentRole();
        if (!isFullView() && !StatusConstants.ROLE_MANAGER.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private void assertWrite() {
        if (!isFullView()) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private BusinessException notFound() {
        return BusinessException.of(404, "error.scope.notFound");
    }

    private String tenantId() {
        return tenantResolver.currentTenantId();
    }

    // ---------------------------------------------------------------
    // entity <-> DTO / request
    // ---------------------------------------------------------------

    private DispatchRecordDto toDto(ComplianceComplaintHistory e) {
        DispatchRecordDto dto = baseDto(KIND_COMPLAINTS, e.getEventId(), e.getEventType(),
                e.getSupersedesEventId(), e.getCorrectionReason(), e.getActorUserId(), e.getOccurredAt(),
                e.getContractId(), e.getWorkerId());
        dto.setCaseId(e.getCaseId());
        dto.setStage(StringUtils.hasText(e.getAction()) || StringUtils.hasText(e.getResolution())
                ? "PROCESSING" : "RECEIVED");
        dto.setComplaintType(e.getComplaintType());
        dto.setReceivedAt(e.getReceivedAt());
        dto.setContent(e.getContent());
        dto.setAction(e.getAction());
        dto.setResolution(e.getResolution());
        dto.setNotifiedAt(e.getNotifiedAt());
        dto.setProcessedOn(e.getProcessedOn());
        // 一覧・履歴の代表日は、処理の行では処理日、受付の行では受けた日（#1102）。
        dto.setRecordDate(e.getProcessedOn() != null ? e.getProcessedOn() : e.getReceivedAt());
        return dto;
    }

    private DispatchRecordDto toDto(TrainingHistory e) {
        DispatchRecordDto dto = baseDto(KIND_TRAININGS, e.getEventId(), e.getEventType(),
                e.getSupersedesEventId(), e.getCorrectionReason(), e.getActorUserId(), e.getOccurredAt(),
                e.getContractId(), e.getWorkerId());
        dto.setContent(e.getContent());
        dto.setStartedAt(e.getStartedAt());
        dto.setEndedAt(e.getEndedAt());
        dto.setMethod(e.getMethod());
        dto.setPaidFlag(toBoolean(e.getPaidFlag()));
        dto.setFreeFlag(toBoolean(e.getFreeFlag()));
        dto.setCategory(e.getCategory());
        dto.setAtHiringFlag(toBoolean(e.getAtHiringFlag()));
        dto.setCourseId(e.getCourseId());
        dto.setMinutes(e.getMinutes());
        dto.setRecordDate(e.getStartedAt() != null ? e.getStartedAt().toLocalDate() : e.getTrainingDate());
        return dto;
    }

    private DispatchRecordDto toDto(CareerConsultingHistory e) {
        DispatchRecordDto dto = baseDto(KIND_CONSULTINGS, e.getEventId(), e.getEventType(),
                e.getSupersedesEventId(), e.getCorrectionReason(), e.getActorUserId(), e.getOccurredAt(),
                e.getContractId(), e.getWorkerId());
        dto.setConsultingDate(e.getConsultingDate());
        dto.setContent(e.getContent());
        dto.setRequestedOn(e.getRequestedOn());
        dto.setConsultantName(e.getConsultantName());
        dto.setMethod(e.getMethod());
        dto.setRecordDate(e.getConsultingDate());
        return dto;
    }

    private DispatchRecordDto toDto(EmploymentStabilityHistory e) {
        DispatchRecordDto dto = baseDto(KIND_STABILITY, e.getEventId(), e.getEventType(),
                e.getSupersedesEventId(), e.getCorrectionReason(), e.getActorUserId(), e.getOccurredAt(),
                e.getContractId(), e.getWorkerId());
        dto.setRecordKind(e.getRecordKind());
        dto.setHearingOn(e.getHearingOn());
        dto.setHearingContent(e.getHearingContent());
        dto.setMeasureType(e.getMeasureType());
        dto.setImplementedOn(e.getImplementedOn());
        dto.setClientAccepted(toBoolean(e.getClientAccepted()));
        dto.setExpectedPeriodBand(e.getExpectedPeriodBand());
        dto.setRequestAt(e.getRequestAt());
        dto.setRequestMethod(e.getRequestMethod());
        dto.setResponseAt(e.getResponseAt());
        dto.setResponseContent(e.getResponseContent());
        dto.setAction(e.getAction());
        dto.setOutcome(e.getOutcome());
        dto.setRecordDate(e.getImplementedOn() != null ? e.getImplementedOn()
                : e.getHearingOn() != null ? e.getHearingOn() : e.getRequestAt());
        return dto;
    }

    private DispatchRecordDto baseDto(String kind, String eventId, String eventType, String supersedesEventId,
                                      String correctionReason, Long actorUserId, LocalDateTime occurredAt,
                                      Long contractId, Long workerId) {
        DispatchRecordDto dto = new DispatchRecordDto();
        dto.setKind(kind);
        dto.setEventId(eventId);
        dto.setEventType(eventType);
        dto.setSupersedesEventId(supersedesEventId);
        dto.setCorrectionReason(correctionReason);
        dto.setActorUserId(actorUserId);
        dto.setOccurredAt(occurredAt);
        dto.setContractId(contractId);
        dto.setWorkerId(workerId);
        return dto;
    }

    private DispatchRecordSaveRequest requestOf(DispatchRecordDto dto) {
        DispatchRecordSaveRequest request = new DispatchRecordSaveRequest();
        request.setEventId(dto.getEventId());
        request.setContractId(dto.getContractId());
        request.setWorkerId(dto.getWorkerId());
        request.setCaseId(dto.getCaseId());
        request.setComplaintType(dto.getComplaintType());
        request.setReceivedAt(dto.getReceivedAt());
        request.setContent(dto.getContent());
        request.setAction(dto.getAction());
        request.setResolution(dto.getResolution());
        request.setNotifiedAt(dto.getNotifiedAt());
        request.setProcessedOn(dto.getProcessedOn());
        request.setStartedAt(dto.getStartedAt());
        request.setEndedAt(dto.getEndedAt());
        request.setMethod(dto.getMethod());
        request.setPaidFlag(dto.getPaidFlag());
        request.setFreeFlag(dto.getFreeFlag());
        request.setCategory(dto.getCategory());
        request.setAtHiringFlag(dto.getAtHiringFlag());
        request.setCourseId(dto.getCourseId());
        request.setMinutes(dto.getMinutes());
        request.setConsultingDate(dto.getConsultingDate());
        request.setRequestedOn(dto.getRequestedOn());
        request.setConsultantName(dto.getConsultantName());
        request.setRecordKind(dto.getRecordKind());
        request.setHearingOn(dto.getHearingOn());
        request.setHearingContent(dto.getHearingContent());
        request.setMeasureType(dto.getMeasureType());
        request.setImplementedOn(dto.getImplementedOn());
        request.setClientAccepted(dto.getClientAccepted());
        request.setExpectedPeriodBand(dto.getExpectedPeriodBand());
        request.setRequestAt(dto.getRequestAt());
        request.setRequestMethod(dto.getRequestMethod());
        request.setResponseAt(dto.getResponseAt());
        request.setResponseContent(dto.getResponseContent());
        request.setOutcome(dto.getOutcome());
        return request;
    }

    private DispatchRecordSaveRequest copyOf(DispatchRecordSaveRequest source) {
        DispatchRecordSaveRequest copy = new DispatchRecordSaveRequest();
        copy.setEventId(source.getEventId());
        copy.setContractId(source.getContractId());
        copy.setWorkerId(source.getWorkerId());
        copy.setCaseId(source.getCaseId());
        copy.setComplaintType(source.getComplaintType());
        copy.setReceivedAt(source.getReceivedAt());
        copy.setContent(source.getContent());
        copy.setAction(source.getAction());
        copy.setResolution(source.getResolution());
        copy.setNotifiedAt(source.getNotifiedAt());
        copy.setProcessedOn(source.getProcessedOn());
        copy.setStartedAt(source.getStartedAt());
        copy.setEndedAt(source.getEndedAt());
        copy.setMethod(source.getMethod());
        copy.setPaidFlag(source.getPaidFlag());
        copy.setFreeFlag(source.getFreeFlag());
        copy.setCategory(source.getCategory());
        copy.setAtHiringFlag(source.getAtHiringFlag());
        copy.setCourseId(source.getCourseId());
        copy.setMinutes(source.getMinutes());
        copy.setConsultingDate(source.getConsultingDate());
        copy.setRequestedOn(source.getRequestedOn());
        copy.setConsultantName(source.getConsultantName());
        copy.setRecordKind(source.getRecordKind());
        copy.setHearingOn(source.getHearingOn());
        copy.setHearingContent(source.getHearingContent());
        copy.setMeasureType(source.getMeasureType());
        copy.setImplementedOn(source.getImplementedOn());
        copy.setClientAccepted(source.getClientAccepted());
        copy.setExpectedPeriodBand(source.getExpectedPeriodBand());
        copy.setRequestAt(source.getRequestAt());
        copy.setRequestMethod(source.getRequestMethod());
        copy.setResponseAt(source.getResponseAt());
        copy.setResponseContent(source.getResponseContent());
        copy.setOutcome(source.getOutcome());
        copy.setReason(source.getReason());
        copy.setCorrectionReason(source.getCorrectionReason());
        return copy;
    }

    private String reasonOf(DispatchRecordSaveRequest request) {
        String reason = trimToNull(request.getReason());
        return reason != null ? reason : trimToNull(request.getCorrectionReason());
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private Integer toFlag(Boolean value) {
        return value == null ? null : value ? 1 : 0;
    }

    private Boolean toBoolean(Integer value) {
        return value == null ? null : value != 0;
    }
}
