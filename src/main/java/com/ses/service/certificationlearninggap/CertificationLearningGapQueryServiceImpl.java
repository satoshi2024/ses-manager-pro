package com.ses.service.certificationlearninggap;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.dto.certificationlearninggap.CertificationLearningGapCertificationDto;
import com.ses.dto.certificationlearninggap.CertificationLearningGapFilter;
import com.ses.dto.certificationlearninggap.CertificationLearningGapRow;
import com.ses.dto.certificationlearninggap.CertificationLearningGapTrainingDto;
import com.ses.dto.certificationlearninggap.CertificationEvidenceView;
import com.ses.dto.skillgap.SkillGapRequest;
import com.ses.dto.skillgap.SkillGapResult;
import com.ses.entity.Certification;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerCertification;
import com.ses.entity.LearningPlan;
import com.ses.entity.LifecycleCase;
import com.ses.entity.TrainingCourse;
import com.ses.entity.TrainingEnrollment;
import com.ses.mapper.CertificationMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.mapper.LearningPlanMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.TrainingCourseMapper;
import com.ses.mapper.TrainingEnrollmentMapper;
import com.ses.service.EngineerService;
import com.ses.service.SkillGapService;
import com.ses.service.certification.CertificationNumberCryptoService;
import com.ses.service.certification.CertificationLifecycleStateResolver;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.ResignedEngineerVisibility;
import com.ses.service.security.TenantOwnershipResolver;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A1の共通query。母集団を先に確定し、そのID集合からだけ資格・plan・gapを投影する。
 * detail/count/exportが別々のscope実装を持たないことが重要な境界である。
 */
@Service
public class CertificationLearningGapQueryServiceImpl implements CertificationLearningGapQueryService {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CertificationEvidenceRestrictedResolver restrictedEvidenceResolver;

    /** 資格番号の全桁表示の監査（#1150）。未配線では全桁を出さない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    /** 学習計画の承認可否判定（#1151）。未配線では承認ボタンを出さない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.approval.ApprovalViewService approvalViewService;

    private static final String PII_ACTION = "certification.pii.view";
    private static final String DEFAULT_LIFECYCLE = "ACTIVE";
    private static final String RESIGNED = "RESIGNED";
    private static final String ON_LEAVE = "ON_LEAVE";

    private final EngineerService engineerService;
    private final TenantOwnershipResolver tenantOwnershipResolver;
    private final DataScopeService dataScopeService;
    private final OrganizationScopeService organizationScopeService;
    private final AuthorizationService authorizationService;
    private final EngineerCertificationMapper certificationRecordMapper;
    private final CertificationMapper certificationMapper;
    private final LearningPlanMapper learningPlanMapper;
    private final TrainingEnrollmentMapper enrollmentMapper;
    private final TrainingCourseMapper courseMapper;
    private final LifecycleCaseMapper lifecycleCaseMapper;
    private final SkillGapService skillGapService;
    private final CertificationNumberCryptoService numberCryptoService;
    private final DocumentLinkMapper documentLinkMapper;
    private final DocumentVersionMapper documentVersionMapper;
    private final CertificationLifecycleStateResolver lifecycleStateResolver;
    private final java.time.Clock clock;

    public CertificationLearningGapQueryServiceImpl(EngineerService engineerService,
                                                    TenantOwnershipResolver tenantOwnershipResolver,
                                                    DataScopeService dataScopeService,
                                                    OrganizationScopeService organizationScopeService,
                                                    AuthorizationService authorizationService,
                                                    EngineerCertificationMapper certificationRecordMapper,
                                                    CertificationMapper certificationMapper, LearningPlanMapper learningPlanMapper,
                                                    TrainingEnrollmentMapper enrollmentMapper, TrainingCourseMapper courseMapper,
                                                    LifecycleCaseMapper lifecycleCaseMapper, SkillGapService skillGapService,
                                                    CertificationNumberCryptoService numberCryptoService,
                                                    DocumentLinkMapper documentLinkMapper, DocumentVersionMapper documentVersionMapper) {
        this(engineerService, tenantOwnershipResolver, dataScopeService, organizationScopeService, authorizationService, certificationRecordMapper,
                certificationMapper, learningPlanMapper, enrollmentMapper, courseMapper, lifecycleCaseMapper, skillGapService,
                numberCryptoService, documentLinkMapper, documentVersionMapper, new CertificationLifecycleStateResolver(),
                java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo")));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CertificationLearningGapQueryServiceImpl(EngineerService engineerService,
                                                    TenantOwnershipResolver tenantOwnershipResolver,
                                                    DataScopeService dataScopeService,
                                                    OrganizationScopeService organizationScopeService,
                                                    AuthorizationService authorizationService,
                                                    EngineerCertificationMapper certificationRecordMapper,
                                                    CertificationMapper certificationMapper, LearningPlanMapper learningPlanMapper,
                                                    TrainingEnrollmentMapper enrollmentMapper, TrainingCourseMapper courseMapper,
                                                    LifecycleCaseMapper lifecycleCaseMapper, SkillGapService skillGapService,
                                                    CertificationNumberCryptoService numberCryptoService,
                                                    DocumentLinkMapper documentLinkMapper, DocumentVersionMapper documentVersionMapper,
                                                    CertificationLifecycleStateResolver lifecycleStateResolver,
                                                    java.time.Clock clock) {
        this.engineerService = engineerService;
        this.tenantOwnershipResolver = tenantOwnershipResolver;
        this.dataScopeService = dataScopeService;
        this.organizationScopeService = organizationScopeService;
        this.authorizationService = authorizationService;
        this.certificationRecordMapper = certificationRecordMapper;
        this.certificationMapper = certificationMapper;
        this.learningPlanMapper = learningPlanMapper;
        this.enrollmentMapper = enrollmentMapper;
        this.courseMapper = courseMapper;
        this.lifecycleCaseMapper = lifecycleCaseMapper;
        this.skillGapService = skillGapService;
        this.numberCryptoService = numberCryptoService;
        this.documentLinkMapper = documentLinkMapper;
        this.documentVersionMapper = documentVersionMapper;
        this.lifecycleStateResolver = lifecycleStateResolver;
        this.clock = clock;
    }

    @Override
    public Page<CertificationLearningGapRow> page(CertificationLearningGapFilter filter, long current, long size,
                                                  Authentication authentication) {
        Page<CertificationLearningGapRow> page = PageUtils.safePage(current, size);
        List<CertificationLearningGapRow> all = rows(filter, authentication, true);
        int from = (int) Math.min((page.getCurrent() - 1) * page.getSize(), all.size());
        int to = (int) Math.min(from + page.getSize(), all.size());
        Page<CertificationLearningGapRow> result = new Page<>(page.getCurrent(), page.getSize(), all.size());
        result.setRecords(all.subList(from, to));
        return result;
    }

    @Override
    public long count(CertificationLearningGapFilter filter, Authentication authentication) {
        return rows(filter, authentication, false).size();
    }

    @Override
    public CertificationLearningGapRow detail(Long engineerId, CertificationLearningGapFilter filter,
                                              Authentication authentication) {
        if (engineerId == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        CertificationLearningGapFilter detailFilter = new CertificationLearningGapFilter(
                engineerId, filter == null ? null : filter.engineerName(),
                filter == null ? null : filter.engineerStatus(),
                filter == null ? null : filter.lifecycleState(),
                filter == null ? null : filter.certificationState(),
                filter == null ? null : filter.asOf(),
                filter == null ? null : filter.projectId(),
                filter == null ? null : filter.demandSource());
        return rows(detailFilter, authentication, true).stream().findFirst()
                .orElseThrow(() -> BusinessException.of(404, "error.scope.notFound"));
    }

    @Override
    public List<CertificationLearningGapRow> export(CertificationLearningGapFilter filter,
                                                    Authentication authentication) {
        // exportは同じ母集団を使うが、raw資格番号を常にomitする。
        return rows(filter, authentication, false);
    }

    @Override
    public Set<Long> visibleEngineerIds(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        LocalDate date = asOf == null ? LocalDate.now(clock) : asOf;
        Set<Long> dataIds = dataScopeService.isScoped() ? safeSet(dataScopeService.allowedEngineerIds()) : null;
        Set<Long> tenantIds = new java.util.HashSet<>(tenantOwnershipResolver.resolveEngineerIds(tenantId));
        if (organizationScopeService.hasFullAccess()) {
            if (dataIds != null) {
                tenantIds.retainAll(dataIds);
            }
            return Set.copyOf(tenantIds);
        }
        Set<Long> scoped = organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedEngineerIds(date), dataIds);
        if (scoped == null) {
            return Set.copyOf(tenantIds);
        }
        tenantIds.retainAll(scoped);
        return Set.copyOf(tenantIds);
    }

    private List<CertificationLearningGapRow> rows(CertificationLearningGapFilter rawFilter,
                                                   Authentication authentication, boolean includeFullNumber) {
        CertificationLearningGapFilter filter = normalize(rawFilter);
        Set<Long> allowedIds = visibleEngineerIds(filter.asOf());
        if (allowedIds.isEmpty()) {
            return List.of();
        }
        // DB wrapperだけに依存せず、detailのID直指定も同じpopulationでfail closedにする。
        if (filter.engineerId() != null && !allowedIds.contains(filter.engineerId())) {
            return List.of();
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        // 資格画面は退社者の記録も見せる経路（#697受入れ条件）。母集団で退社者を外すと
        // 「退職」絞り込みが常に0件になる（#766）。ただし見せてよいのは管理者・HRだけで、
        // 営業・マネージャーの範囲は広げない（組織/DataScopeのallowedIdsも従来どおり効く）。
        boolean includeResigned = ResignedEngineerVisibility.canViewResigned(authentication);
        List<Engineer> engineers = tenantOwnershipResolver.selectEngineers(
                tenantId, allowedIds, filter.engineerId(), filter.engineerName(), filter.engineerStatus(),
                includeResigned);
        if (engineers.isEmpty()) {
            return List.of();
        }
        Set<Long> engineerIds = engineers.stream().map(Engineer::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> lifecycleStates = lifecycleStates(engineerIds, filter.asOf());
        engineers = engineers.stream()
                .filter(e -> matchesLifecycle(lifecycleStates.getOrDefault(e.getId(), DEFAULT_LIFECYCLE), filter.lifecycleState()))
                .toList();
        if (engineers.isEmpty()) {
            return List.of();
        }

        List<Long> ids = engineers.stream().map(Engineer::getId).toList();
        Map<Long, List<EngineerCertification>> certifications = groupCertifications(ids);
        Map<Long, Certification> masters = certificationMasters(certifications.values().stream()
                .flatMap(List::stream).map(EngineerCertification::getCertificationId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<Long, List<LearningPlan>> plans = groupPlans(ids);
        Map<Long, List<TrainingEnrollment>> enrollments = groupEnrollments(ids);
        Set<Long> courseIds = enrollments.values().stream().flatMap(List::stream)
                .map(TrainingEnrollment::getCourseId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, TrainingCourse> courses = courseIds.isEmpty() ? Map.of() : courseMapper.selectList(new LambdaQueryWrapper<TrainingCourse>()
                        .eq(TrainingCourse::getTenantId, currentTenant())
                        .in(TrainingCourse::getId, courseIds)).stream()
                .collect(Collectors.toMap(TrainingCourse::getId, Function.identity(), (a, b) -> a));
        // 全桁そのものは応答に入れない（#1150）。ここでの真偽は「番号を表示」操作を出してよいかだけを表す。
        boolean canViewFullNumber = includeFullNumber && authorizationService.isAllowed(authentication, PII_ACTION);

        List<CertificationLearningGapRow> result = new ArrayList<>();
        for (Engineer engineer : engineers) {
            List<CertificationLearningGapCertificationDto> certRows = certifications.getOrDefault(engineer.getId(), List.of())
                    .stream()
                    .map(record -> certificationRow(record, masters.get(record.getCertificationId()), filter.asOf(), canViewFullNumber))
                    .filter(row -> matchesCertification(row.effectiveState(), filter.certificationState()))
                    .toList();
            if (StringUtils.hasText(filter.certificationState()) && certRows.isEmpty()) {
                continue;
            }
            List<CertificationLearningGapTrainingDto> trainingRows = trainingRows(
                    plans.getOrDefault(engineer.getId(), List.of()), enrollments.getOrDefault(engineer.getId(), List.of()), courses,
                    authentication);
            SkillGapResult gap = calculateGap(engineer.getId(), filter, authentication);
            result.add(new CertificationLearningGapRow(
                    engineer.getId(), engineer.getFullName(), engineer.getStatus(),
                    lifecycleStates.getOrDefault(engineer.getId(), DEFAULT_LIFECYCLE),
                    certRows, trainingRows,
                    gap == null ? null : gap.status(),
                    gap == null ? null : gap.unavailableReason(),
                    gap == null ? null : gap.snapshotId(),
                    gap == null || gap.items() == null ? List.of() : gap.items()));
        }
        return result;
    }

    private CertificationLearningGapFilter normalize(CertificationLearningGapFilter filter) {
        if (filter == null) {
            return new CertificationLearningGapFilter(null, null, null, null, null, LocalDate.now(clock), null,
                    SkillGapService.DemandSource.COMBINED);
        }
        LocalDate asOf = filter.asOf() == null ? LocalDate.now(clock) : filter.asOf();
        SkillGapService.DemandSource source = filter.demandSource() == null
                ? SkillGapService.DemandSource.COMBINED : filter.demandSource();
        return new CertificationLearningGapFilter(filter.engineerId(), filter.engineerName(), filter.engineerStatus(),
                filter.lifecycleState(), filter.certificationState(), asOf, filter.projectId(), source);
    }

    private SkillGapResult calculateGap(Long engineerId, CertificationLearningGapFilter filter,
                                        Authentication authentication) {
        if (filter.projectId() == null) {
            return null;
        }
        // SkillGapService自身がeffective eventだけを読み、SELF/MANAGER assessmentを読まない。
        return skillGapService.calculate(new SkillGapRequest(engineerId, filter.projectId(), filter.asOf(),
                filter.asOf(), filter.asOf(), filter.demandSource(), null));
    }

    private Map<Long, List<EngineerCertification>> groupCertifications(List<Long> ids) {
        return certificationRecordMapper.selectList(new LambdaQueryWrapper<EngineerCertification>()
                        .eq(EngineerCertification::getTenantId, currentTenant())
                        .in(EngineerCertification::getEngineerId, ids)
                        .orderByDesc(EngineerCertification::getAcquiredOn)
                        .orderByDesc(EngineerCertification::getId))
                .stream().collect(Collectors.groupingBy(EngineerCertification::getEngineerId, LinkedHashMap::new, Collectors.toList()));
    }

    private Map<Long, Certification> certificationMasters(Set<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        return certificationMapper.selectList(new LambdaQueryWrapper<Certification>()
                        .eq(Certification::getTenantId, currentTenant())
                        .in(Certification::getId, ids)).stream()
                .collect(Collectors.toMap(Certification::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, List<LearningPlan>> groupPlans(List<Long> ids) {
        return learningPlanMapper.selectList(new LambdaQueryWrapper<LearningPlan>()
                        .eq(LearningPlan::getTenantId, currentTenant())
                        .in(LearningPlan::getEngineerId, ids)
                        .orderByDesc(LearningPlan::getPlannedStartOn)
                        .orderByDesc(LearningPlan::getId))
                .stream().collect(Collectors.groupingBy(LearningPlan::getEngineerId, LinkedHashMap::new, Collectors.toList()));
    }

    private Map<Long, List<TrainingEnrollment>> groupEnrollments(List<Long> ids) {
        return enrollmentMapper.selectList(new LambdaQueryWrapper<TrainingEnrollment>()
                        .eq(TrainingEnrollment::getTenantId, currentTenant())
                        .in(TrainingEnrollment::getEngineerId, ids)
                        .orderByDesc(TrainingEnrollment::getId))
                .stream().collect(Collectors.groupingBy(TrainingEnrollment::getEngineerId, LinkedHashMap::new, Collectors.toList()));
    }

    private List<CertificationLearningGapTrainingDto> trainingRows(List<LearningPlan> plans,
                                                                    List<TrainingEnrollment> enrollments,
                                                                    Map<Long, TrainingCourse> courses,
                                                                    Authentication authentication) {
        Map<Long, List<TrainingEnrollment>> byPlan = enrollments.stream()
                .filter(e -> e.getPlanId() != null)
                .collect(Collectors.groupingBy(TrainingEnrollment::getPlanId, LinkedHashMap::new, Collectors.toList()));
        List<CertificationLearningGapTrainingDto> result = new ArrayList<>();
        for (LearningPlan plan : plans) {
            List<TrainingEnrollment> planEnrollments = byPlan.getOrDefault(plan.getId(), List.of());
            if (planEnrollments.isEmpty()) {
                result.add(new CertificationLearningGapTrainingDto(plan.getId(), plan.getTitle(), plan.getStatus(),
                        plan.getPlannedStartOn(), plan.getPlannedEndOn(), plan.getPlannedCostJpy(), null, null, null, null,
                        plan.getVersion(), canApprovePlan(plan, authentication)));
            } else {
                for (TrainingEnrollment enrollment : planEnrollments) {
                    TrainingCourse course = courses.get(enrollment.getCourseId());
                    result.add(new CertificationLearningGapTrainingDto(plan.getId(), plan.getTitle(), plan.getStatus(),
                            plan.getPlannedStartOn(), plan.getPlannedEndOn(), plan.getPlannedCostJpy(), enrollment.getId(),
                            enrollment.getStatus(), course == null ? null : course.getName(), enrollment.getCompletedOn(),
                            plan.getVersion(), canApprovePlan(plan, authentication)));
                }
            }
        }
        return List.copyOf(result);
    }

    private CertificationLearningGapCertificationDto certificationRow(EngineerCertification record,
                                                                       Certification master,
                                                                       LocalDate asOf,
                                                                       boolean canViewFullNumber) {
        String effectiveState = record.getRecordState();
        if ("ACTIVE".equals(record.getRecordState()) && record.getExpiresOn() != null
                && record.getExpiresOn().isBefore(asOf)) {
            effectiveState = "EXPIRED";
        }
        // 全桁はここでは復号しない（#1150）。末尾だけを出し、全桁は監査付きの明示操作
        // （revealCertificateNumber）でのみ返す。canViewFullNumberはその操作を出してよいかの真偽。
        return new CertificationLearningGapCertificationDto(record.getId(), record.getCertificationId(),
                master == null ? null : master.getDisplayName(), record.getAcquiredOn(), record.getExpiresOn(),
                record.getRecordState(), effectiveState, record.getCurrentFlag(), record.getCertificateNumberMasked(), null,
                canViewFullNumber && record.getCertificateNumberEncrypted() != null,
                record.getVersion(), evidenceViews(record));
    }

    private List<CertificationEvidenceView> evidenceViews(EngineerCertification record) {
        if (record == null || record.getId() == null) {
            return List.of();
        }
        if (restrictedEvidenceResolver != null) {
            return restrictedEvidenceResolver.listForDisplay(record.getId()).stream()
                    .map(resolved -> new CertificationEvidenceView(resolved.version().getDocumentId(),
                            resolved.version().getId(), resolved.version().getVersionNo(),
                            resolved.version().getOriginalName(), resolved.version().getSha256(),
                            resolved.version().getScanStatus())).toList();
        }
        // restricted resolverが配線されない経路はfail-closedとし、latest版を直接公開しない。
        return List.of();
    }

    private Map<Long, String> lifecycleStates(Set<Long> engineerIds, LocalDate asOf) {
        if (engineerIds.isEmpty()) return Map.of();
        List<LifecycleCase> cases = lifecycleCaseMapper.selectList(new LambdaQueryWrapper<LifecycleCase>()
                .eq(LifecycleCase::getTenantId, currentTenant())
                .in(LifecycleCase::getEngineerId, engineerIds)
                .in(LifecycleCase::getLifecycleType, "LEAVE", "REINSTATEMENT", "RESIGNATION")
                .ne(LifecycleCase::getStatus, "CANCELLED")
                .orderByDesc(LifecycleCase::getAnchorDate)
                .orderByDesc(LifecycleCase::getId));
        Map<Long, List<LifecycleCase>> byEngineer = cases.stream()
                .collect(Collectors.groupingBy(LifecycleCase::getEngineerId));
        Map<Long, String> result = new HashMap<>();
        for (Long engineerId : engineerIds) {
            result.put(engineerId, lifecycleStateResolver.resolve(byEngineer.getOrDefault(engineerId, List.of()), asOf).state());
        }
        return result;
    }

    private boolean matchesLifecycle(String actual, String requested) {
        return !StringUtils.hasText(requested) || requested.equals(actual);
    }

    private boolean matchesCertification(String actual, String requested) {
        return !StringUtils.hasText(requested) || requested.equals(actual);
    }

    private Set<Long> safeSet(Set<Long> ids) {
        return ids == null ? Set.of() : new HashSet<>(ids);
    }

    @Override
    public String revealCertificateNumber(Long engineerId, Long recordId, Authentication authentication) {
        if (!authorizationService.isAllowed(authentication, PII_ACTION)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        // 可視母集団は詳細と同じ判定を通す（scope外・退社者の扱いをここだけ広げない）。
        CertificationLearningGapRow row = detail(engineerId, null, authentication);
        boolean visibleRecord = row.certifications().stream()
                .anyMatch(c -> Objects.equals(c.id(), recordId));
        if (!visibleRecord) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        EngineerCertification record = certificationRecordMapper.selectOne(
                new LambdaQueryWrapper<EngineerCertification>()
                        .eq(EngineerCertification::getId, recordId)
                        .eq(EngineerCertification::getEngineerId, engineerId)
                        .eq(EngineerCertification::getTenantId, currentTenant()));
        if (record == null || record.getCertificateNumberEncrypted() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (auditLogService == null) {
            // だれが見たか残せない状態では全桁を出さない（#1150、fail-closed）。
            throw BusinessException.of(503, "error.certification.numberRevealUnavailable");
        }
        // 復号はメモリ内だけに留め、必須監査を残せた場合にだけ返す。番号そのものは監査へ書かない。
        String revealed = numberCryptoService.decrypt(record.getTenantId(), record.getId(),
                record.getCertificateNumberEncrypted(), record.getCertificateNumberKeyVersion(),
                record.getCertificateNumberCipherFormat());
        com.ses.entity.AuditLog entry = new com.ses.entity.AuditLog();
        String username = com.ses.common.util.SecurityUtils.currentUsername();
        entry.setUsername(username != null ? username
                : authentication == null ? null : authentication.getName());
        entry.setMethod("POST");
        entry.setUri("/api/certification-learning-gap/" + engineerId
                + "/certifications/" + recordId + "/reveal-number");
        entry.setStatus(200);
        entry.setApplicationCode("CERTIFICATION_NUMBER_REVEALED");
        entry.setSuccessFlag(true);
        entry.setReferenceType("ENGINEER_CERTIFICATION");
        entry.setReferenceId(recordId);
        entry.setActorType(com.ses.common.audit.ActorType.HUMAN.name());
        entry.setConfirmationSource(com.ses.common.audit.ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(viewerUserId(authentication));
        entry.setAfterState("engineerId=" + engineerId);
        auditLogService.recordDomainEventRequired(entry);
        return revealed;
    }

    /**
     * 閲覧者が今この学習計画を承認・却下できるか（#1151）。申請中かつ現在の段の承認者で、
     * 自己承認にならない場合だけ真。判定材料が欠ければ偽（ボタンを出さない）。
     */
    private boolean canApprovePlan(LearningPlan plan, Authentication authentication) {
        if (plan == null || !"SUBMITTED".equals(plan.getStatus())
                || plan.getApprovalRequestId() == null || approvalViewService == null) {
            return false;
        }
        Long viewerId = viewerUserId(authentication);
        if (viewerId == null || viewerId.equals(plan.getCreatedByUserId())) {
            return false;
        }
        return approvalViewService.canActOn(plan.getApprovalRequestId(), viewerId,
                viewerRole(authentication));
    }

    private Long viewerUserId(Authentication authentication) {
        Long fromContext = com.ses.common.util.SecurityUtils.currentUserId();
        if (fromContext != null) {
            return fromContext;
        }
        if (authentication == null || authentication.getName() == null) {
            return null;
        }
        try {
            return Long.parseLong(authentication.getName());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String viewerRole(Authentication authentication) {
        String fromContext = com.ses.common.util.SecurityUtils.currentRole();
        if (fromContext != null) {
            return fromContext;
        }
        if (authentication == null) {
            return null;
        }
        return authentication.getAuthorities().stream()
                .map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .filter(a -> a != null && a.startsWith("ROLE_"))
                .map(a -> a.substring("ROLE_".length()))
                .findFirst().orElse(null);
    }

    private String currentTenant() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }
}
