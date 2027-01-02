package com.ses.service.health;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.MessageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.health.HealthDtos;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.AuditLog;
import com.ses.entity.DoctorInterview;
import com.ses.entity.Document;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.HealthAccessLog;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemDef;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthCheckupReport;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthRetentionSetting;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.Notification;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckGroupViewer;
import com.ses.entity.StressCheckRound;
import com.ses.entity.StressCheckTarget;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.DoctorInterviewMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthAccessLogMapper;
import com.ses.mapper.HealthCheckupItemDefMapper;
import com.ses.mapper.HealthCheckupItemResultMapper;
import com.ses.mapper.HealthCheckupMapper;
import com.ses.mapper.HealthCheckupReportMapper;
import com.ses.mapper.HealthPolicyMapper;
import com.ses.mapper.HealthRetentionSettingMapper;
import com.ses.mapper.HealthWorkerMapper;
import com.ses.mapper.LaborWorkplaceMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.StressCheckGroupAnalysisMapper;
import com.ses.mapper.StressCheckGroupViewerMapper;
import com.ses.mapper.StressCheckRoundMapper;
import com.ses.mapper.StressCheckTargetMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.retention.hold.PrivacyHoldPath;
import com.ses.privacy.production.retention.hold.PrivacyHoldPathGuard;
import com.ses.service.DocumentService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.security.AuthorizationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 健康管理（#1260〜#1263 MR-07〜MR-10）。
 *
 * <p>健康情報は指名した人だけが見られる。管理者・HRも役割だけでは見られない
 * （{@code AuthorizationServiceImpl} が health の action を短絡許可せず、全体 baseline
 * {@code '*'} も許可根拠に数えない）。service でも毎回 action を確かめる（画面で隠すだけにしない）。
 * 通知・監査・log には結果も対象者の名前も入れない。</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class HealthServiceImpl {

    public static final String WORKER_VIEW = "health-worker.view";
    public static final String WORKER_EDIT = "health-worker.update";
    public static final String CHECKUP_VIEW = "health-check.view";
    public static final String CHECKUP_EDIT = "health-check.update";
    public static final String INTERVIEW_VIEW = "doctor-interview.view";
    public static final String INTERVIEW_EDIT = "doctor-interview.update";
    public static final String STRESS_VIEW = "stress-check.view";
    public static final String STRESS_EDIT = "stress-check.update";

    private static final Set<String> CHECKUP_TYPES =
            Set.of("HIRE", "PERIODIC", "SPECIFIC", "OVERSEAS_BEFORE", "OVERSEAS_AFTER");

    public static final Set<String> HEALTH_DOCUMENT_TYPES = Set.of(
            "HEALTH_POLICY", "HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT",
            "HEALTH_STRESS_GROUP", "HEALTH_STRESS_RULE");

    /** 差し替え時に保全等の理由で廃棄を見送った健康文書の追跡リンク種別（#1513）。 */
    static final String REPLACED_LINK_POLICY = "HEALTH_POLICY_REPLACED";
    static final String REPLACED_LINK_CHECKUP = "HEALTH_CHECKUP_REPLACED";
    static final String REPLACED_LINK_INTERVIEW = "HEALTH_DOCTOR_REPORT_REPLACED";
    static final String REPLACED_LINK_STRESS_RULE = "HEALTH_STRESS_RULE_REPLACED";
    static final String REPLACED_LINK_STRESS_GROUP = "HEALTH_STRESS_GROUP_REPLACED";
    static final Set<String> REPLACED_HEALTH_LINK_TYPES = Set.of(
            REPLACED_LINK_POLICY, REPLACED_LINK_CHECKUP, REPLACED_LINK_INTERVIEW,
            REPLACED_LINK_STRESS_RULE, REPLACED_LINK_STRESS_GROUP);
    private static final Set<String> PERSONAL_HEALTH_DOCUMENT_TYPES =
            Set.of("HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT");
    private static final List<String> DISPOSABLE_DOCUMENT_STATUSES =
            List.of("DRAFT", "CONFIRMED", "AMENDED");
    /** 印の無い孤児健康文書を拾う際の猶予（登録処理は別txのため、登録直後の文書を誤って拾わない）。 */
    private static final long UNREFERENCED_DOC_GRACE_MINUTES = 10L;

    /** 健診の状態の正規の語（画面の選択肢と同一）。これ以外は保存しない（#1438）。 */
    static final Set<String> CHECKUP_STATUSES = Set.of(
            "UNBOOKED", "BOOKED", "TAKEN", "RESULT_RECEIVED", "COMPLETED", "EXCLUDED");

    /** ストレスチェック実施回の状態の正規の語。これ以外は保存しない（#1438）。 */
    static final Set<String> STRESS_ROUND_STATUSES = Set.of("PLANNING", "IN_PROGRESS", "FINISHED");

    private final LaborWorkplaceMapper workplaceMapper;
    private final HealthWorkerMapper workerMapper;
    private final HealthPolicyMapper policyMapper;
    private final HealthRetentionSettingMapper retentionMapper;
    private final HealthAccessLogMapper accessLogMapper;
    private final HealthCheckupItemDefMapper itemDefMapper;
    private final HealthCheckupMapper checkupMapper;
    private final HealthCheckupItemResultMapper itemResultMapper;
    private final HealthCheckupReportMapper checkupReportMapper;
    private final DoctorInterviewMapper interviewMapper;
    private final DocumentMapper documentMapper;
    private final StressCheckRoundMapper roundMapper;
    private final StressCheckTargetMapper targetMapper;
    private final StressCheckGroupAnalysisMapper groupAnalysisMapper;
    private final StressCheckGroupViewerMapper groupViewerMapper;
    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;
    private final EngineerAccountLinkMapper accountLinkMapper;
    private final AttendanceMonthMapper attendanceMonthMapper;
    private final UserPermissionGroupMapper userPermissionGroupMapper;
    private final AuditLogMapper auditLogMapper;
    private final AuthorizationService authorizationService;
    private final NotificationService notificationService;
    private final NotificationMapper notificationMapper;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;
    private final ObjectProvider<DocumentService> documentServiceProvider;
    private final ObjectProvider<SystemConfigService> systemConfigProvider;
    private final ObjectProvider<PrivacyHoldPathGuard> privacyHoldGuardProvider;

    /** 休職中の印（#1511）。要員一覧・提案と同じ判定を使う。手動構築の試験では未配線でもよい。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.lifecycle.EngineerOnLeaveResolver engineerOnLeaveResolver;

    /** 差し替え前文書の追跡リンク読取（#1513）。既存単体テスト互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.DocumentLinkMapper documentLinkMapper;

    // ------------------------------------------------------------------
    // 共通
    // ------------------------------------------------------------------

    public String tenantId() {
        String tenant = SecurityUtils.currentTenantId();
        if (StringUtils.hasText(tenant)) {
            return tenant;
        }
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    public boolean allowed(String action) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && authorizationService.isAllowed(auth, action);
    }

    public void require(String action) {
        if (!allowed(action)) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    private void requireAny(String... actions) {
        for (String action : actions) {
            if (allowed(action)) {
                return;
            }
        }
        throw BusinessException.of(403, "error.accessDenied");
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static BusinessException notFound() {
        return BusinessException.of(404, "error.scope.notFound");
    }

    private void audit(String code, String referenceType, Long referenceId) {
        AuditLog entry = new AuditLog();
        entry.setUsername(SecurityUtils.currentUsername());
        entry.setMethod("SECURITY");
        entry.setUri("/api/health");
        entry.setStatus(200);
        entry.setApplicationCode(code);
        entry.setSuccessFlag(true);
        entry.setReferenceType(referenceType);
        entry.setReferenceId(referenceId);
        com.ses.common.audit.ActorAttribution actor =
                com.ses.common.audit.ExecutionActorContext.resolve();
        entry.setActorType(actor.actorType().name());
        entry.setConfirmationSource(actor.confirmationSource().name());
        entry.setHumanUserId(actor.humanUserId());
        entry.setCreatedAt(LocalDateTime.now(clock));
        if (auditLogMapper.insert(entry) != 1) {
            throw BusinessException.of(500, "error.health.auditFailed");
        }
    }

    /** 見た記録。値は残さない。本人は自分の分を見られる。 */
    public void logAccess(Long workerId, String category, String actionKind) {
        HealthAccessLog logRow = new HealthAccessLog();
        logRow.setTenantId(tenantId());
        logRow.setActorUserId(SecurityUtils.currentUserId());
        SysUser actor = SecurityUtils.currentUserId() == null ? null
                : sysUserMapper.selectById(SecurityUtils.currentUserId());
        logRow.setActorName(actor != null && StringUtils.hasText(actor.getRealName())
                ? actor.getRealName() : SecurityUtils.currentUsername());
        logRow.setWorkerId(workerId);
        logRow.setCategory(category);
        logRow.setActionKind(actionKind);
        accessLogMapper.insert(logRow);
    }

    /** 通知は「健康管理のお知らせがあります」だけ。種類・結果・名前を入れない（#1260）。 */
    public void notifyGeneric(Long userId, String dedupeKey, String linkUrl) {
        if (userId == null) {
            return;
        }
        // 題名も文言key形式で保存し、表示時に閲覧者の言語で解決する（#1493）。
        String title = com.ses.service.notification.NotificationMessageText.keyForm("health.notification.title");
        notificationService.publishToUser(userId, "HEALTH_NOTICE", title,
                "[\"health.notification.body\"]", linkUrl, dedupeKey, "health-worker");
    }

    public List<Long> groupMemberIds(String groupKey) {
        List<Long> ids = userPermissionGroupMapper.selectActiveUserIdsByGroupKey(tenantId(), groupKey);
        return ids == null ? List.of() : ids;
    }

    /** JOIN 起票時（#1261）。担当者だけへ内容なしで知らせ、雇入時健診の手配を促す。 */
    public void notifyJoinHealthCheckup(Long engineerId) {
        notifyOfficers("health:join:" + engineerId);
    }

    public void notifyOfficers(String dedupeKey) {
        for (Long userId : groupMemberIds("health-officer")) {
            notifyGeneric(userId, dedupeKey + ":" + userId, NotificationLinks.HEALTH);
        }
    }

    private String config(String key, String fallback) {
        SystemConfigService service = systemConfigProvider.getIfAvailable();
        if (service == null) {
            return fallback;
        }
        try {
            String value = service.getString(key, fallback);
            return StringUtils.hasText(value) ? value.trim() : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private int configInt(String key, int fallback) {
        try {
            return Integer.parseInt(config(key, String.valueOf(fallback)));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    // ------------------------------------------------------------------
    // #1260 土台: 事業場・規程・保存期間
    // ------------------------------------------------------------------

    public HealthDtos.FoundationView foundation() {
        requireAny(WORKER_VIEW, STRESS_VIEW);
        List<LaborWorkplace> workplaces = workplaceMapper.selectList(new LambdaQueryWrapper<LaborWorkplace>()
                .eq(LaborWorkplace::getTenantId, tenantId()).orderByAsc(LaborWorkplace::getId));
        List<HealthDtos.WorkplaceView> views = workplaces.stream().map(workplace -> {
            long count = workerMapper.selectCount(new LambdaQueryWrapper<HealthWorker>()
                    .eq(HealthWorker::getTenantId, tenantId())
                    .eq(HealthWorker::getWorkplaceId, workplace.getId()));
            boolean fifty = workplace.getConfirmedHeadcount() != null
                    && workplace.getConfirmedHeadcount() >= 50;
            return new HealthDtos.WorkplaceView(workplace, count, fifty);
        }).toList();
        return new HealthDtos.FoundationView(views,
                policyMapper.selectList(new LambdaQueryWrapper<HealthPolicy>()
                        .eq(HealthPolicy::getTenantId, tenantId()).orderByDesc(HealthPolicy::getId)),
                retentionMapper.selectList(new LambdaQueryWrapper<HealthRetentionSetting>()
                        .eq(HealthRetentionSetting::getTenantId, tenantId())
                        .orderByAsc(HealthRetentionSetting::getRecordKind)),
                effectivePolicy() != null);
    }

    @Transactional(rollbackFor = Exception.class)
    public LaborWorkplace saveWorkplace(LaborWorkplace input) {
        require(WORKER_EDIT);
        if (input == null || !StringUtils.hasText(input.getName())) {
            throw BusinessException.of(400, "error.health.workplaceNameRequired");
        }
        // 列の長さを超える入力はDBで500になる前に項目名つき400で断る（#1437）。
        requireFieldMaxLength("health.field.name", input.getName(), 200);
        requireFieldMaxLength("health.field.address", input.getAddress(), 500);
        requireFieldMaxLength("health.field.industry", input.getIndustry(), 200);
        requireFieldMaxLength("health.field.physician", input.getIndustrialPhysicianName(), 200);
        requireFieldMaxLength("health.field.physicianAffiliation", input.getIndustrialPhysicianAffiliation(), 300);
        requireFieldMaxLength("health.field.referral", input.getReferralName(), 300);
        requireFieldMaxLength("health.field.status", input.getStatus(), 20);
        if (input.getValidFrom() != null && input.getValidTo() != null
                && input.getValidFrom().isAfter(input.getValidTo())) {
            throw BusinessException.of(400, "error.health.invalidPeriod");
        }
        input.setTenantId(tenantId());
        if (input.getId() == null) {
            if (input.getStatus() == null) {
                input.setStatus("ACTIVE");
            }
            workplaceMapper.insert(input);
        } else {
            LaborWorkplace existing = requireWorkplace(input.getId());
            if (input.getStatus() == null) {
                input.setStatus(existing.getStatus());
            }
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            if (workplaceMapper.updateById(input) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        audit("HEALTH_WORKPLACE_SAVED", "LABOR_WORKPLACE", input.getId());
        return input;
    }

    public LaborWorkplace requireWorkplace(Long id) {
        LaborWorkplace workplace = id == null ? null : workplaceMapper.selectOne(
                new LambdaQueryWrapper<LaborWorkplace>().eq(LaborWorkplace::getId, id)
                        .eq(LaborWorkplace::getTenantId, tenantId()));
        if (workplace == null) {
            throw notFound();
        }
        return workplace;
    }

    /** 有効な取扱規程（知らせた日があり、適用期間内）。無い間は結果の登録を止める。 */
    public HealthPolicy effectivePolicy() {
        LocalDate today = today();
        return policyMapper.selectList(new LambdaQueryWrapper<HealthPolicy>()
                        .eq(HealthPolicy::getTenantId, tenantId())
                        .eq(HealthPolicy::getStatus, "ACTIVE")
                        .isNotNull(HealthPolicy::getNotifiedOn)
                        .orderByDesc(HealthPolicy::getDecidedOn))
                .stream()
                .filter(policy -> policy.getEffectiveFrom() == null || !today.isBefore(policy.getEffectiveFrom()))
                .filter(policy -> policy.getEffectiveTo() == null || !today.isAfter(policy.getEffectiveTo()))
                .findFirst().orElse(null);
    }

    public void requireEffectivePolicy() {
        if (effectivePolicy() == null) {
            throw BusinessException.of(400, "error.health.policyRequired");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public HealthPolicy savePolicy(HealthPolicy input, MultipartFile file) {
        require(WORKER_EDIT);
        if (input == null || !StringUtils.hasText(input.getVersionLabel()) || input.getDecidedOn() == null) {
            throw BusinessException.of(400, "error.health.policyInvalid");
        }
        input.setTenantId(tenantId());
        // 文書番号は画面から受け取らない（高4）。アップロード時だけサーバーが入れる。
        input.setDocumentId(null);
        if (file != null && !file.isEmpty()) {
            input.setDocumentId(registerHealthDocument("HEALTH_POLICY", file, null));
        }
        if (input.getId() == null) {
            if (input.getStatus() == null) {
                input.setStatus("ACTIVE");
            }
            policyMapper.insert(input);
        } else {
            HealthPolicy existing = policyMapper.selectOne(new LambdaQueryWrapper<HealthPolicy>()
                    .eq(HealthPolicy::getId, input.getId()).eq(HealthPolicy::getTenantId, tenantId()));
            if (existing == null) {
                throw notFound();
            }
            if (input.getDocumentId() == null) {
                input.setDocumentId(existing.getDocumentId());
            }
            if (input.getStatus() == null) {
                input.setStatus(existing.getStatus());
            }
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            if (policyMapper.updateById(input) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            disposeReplacedHealthDocument(existing.getDocumentId(), input.getDocumentId(),
                    "HEALTH_POLICY", input.getId());
        }
        audit("HEALTH_POLICY_SAVED", "HEALTH_POLICY", input.getId());
        return input;
    }

    @Transactional(rollbackFor = Exception.class)
    public HealthRetentionSetting saveRetention(HealthRetentionSetting input) {
        require(WORKER_EDIT);
        if (input == null || input.getRetentionYears() == null
                || input.getRetentionYears() < 1 || input.getRetentionYears() > 50
                || !Set.of("CHECKUP", "DOCTOR_INTERVIEW", "STRESS_CHECK", "ACCESS_LOG")
                        .contains(input.getRecordKind())) {
            throw BusinessException.of(400, "error.health.retentionInvalid");
        }
        HealthRetentionSetting existing = retentionMapper.selectOne(
                new LambdaQueryWrapper<HealthRetentionSetting>()
                        .eq(HealthRetentionSetting::getTenantId, tenantId())
                        .eq(HealthRetentionSetting::getRecordKind, input.getRecordKind()));
        if (existing == null) {
            input.setTenantId(tenantId());
            try {
                retentionMapper.insert(input);
            } catch (DuplicateKeyException e) {
                throw BusinessException.withCause(409, "error.common.optimisticLock", e);
            }
            audit("HEALTH_RETENTION_SAVED", "HEALTH_RETENTION", input.getId());
            return input;
        }
        // 同時保存で前の人の値を黙って上書きしないよう、開いた時の版を必ず照合する（#1495）。
        if (input.getVersion() == null || !input.getVersion().equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        existing.setVersion(input.getVersion());
        existing.setRetentionYears(input.getRetentionYears());
        if (retentionMapper.updateById(existing) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        audit("HEALTH_RETENTION_SAVED", "HEALTH_RETENTION", existing.getId());
        return existing;
    }

    public int retentionYears(String kind) {
        HealthRetentionSetting setting = retentionMapper.selectOne(
                new LambdaQueryWrapper<HealthRetentionSetting>()
                        .eq(HealthRetentionSetting::getTenantId, tenantId())
                        .eq(HealthRetentionSetting::getRecordKind, kind));
        return setting == null || setting.getRetentionYears() == null ? 5 : setting.getRetentionYears();
    }

    // ------------------------------------------------------------------
    // #1260 対象者
    // ------------------------------------------------------------------

    public HealthDtos.WorkerView workerView(HealthWorker worker) {
        return workerView(worker, engineerFor(worker), isOnLeave(worker, onLeaveEngineerIds(List.of(worker))));
    }

    /**
     * 対象者のうち休職中の要員の番号（#1511）。人数が増えても1回で読む。
     * 担当者に気付かせるための印で、対象・対象外の判定には使わない。
     */
    private Set<Long> onLeaveEngineerIds(java.util.Collection<HealthWorker> workers) {
        if (engineerOnLeaveResolver == null) {
            return Set.of();
        }
        return engineerOnLeaveResolver.onLeaveEngineerIds(tenantId(),
                workers.stream().map(HealthWorker::getEngineerId).filter(Objects::nonNull).toList());
    }

    private static boolean isOnLeave(HealthWorker worker, Set<Long> onLeaveEngineerIds) {
        return worker.getEngineerId() != null && onLeaveEngineerIds.contains(worker.getEngineerId());
    }

    private HealthDtos.WorkerView workerView(HealthWorker worker, Engineer engineer, boolean onLeave) {
        LocalDate today = today();
        // 健康台帳の退職日が空でも、要員側で退社済みなら対象判定に反映する（#1500）。
        HealthWorker target = effectiveWorker(worker, engineer);
        HealthRules.Eligibility checkup = HealthRules.withOverride(
                HealthRules.eligibility(target, false, today), worker.getOverrideCheckup());
        HealthRules.Eligibility stress = HealthRules.withOverride(
                HealthRules.eligibility(target, false, today), worker.getOverrideStress());
        HealthRules.Eligibility specific = HealthRules.withOverride(
                HealthRules.eligibility(target, true, today), worker.getOverrideSpecific());
        return new HealthDtos.WorkerView(worker,
                checkup.eligible() ? "ELIGIBLE" : "INELIGIBLE", checkup.reason(), checkup.recommended(),
                stress.eligible() ? "ELIGIBLE" : "INELIGIBLE", stress.reason(), stress.recommended(),
                specific.eligible() ? "ELIGIBLE" : "INELIGIBLE", specific.reason(), onLeave);
    }

    private Engineer engineerFor(HealthWorker worker) {
        if (worker == null || worker.getEngineerId() == null) {
            return null;
        }
        return engineerMapper.selectByIdForTenant(worker.getEngineerId(), tenantId());
    }

    private Map<Long, Engineer> engineersById(List<HealthWorker> workers) {
        Set<Long> engineerIds = workers.stream()
                .map(HealthWorker::getEngineerId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (engineerIds.isEmpty()) {
            return java.util.Collections.emptyMap();
        }
        Map<Long, Engineer> result = new java.util.HashMap<>();
        engineerMapper.selectBatchIds(engineerIds).stream()
                .filter(e -> e.getTenantId() == null || tenantId().equals(e.getTenantId()))
                .forEach(e -> result.putIfAbsent(e.getId(), e));
        return result;
    }

    private LocalDate effectiveRetirementDate(HealthWorker worker, Engineer engineer) {
        if (worker == null) {
            return null;
        }
        if (worker.getRetirementDate() != null) {
            return worker.getRetirementDate();
        }
        return engineer == null ? null : engineer.getResignedAt();
    }

    private HealthWorker effectiveWorker(HealthWorker worker, Engineer engineer) {
        if (worker == null || worker.getRetirementDate() != null || engineer == null
                || engineer.getResignedAt() == null) {
            return worker;
        }
        HealthWorker copy = new HealthWorker();
        org.springframework.beans.BeanUtils.copyProperties(worker, copy);
        copy.setRetirementDate(engineer.getResignedAt());
        return copy;
    }

    public List<HealthDtos.WorkerView> workers(Long workplaceId) {
        requireAny(WORKER_VIEW, STRESS_VIEW);
        LambdaQueryWrapper<HealthWorker> query = new LambdaQueryWrapper<HealthWorker>()
                .eq(HealthWorker::getTenantId, tenantId())
                .eq(workplaceId != null, HealthWorker::getWorkplaceId, workplaceId)
                .orderByAsc(HealthWorker::getId);
        List<HealthWorker> rows = workerMapper.selectList(query);
        Map<Long, Engineer> engineers = engineersById(rows);
        Set<Long> onLeave = onLeaveEngineerIds(rows);
        return rows.stream().map(w -> workerView(w,
                w.getEngineerId() == null ? null : engineers.get(w.getEngineerId()),
                isOnLeave(w, onLeave))).toList();
    }

    public HealthWorker requireWorker(Long id) {
        HealthWorker worker = id == null ? null : workerMapper.selectOne(
                new LambdaQueryWrapper<HealthWorker>().eq(HealthWorker::getId, id)
                        .eq(HealthWorker::getTenantId, tenantId()));
        if (worker == null) {
            throw notFound();
        }
        return worker;
    }

    public HealthDtos.WorkerView workerDetail(Long id) {
        requireAny(WORKER_VIEW, STRESS_VIEW);
        HealthWorker worker = requireWorker(id);
        logAccess(worker.getId(), "WORKER", "VIEW");
        return workerView(worker);
    }

    /**
     * 対象者の登録。要員は要員情報から写し、BPは入れない。社内利用者は指名担当だけが入れる。
     * 同じ人が要員と利用者の両方にいるときは1人にまとめる。
     */
    @Transactional(rollbackFor = Exception.class)
    public HealthWorker saveWorker(HealthWorker input) {
        require(WORKER_EDIT);
        if (input == null) {
            throw BusinessException.of(400, "error.health.workerInvalid");
        }
        boolean hasOverride = StringUtils.hasText(input.getOverrideCheckup())
                || StringUtils.hasText(input.getOverrideStress())
                || StringUtils.hasText(input.getOverrideSpecific());
        if (hasOverride && !StringUtils.hasText(input.getOverrideReason())) {
            throw BusinessException.of(400, "error.health.overrideReasonRequired");
        }
        // #1437再試験: 対象者の文字列列も列長で項目名つき400で断る
        // （display_name VARCHAR(200)・override_* VARCHAR(20)・override_reason VARCHAR(1000)）。
        // 氏名は要員・利用者から写す場合も同じ上限で確かめるため、写しの後に検証する。
        requireFieldMaxLength("health.override.Checkup", input.getOverrideCheckup(), 20);
        requireFieldMaxLength("health.override.Stress", input.getOverrideStress(), 20);
        requireFieldMaxLength("health.override.Specific", input.getOverrideSpecific(), 20);
        requireFieldMaxLength("health.override.reason", input.getOverrideReason(), 1000);
        input.setTenantId(tenantId());
        if (input.getEngineerId() != null) {
            Engineer engineer = engineerMapper.selectByIdForTenant(input.getEngineerId(), tenantId());
            if (engineer == null) {
                throw notFound();
            }
            if ("BP".equals(engineer.getEmploymentType())) {
                throw BusinessException.of(400, "error.health.bpNotEligible");
            }
            input.setWorkerType("ENGINEER");
            if (!StringUtils.hasText(input.getDisplayName())) {
                input.setDisplayName(engineer.getFullName());
            }
            if (input.getBirthDate() == null) {
                input.setBirthDate(engineer.getBirthDate());
            }
            if (input.getRetirementDate() == null) {
                input.setRetirementDate(engineer.getResignedAt());
            }
            // 要員に紐付く利用者がいれば同じ人としてまとめる。
            EngineerAccountLink link = accountLinkMapper.selectOne(
                    new LambdaQueryWrapper<EngineerAccountLink>()
                            .eq(EngineerAccountLink::getTenantId, tenantId())
                            .eq(EngineerAccountLink::getEngineerId, engineer.getId()));
            if (link != null) {
                input.setUserId(link.getSysUserId());
            }
        } else if (input.getUserId() != null) {
            SysUser user = sysUserMapper.selectById(input.getUserId());
            if (user == null || !tenantId().equals(user.getTenantId())) {
                throw notFound();
            }
            input.setWorkerType("USER");
            if (!StringUtils.hasText(input.getDisplayName())) {
                input.setDisplayName(StringUtils.hasText(user.getRealName()) ? user.getRealName() : user.getUsername());
            }
            EngineerAccountLink link = accountLinkMapper.selectOne(
                    new LambdaQueryWrapper<EngineerAccountLink>()
                            .eq(EngineerAccountLink::getTenantId, tenantId())
                            .eq(EngineerAccountLink::getSysUserId, user.getId()));
            if (link != null) {
                Engineer engineer = engineerMapper.selectByIdForTenant(link.getEngineerId(), tenantId());
                if (engineer != null && "BP".equals(engineer.getEmploymentType())) {
                    throw BusinessException.of(400, "error.health.bpNotEligible");
                }
                input.setEngineerId(link.getEngineerId());
                input.setWorkerType("ENGINEER");
                if (input.getBirthDate() == null && engineer != null) {
                    input.setBirthDate(engineer.getBirthDate());
                }
            }
        } else {
            throw BusinessException.of(400, "error.health.workerInvalid");
        }
        if (!StringUtils.hasText(input.getDisplayName())) {
            throw BusinessException.of(400, "error.health.workerInvalid");
        }
        requireFieldMaxLength("health.field.workerName", input.getDisplayName(), 200);
        if (input.getWorkplaceId() != null) {
            requireWorkplace(input.getWorkplaceId());
        }
        // 同じ人の二重登録を止める（更新時は自分を除く）。
        HealthWorker duplicate = findDuplicate(input);
        if (duplicate != null && !duplicate.getId().equals(input.getId())) {
            throw BusinessException.of(409, "error.health.workerDuplicate");
        }
        if (input.getId() == null) {
            try {
                workerMapper.insert(input);
            } catch (DuplicateKeyException e) {
                // 同時送信で事前確認をすり抜けても500にしない（#1498）。
                throw BusinessException.withCause(409, "error.health.workerDuplicate", e);
            }
        } else {
            HealthWorker existing = requireWorker(input.getId());
            // 要員と利用者の紐付けはサーバーが解決する派生値。解決できなかった
            // ことを理由に既存の紐付けを消さない（null清空の対象外）。
            if (input.getUserId() == null && input.getEngineerId() != null
                    && input.getEngineerId().equals(existing.getEngineerId())) {
                input.setUserId(existing.getUserId());
            }
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            int updated;
            try {
                updated = workerMapper.updateById(input);
            } catch (DuplicateKeyException e) {
                throw BusinessException.withCause(409, "error.health.workerDuplicate", e);
            }
            if (updated != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        audit("HEALTH_WORKER_SAVED", "HEALTH_WORKER", input.getId());
        return input;
    }

    private HealthWorker findDuplicate(HealthWorker input) {
        if (input.getEngineerId() != null) {
            HealthWorker found = workerMapper.selectOne(new LambdaQueryWrapper<HealthWorker>()
                    .eq(HealthWorker::getTenantId, tenantId())
                    .eq(HealthWorker::getEngineerId, input.getEngineerId()));
            if (found != null) {
                return found;
            }
        }
        if (input.getUserId() != null) {
            return workerMapper.selectOne(new LambdaQueryWrapper<HealthWorker>()
                    .eq(HealthWorker::getTenantId, tenantId())
                    .eq(HealthWorker::getUserId, input.getUserId()));
        }
        return null;
    }

    /** 本人の対象者行（要員・社内利用者のどちらでも）。無ければ null。 */
    public HealthWorker ownWorker() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            return null;
        }
        HealthWorker worker = workerMapper.selectOne(new LambdaQueryWrapper<HealthWorker>()
                .eq(HealthWorker::getTenantId, tenantId()).eq(HealthWorker::getUserId, userId));
        if (worker != null) {
            return worker;
        }
        EngineerAccountLink link = accountLinkMapper.selectOne(
                new LambdaQueryWrapper<EngineerAccountLink>()
                        .eq(EngineerAccountLink::getTenantId, tenantId())
                        .eq(EngineerAccountLink::getSysUserId, userId));
        if (link == null) {
            return null;
        }
        return workerMapper.selectOne(new LambdaQueryWrapper<HealthWorker>()
                .eq(HealthWorker::getTenantId, tenantId())
                .eq(HealthWorker::getEngineerId, link.getEngineerId()));
    }

    // ------------------------------------------------------------------
    // 文書（健康の文書は台帳の一覧・検索・CSVに出さない。開くのは健康APIだけ）
    // ------------------------------------------------------------------

    public Long registerHealthDocument(String documentType, MultipartFile file, Long engineerId) {
        // 健康の文書種別以外（SKILL_SHEET等）をこの経路で登録させない。呼出元は固定値だが入口でも断る。
        if (documentType == null || !HEALTH_DOCUMENT_TYPES.contains(documentType)) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            throw BusinessException.of(500, "error.health.documentUnavailable");
        }
        // 個人票・報告書はPDFだけ（#1379）。拡張子・MIMEではなく中身（%PDF-と%%EOF）で確かめ、
        // 空ファイルも「保存しました」にせず断る。
        byte[] content;
        try {
            content = file == null ? null : file.getBytes();
        } catch (IOException e) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        String originalName = file == null ? null : file.getOriginalFilename();
        if (content == null || content.length == 0
                || originalName == null || !originalName.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")
                || !com.ses.common.enums.FileKind.isEvidenceContentAllowed("pdf", content)) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        String direction = documentType.equals("HEALTH_POLICY") || documentType.equals("HEALTH_STRESS_RULE")
                ? "INTERNAL" : "INCOMING";
        DocumentRegisterRequest.DocumentRegisterRequestBuilder requestBuilder = DocumentRegisterRequest.builder()
                .documentType(documentType)
                .title(documentType)
                .sourceType("RECEIVED")
                .direction(direction)
                .counterpartyType("INTERNAL")
                .transactionDate(today())
                .businessKey("HEALTH:" + documentType + ":" + java.util.UUID.randomUUID())
                .versionDiscriminator("v1")
                .originalName(originalName)
                .contentType("application/pdf");
        // 要員の個人票・面接指導報告書は ENGINEER link も付け、法的保全（SUBJECT hold）の
        // 導出と文書台帳側チェックの両方から対象者へ到達できるようにする（#1483）。
        if (engineerId != null
                && Set.of("HEALTH_CHECKUP_RECORD", "HEALTH_DOCTOR_REPORT").contains(documentType)) {
            requestBuilder.targetType("ENGINEER").targetId(engineerId);
        }
        DocumentRegisterRequest request = requestBuilder.build();
        try (InputStream in = new java.io.ByteArrayInputStream(content)) {
            return documentService.registerReceived(request, in).getId();
        } catch (IOException e) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
    }

    /**
     * 健康文書を開く。呼出側で対象・権限を確かめてから呼ぶ。閲覧記録を残す。
     * 開く前に、文書の種類が区分と合うことと、その文書を指す対象行が
     * （対象者が分かる区分では）その対象者のものであることを確かめる。
     * 画面から文書番号を差し込まれた行が残っていても、他人の健診文書や
     * 種類の違う文書は開けない（高4）。合わなければ存在を漏らさず404。
     */
    public InputStream openHealthDocument(Long documentId, Long workerId, String category) {
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null || documentId == null) {
            throw notFound();
        }
        String expectedType = switch (category == null ? "" : category) {
            case "CHECKUP" -> "HEALTH_CHECKUP_RECORD";
            case "DOCTOR_INTERVIEW" -> "HEALTH_DOCTOR_REPORT";
            case "GROUP_ANALYSIS" -> "HEALTH_STRESS_GROUP";
            case "POLICY" -> "HEALTH_POLICY";
            case "STRESS_RULE" -> "HEALTH_STRESS_RULE";
            default -> null;
        };
        if (expectedType == null) {
            throw notFound();
        }
        Document document = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId())
                .eq(Document::getDocumentType, expectedType));
        if (document == null || !referencedByExpectedObject(documentId, workerId, category)) {
            throw notFound();
        }
        logAccess(workerId, category, "DOWNLOAD");
        return documentService.download(documentId, null);
    }

    /**
     * 本人が提出して、まだ採用していない個人票。担当者が中身を確かめてから採用するための入口。
     * その健診の提出文書であり、他の対象者の行から指されていないことを確かめ、閲覧記録を残す。
     */
    public InputStream openSubmittedCheckupDocument(Long checkupId) {
        require(CHECKUP_VIEW);
        HealthCheckup checkup = requireCheckup(checkupId);
        Long documentId = checkup.getSubmittedDocumentId();
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null || documentId == null) {
            throw notFound();
        }
        Document document = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, documentId)
                .eq(Document::getTenantId, tenantId())
                .eq(Document::getDocumentType, "HEALTH_CHECKUP_RECORD"));
        boolean sharedWithOthers = checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                        .eq(HealthCheckup::getTenantId, tenantId())
                        .and(w -> w.eq(HealthCheckup::getSubmittedDocumentId, documentId)
                                .or().eq(HealthCheckup::getDocumentId, documentId)))
                .stream().anyMatch(row -> !checkup.getWorkerId().equals(row.getWorkerId()));
        if (document == null || sharedWithOthers) {
            throw notFound();
        }
        logAccess(checkup.getWorkerId(), "CHECKUP", "DOWNLOAD");
        return documentService.download(documentId, null);
    }

    /** 健康情報の取扱い方針の文書を開く。 */
    public InputStream openPolicyDocument(Long policyId) {
        require(WORKER_VIEW);
        HealthPolicy policy = policyMapper.selectOne(new LambdaQueryWrapper<HealthPolicy>()
                .eq(HealthPolicy::getId, policyId).eq(HealthPolicy::getTenantId, tenantId()));
        if (policy == null || policy.getDocumentId() == null) {
            throw notFound();
        }
        return openHealthDocument(policy.getDocumentId(), null, "POLICY");
    }

    /** ストレスチェックの実施規程を開く。 */
    public InputStream openStressRuleDocument(Long roundId) {
        require(STRESS_VIEW);
        StressCheckRound round = requireRound(roundId);
        if (round.getRuleDocumentId() == null) {
            throw notFound();
        }
        return openHealthDocument(round.getRuleDocumentId(), null, "STRESS_RULE");
    }

    /**
     * 実施の回を作るための事業場の選択肢。stress-check の権限だけの担当者にも出すため、
     * 名前だけを返し、health-worker の情報（産業医・人数など）は渡さない。
     */
    public List<HealthDtos.Option> stressWorkplaces() {
        require(STRESS_VIEW);
        return workplaceMapper.selectList(new LambdaQueryWrapper<LaborWorkplace>()
                        .eq(LaborWorkplace::getTenantId, tenantId()).orderByAsc(LaborWorkplace::getId))
                .stream().map(w -> new HealthDtos.Option(w.getId(), w.getName())).toList();
    }

    /** 実施の事務の担当者の選択肢（stress-check-operator に指名した人）。 */
    public List<HealthDtos.Option> stressOperators() {
        require(STRESS_VIEW);
        List<Long> ids = groupMemberIds("stress-check-operator");
        return userOptions(ids.isEmpty() ? List.of() : sysUserMapper.selectBatchIds(ids));
    }

    /** 就業の制限を伝えられるマネージャー。 */
    public List<HealthDtos.Option> restrictionManagers() {
        require(CHECKUP_EDIT);
        return userOptions(sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId()).eq(SysUser::getRole, "マネージャー").eq(SysUser::getStatus, 1)
                .orderByAsc(SysUser::getId)));
    }

    private List<HealthDtos.Option> userOptions(List<SysUser> users) {
        return users.stream()
                .filter(u -> tenantId().equals(u.getTenantId()))
                .map(u -> new HealthDtos.Option(u.getId(),
                        StringUtils.hasText(u.getRealName()) ? u.getRealName() : u.getUsername()))
                .toList();
    }

    /** 文書を指す対象行があり、別の対象者の行からも指されていないか。 */
    private boolean referencedByExpectedObject(Long documentId, Long workerId, String category) {
        switch (category) {
            case "CHECKUP" -> {
                List<HealthCheckup> rows = checkupMapper.selectList(
                        new LambdaQueryWrapper<HealthCheckup>()
                                .eq(HealthCheckup::getTenantId, tenantId())
                                .eq(HealthCheckup::getDocumentId, documentId));
                return !rows.isEmpty() && rows.stream()
                        .allMatch(r -> workerId == null || workerId.equals(r.getWorkerId()));
            }
            case "DOCTOR_INTERVIEW" -> {
                List<DoctorInterview> rows = interviewMapper.selectList(
                        new LambdaQueryWrapper<DoctorInterview>()
                                .eq(DoctorInterview::getTenantId, tenantId())
                                .eq(DoctorInterview::getDocumentId, documentId));
                return !rows.isEmpty() && rows.stream()
                        .allMatch(r -> workerId == null || workerId.equals(r.getWorkerId()));
            }
            case "GROUP_ANALYSIS" -> {
                return groupAnalysisMapper.selectCount(
                        new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                                .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                                .eq(StressCheckGroupAnalysis::getDocumentId, documentId)) > 0;
            }
            case "POLICY" -> {
                return policyMapper.selectCount(new LambdaQueryWrapper<HealthPolicy>()
                        .eq(HealthPolicy::getTenantId, tenantId())
                        .eq(HealthPolicy::getDocumentId, documentId)) > 0;
            }
            case "STRESS_RULE" -> {
                return roundMapper.selectCount(new LambdaQueryWrapper<StressCheckRound>()
                        .eq(StressCheckRound::getTenantId, tenantId())
                        .eq(StressCheckRound::getRuleDocumentId, documentId)) > 0;
            }
            default -> {
                return false;
            }
        }
    }

    // ------------------------------------------------------------------
    // #1261 健康診断
    // ------------------------------------------------------------------

    public List<HealthCheckupItemDef> itemDefs(LocalDate date) {
        return itemDefMapper.selectList(new LambdaQueryWrapper<HealthCheckupItemDef>()
                        .eq(HealthCheckupItemDef::getTenantId, tenantId())
                        .orderByAsc(HealthCheckupItemDef::getSortOrder))
                .stream().filter(item -> HealthRules.itemValidOn(item, date)).toList();
    }

    /** 受診日で切り替わる項目定義（#1357）。画面が受診日の変更に追随するために使う。 */
    public List<HealthCheckupItemDef> itemDefsForDate(LocalDate date) {
        require(CHECKUP_VIEW);
        return itemDefs(date == null ? today() : date);
    }

    private HealthDtos.CheckupView checkupView(HealthCheckup checkup, boolean withItems) {
        HealthWorker worker = workerMapper.selectById(checkup.getWorkerId());
        List<HealthCheckupItemResult> items = withItems
                ? itemResultMapper.selectList(new LambdaQueryWrapper<HealthCheckupItemResult>()
                        .eq(HealthCheckupItemResult::getTenantId, tenantId())
                        .eq(HealthCheckupItemResult::getCheckupId, checkup.getId()))
                : List.of();
        LocalDate base = checkup.getTakenDate() != null ? checkup.getTakenDate() : today();
        return new HealthDtos.CheckupView(checkup, worker == null ? null : worker.getDisplayName(),
                items, withItems ? itemDefs(base) : List.of());
    }

    public HealthDtos.CheckupListView checkups(Long workplaceId, Integer fiscalYear, String status) {
        return checkups(workplaceId, fiscalYear, status, null);
    }

    public HealthDtos.CheckupListView checkups(Long workplaceId, Integer fiscalYear, String status,
                                               String checkupType) {
        require(CHECKUP_VIEW);
        LambdaQueryWrapper<HealthCheckup> query = new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId())
                .eq(workplaceId != null, HealthCheckup::getWorkplaceId, workplaceId)
                .eq(fiscalYear != null, HealthCheckup::getFiscalYear, fiscalYear)
                .eq(StringUtils.hasText(status), HealthCheckup::getStatus, status)
                .eq(StringUtils.hasText(checkupType), HealthCheckup::getCheckupType, checkupType)
                .orderByAsc(HealthCheckup::getDueDate).orderByAsc(HealthCheckup::getId);
        List<HealthCheckup> rows = checkupMapper.selectList(query);
        LocalDate today = today();
        HealthDtos.CheckupSummary summary = new HealthDtos.CheckupSummary(
                rows.stream().filter(r -> "UNBOOKED".equals(r.getStatus())).count(),
                rows.stream().filter(r -> r.getDueDate() != null && r.getDueDate().isBefore(today)
                        && !Set.of("COMPLETED", "EXCLUDED").contains(r.getStatus())).count(),
                rows.stream().filter(r -> "TAKEN".equals(r.getStatus())).count(),
                rows.stream().filter(r -> Integer.valueOf(1).equals(r.getFindingFlag())
                        && r.getOpinionDate() == null
                        && !Set.of("COMPLETED", "EXCLUDED").contains(r.getStatus())).count());
        // 一覧で1件ごとにDBを読まない: 対象者の表示名をまとめて読む
        java.util.Set<Long> workerIds = rows.stream().map(HealthCheckup::getWorkerId)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        Map<Long, String> workerNames = new java.util.HashMap<>();
        if (!workerIds.isEmpty()) {
            workerMapper.selectBatchIds(workerIds)
                    .forEach(w -> workerNames.put(w.getId(), w.getDisplayName()));
        }
        return new HealthDtos.CheckupListView(summary,
                rows.stream().map(r -> new HealthDtos.CheckupView(r,
                        workerNames.get(r.getWorkerId()), List.of(), List.of())).toList());
    }

    public HealthCheckup requireCheckup(Long id) {
        HealthCheckup checkup = id == null ? null : checkupMapper.selectOne(
                new LambdaQueryWrapper<HealthCheckup>().eq(HealthCheckup::getId, id)
                        .eq(HealthCheckup::getTenantId, tenantId()));
        if (checkup == null) {
            throw notFound();
        }
        return checkup;
    }

    public HealthDtos.CheckupView checkupDetail(Long id) {
        require(CHECKUP_VIEW);
        HealthCheckup checkup = requireCheckup(id);
        logAccess(checkup.getWorkerId(), "CHECKUP", "VIEW");
        return checkupView(checkup, true);
    }

    /** 年度の予定を作る前に、対象者と対象外を見せる。 */
    public HealthDtos.PlanPreview checkupPlanPreview(Long workplaceId, String checkupType) {
        return checkupPlanPreview(workplaceId, checkupType, null);
    }

    public HealthDtos.PlanPreview checkupPlanPreview(Long workplaceId, String checkupType,
                                                     Integer fiscalYear) {
        require(CHECKUP_VIEW);
        String type = checkupType == null ? "PERIODIC" : checkupType;
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        List<HealthDtos.WorkerView> targets = new ArrayList<>();
        List<HealthDtos.WorkerView> excluded = new ArrayList<>();
        List<HealthDtos.WorkerView> allWorkers = workers(workplaceId);
        Map<Long, Engineer> engineers = engineersById(
                allWorkers.stream().map(HealthDtos.WorkerView::worker).toList());
        for (HealthDtos.WorkerView view : allWorkers) {
            boolean eligible = switch (type) {
                case "SPECIFIC" -> "ELIGIBLE".equals(view.specificEligibility());
                // 雇入れ時は新しく入った人だけ（#1355）。対象年度（4月〜翌3月）に入社した人と、
                // 年度開始の直前3か月に入社してまだ手配できていない人を対象にし、
                // 何年も前に入社した人に期限超過の予定を作らない。入社日不明も対象にしない。
                case "HIRE" -> hireCheckupEligible(
                        effectiveWorker(view.worker(),
                                view.worker().getEngineerId() == null ? null
                                        : engineers.get(view.worker().getEngineerId())), year);
                default -> "ELIGIBLE".equals(view.checkupEligibility());
            };
            (eligible ? targets : excluded).add(view);
        }
        // 既に計画がある人を画面で分かるようにする（#1344）。
        // 雇入れ時は年度をまたいでも同じ入社日の計画は1件だけなので、他年度の計画も印に出す（#1468）。
        List<HealthCheckup> plannedRows = checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId())
                .eq(HealthCheckup::getCheckupType, type)
                .eq(!"HIRE".equals(type), HealthCheckup::getFiscalYear, year));
        List<Long> alreadyPlanned;
        if ("HIRE".equals(type)) {
            Map<Long, LocalDate> hireDates = new LinkedHashMap<>();
            targets.forEach(v -> hireDates.put(v.worker().getId(), v.worker().getHireDate()));
            excluded.forEach(v -> hireDates.put(v.worker().getId(), v.worker().getHireDate()));
            alreadyPlanned = plannedRows.stream()
                    .filter(r -> r.getFiscalYear() != null && r.getFiscalYear() == year
                            || r.getDueDate() != null
                                    && r.getDueDate().equals(hireDates.get(r.getWorkerId())))
                    .map(HealthCheckup::getWorkerId).distinct().toList();
        } else {
            alreadyPlanned = plannedRows.stream().map(HealthCheckup::getWorkerId).distinct().toList();
        }
        return new HealthDtos.PlanPreview(targets, excluded, alreadyPlanned);
    }

    private boolean hireCheckupEligible(HealthWorker worker, int fiscalYear) {
        if (worker.getRetirementDate() != null || worker.getHireDate() == null) {
            return false;
        }
        LocalDate from = LocalDate.of(fiscalYear, 4, 1).minusMonths(3);
        LocalDate to = LocalDate.of(fiscalYear + 1, 3, 31);
        return !worker.getHireDate().isBefore(from) && !worker.getHireDate().isAfter(to);
    }

    /**
     * 年度と事業場で予定を作る。2回押しても増えない（対象者×種類×年度で一意）。
     * 特定業務は6か月以内ごとに必要なので、年度内に2回まで作る
     * （1回目が受診済みのときだけ2回目を作る）。
     * 期限は前の受診日（導入前の日も使う）から1年（特定業務は6か月）。
     */
    @Transactional(rollbackFor = Exception.class)
    public int createCheckupPlan(Long workplaceId, Integer fiscalYear, String checkupType) {
        require(CHECKUP_EDIT);
        String type = StringUtils.hasText(checkupType) ? checkupType : "PERIODIC";
        // 知らない種類（長い文字を含む）は予定の行を作らず400で断る（#1437）。
        requireCheckupTypeAndYear(type, fiscalYear);
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        int created = 0;
        for (HealthDtos.WorkerView view : checkupPlanPreview(workplaceId, type, year).targets()) {
            HealthWorker worker = view.worker();
            // 雇入れ時は年度をまたいでも同じ入社日で2件作らない（#1468）。
            // 1〜3月入社は前年度と翌年度の両方で対象になるため、他年度の行も見る。
            List<HealthCheckup> existingRows = checkupMapper.selectList(
                    new LambdaQueryWrapper<HealthCheckup>()
                            .eq(HealthCheckup::getTenantId, tenantId())
                            .eq(HealthCheckup::getWorkerId, worker.getId())
                            .eq(HealthCheckup::getCheckupType, type)
                            .eq(!"HIRE".equals(type), HealthCheckup::getFiscalYear, year))
                    .stream()
                    .filter(r -> !"HIRE".equals(type)
                            || (r.getFiscalYear() != null && r.getFiscalYear() == year)
                            || (r.getDueDate() != null && r.getDueDate().equals(worker.getHireDate())))
                    .toList();
            if ("SPECIFIC".equals(type)) {
                // 年2回まで。未受診の予定が残っている間は次の予定を作らない。
                if (existingRows.size() >= 2 || existingRows.stream()
                        .anyMatch(r -> r.getTakenDate() == null
                                && !"EXCLUDED".equals(r.getStatus()))) {
                    continue;
                }
            } else if (!existingRows.isEmpty()) {
                continue;
            }
            HealthCheckup checkup = new HealthCheckup();
            checkup.setTenantId(tenantId());
            checkup.setWorkerId(worker.getId());
            checkup.setWorkplaceId(worker.getWorkplaceId());
            checkup.setCheckupType(type);
            checkup.setFiscalYear(year);
            checkup.setStatus("UNBOOKED");
            LocalDate last = lastTakenDate(worker, type);
            if ("HIRE".equals(type)) {
                checkup.setDueDate(worker.getHireDate());
            } else if (last == null) {
                checkup.setDueUnknownFlag(1);
            } else {
                checkup.setDueDate(HealthRules.dueDate(last, "SPECIFIC".equals(type)));
            }
            checkupMapper.insert(checkup);
            created++;
        }
        audit("HEALTH_CHECKUP_PLAN_CREATED", "HEALTH_CHECKUP", null);
        return created;
    }

    private LocalDate lastTakenDate(HealthWorker worker, String type) {
        HealthCheckup last = checkupMapper.selectOne(new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId())
                .eq(HealthCheckup::getWorkerId, worker.getId())
                .isNotNull(HealthCheckup::getTakenDate)
                .orderByDesc(HealthCheckup::getTakenDate).last("LIMIT 1"));
        LocalDate date = last == null ? null : last.getTakenDate();
        if (worker.getPriorCheckupDate() != null
                && (date == null || worker.getPriorCheckupDate().isAfter(date))) {
            date = worker.getPriorCheckupDate();
        }
        return date;
    }

    /** 特定業務の印を付けた人の、移るときの健診候補。 */
    public List<HealthDtos.WorkerView> specificWorkCandidates() {
        require(CHECKUP_VIEW);
        return workers(null).stream()
                .filter(view -> Integer.valueOf(1).equals(view.worker().getSpecificWorkFlag()))
                .filter(view -> checkupMapper.selectCount(new LambdaQueryWrapper<HealthCheckup>()
                        .eq(HealthCheckup::getTenantId, tenantId())
                        .eq(HealthCheckup::getWorkerId, view.worker().getId())
                        .eq(HealthCheckup::getCheckupType, "SPECIFIC")
                        .ge(view.worker().getSpecificWorkSince() != null,
                                HealthCheckup::getCreatedAt,
                                view.worker().getSpecificWorkSince() == null ? null
                                        : view.worker().getSpecificWorkSince().atStartOfDay())) == 0)
                .toList();
    }

    /**
     * 健診の更新。結果（所見・意見・項目）の登録は有効な取扱規程が無いと止める。
     * 予定と受けたかどうかは規程が無くても登録できる。
     */
    @Transactional(rollbackFor = Exception.class)
    public HealthCheckup saveCheckup(HealthCheckup input, List<HealthCheckupItemResult> items,
                                     MultipartFile file) {
        require(CHECKUP_EDIT);
        if (input == null || input.getWorkerId() == null) {
            throw BusinessException.of(400, "error.health.checkupInvalid");
        }
        // 長さ検証を先に行う（#1437）。列長を超える状態は項目名つき400で断り、
        // 列長以内の決まりに無い語だけを下の状態検証で断る（整合時の順序）。
        validateCheckupLengths(input, items);
        requireCheckupTypeAndYear(input.getCheckupType(), input.getFiscalYear());
        if (input.getId() == null && (input.getCheckupType() == null || input.getFiscalYear() == null)) {
            throw BusinessException.of(400, "error.health.checkupInvalid");
        }
        // 状態は正規の語だけを受け付ける（#1438）。決まりに無い語（DONE等）を
        // そのまま保存すると、集計・期限の判定から漏れた記録になる。
        if (input.getStatus() != null && !CHECKUP_STATUSES.contains(input.getStatus())) {
            throw BusinessException.of(400, "error.health.checkupStatusInvalid");
        }
        // 対象者は後から変えられない（#1438）。付け替えると、別の人の
        // 「自分の健康」に他人の健診・個人票が出る。既存行はここで読み、
        // 後段の更新でも同じ行を使う。
        HealthCheckup existingCheckup = input.getId() == null ? null : requireCheckup(input.getId());
        if (existingCheckup != null && !existingCheckup.getWorkerId().equals(input.getWorkerId())) {
            throw BusinessException.of(400, "error.health.workerImmutable");
        }
        HealthWorker worker = requireWorker(input.getWorkerId());
        // 個人票の登録で空ファイルを選んだら、黙って保存せず断る（#1379）。
        if (file != null && file.isEmpty()) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        // 文書番号は画面から受け取らない（高4）。アップロード時だけサーバーが入れ、
        // 更新時は既存行の値を引き継ぐ。本人提出の番号・状態も画面からは変えられない。
        input.setDocumentId(null);
        input.setSubmittedDocumentId(null);
        input.setSubmittedStatus(null);
        // 状態が空の項目は未入力として落とす。全項目を最初からDONEで送る画面の
        // 作りだと、予定の保存まで結果登録とみなされて規程gateに当たる（中2）。
        List<HealthCheckupItemResult> enteredItems = items == null ? null
                : items.stream()
                        .filter(item -> item != null && StringUtils.hasText(item.getResultStatus()))
                        .toList();
        boolean hasResult = input.getFindingFlag() != null || StringUtils.hasText(input.getDoctorOpinion())
                || (enteredItems != null && !enteredItems.isEmpty()) || file != null && !file.isEmpty();
        if (hasResult) {
            requireEffectivePolicy();
        }
        if ("EXCLUDED".equals(input.getStatus()) && !StringUtils.hasText(input.getExcludedReason())) {
            throw BusinessException.of(400, "error.health.excludedReasonRequired");
        }
        // 雇入れ時: 3か月以内の結果で代えた場合だけ済みにできる。
        if ("HIRE".equals(input.getCheckupType()) && input.getSubstituteDate() != null) {
            LocalDate base = worker.getHireDate() == null ? today() : worker.getHireDate();
            if (input.getSubstituteDate().isBefore(base.minusMonths(3))
                    || input.getSubstituteDate().isAfter(base)) {
                throw BusinessException.of(400, "error.health.substituteTooOld");
            }
            if (input.getTakenDate() == null) {
                input.setTakenDate(input.getSubstituteDate());
            }
        }
        if (enteredItems != null) {
            validateCheckupItems(input, worker, enteredItems);
        }
        // 項目は「送られた一覧が全部」の意味にする（#1362）。未入力に戻した項目は
        // 一覧から外れるので、保存時に既存行を消す。items が null のときだけ既存を残す。
        // 完了判定は、画面の上の所見だけでなく項目ごとの所見も見る（#1361b）。
        List<HealthCheckupItemResult> effectiveItems = enteredItems != null ? enteredItems
                : input.getId() == null ? List.of()
                : itemResultMapper.selectList(new LambdaQueryWrapper<HealthCheckupItemResult>()
                        .eq(HealthCheckupItemResult::getTenantId, tenantId())
                        .eq(HealthCheckupItemResult::getCheckupId, input.getId()));
        if (effectiveItems.stream().anyMatch(item -> Integer.valueOf(1).equals(item.getFindingFlag()))) {
            // 項目に所見ありがあるのに全体が空・なしだと、意見待ちから漏れる。安全側に倒す。
            input.setFindingFlag(1);
        }
        input.setTenantId(tenantId());
        if (input.getWorkplaceId() == null) {
            input.setWorkplaceId(worker.getWorkplaceId());
        }
        if (input.getStatus() == null) {
            input.setStatus(input.getTakenDate() != null ? "TAKEN" : "UNBOOKED");
        }
        // 意見期限は受診日から毎回計算し直す（#1360）。画面が読んだ古い値を送り返しても残らない。
        if (Integer.valueOf(1).equals(input.getFindingFlag()) && input.getTakenDate() != null) {
            input.setOpinionDueDate(HealthRules.opinionDueDate(input.getTakenDate()));
        } else {
            // 所見なし、または受診日が無いときは古い期限を残さない。
            input.setOpinionDueDate(null);
        }
        validateCheckupCompletion(input);
        if (file != null && !file.isEmpty()) {
            input.setDocumentId(registerHealthDocument("HEALTH_CHECKUP_RECORD", file, worker.getEngineerId()));
        }
        if (input.getId() == null) {
            checkupMapper.insert(input);
        } else {
            HealthCheckup existing = existingCheckup;
            if (input.getDocumentId() == null) {
                input.setDocumentId(existing.getDocumentId());
            }
            if (input.getSubmittedDocumentId() == null) {
                input.setSubmittedDocumentId(existing.getSubmittedDocumentId());
                input.setSubmittedStatus(existing.getSubmittedStatus());
            }
            // 就業制限の文は共有操作でだけ変える。版を持たない保存で古い文に
            // 戻したり消したりできないよう、既存値を引き継ぐ（#1366）。
            if (input.getVersion() == null) {
                input.setRestrictionNote(existing.getRestrictionNote());
            }
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            if (checkupMapper.updateById(input) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            disposeReplacedHealthDocument(existing.getDocumentId(), input.getDocumentId(),
                    "HEALTH_CHECKUP_RECORD", input.getId());
        }
        if (enteredItems != null) {
            for (HealthCheckupItemResult item : enteredItems) {
                item.setTenantId(tenantId());
                item.setCheckupId(input.getId());
                HealthCheckupItemResult existing = itemResultMapper.selectOne(
                        new LambdaQueryWrapper<HealthCheckupItemResult>()
                                .eq(HealthCheckupItemResult::getTenantId, tenantId())
                                .eq(HealthCheckupItemResult::getCheckupId, input.getId())
                                .eq(HealthCheckupItemResult::getItemCode, item.getItemCode()));
                if (existing == null) {
                    // 未入力に戻して論理削除した行が残っていると、一意キー
                    // （deleted_flag を含まない）と衝突して入れ直しが500になる。
                    // その場合は新規挿入せず、削除済み行を復活させて更新する（#1362）。
                    HealthCheckupItemResult deleted = itemResultMapper
                            .selectDeletedByCheckupAndItem(tenantId(), input.getId(),
                                    item.getItemCode());
                    if (deleted == null) {
                        itemResultMapper.insert(item);
                    } else {
                        item.setId(deleted.getId());
                        if (itemResultMapper.reviveDeleted(item) != 1) {
                            throw BusinessException.of(409, "error.common.optimisticLock");
                        }
                        item.setVersion(deleted.getVersion() == null ? 1
                                : deleted.getVersion() + 1);
                        item.setDeletedFlag(0);
                    }
                } else {
                    item.setId(existing.getId());
                    if (item.getVersion() != null && !item.getVersion().equals(existing.getVersion())) {

                        throw BusinessException.of(409, "error.common.optimisticLock");
                    }

                    item.setVersion(existing.getVersion());
                    itemResultMapper.updateById(item);
                }
            }
            // 未入力に戻された項目の行を消す（#1362）。報告集計にも残らない。
            Set<String> enteredCodes = enteredItems.stream()
                    .map(HealthCheckupItemResult::getItemCode).collect(Collectors.toSet());
            for (HealthCheckupItemResult existing : itemResultMapper.selectList(
                    new LambdaQueryWrapper<HealthCheckupItemResult>()
                            .eq(HealthCheckupItemResult::getTenantId, tenantId())
                            .eq(HealthCheckupItemResult::getCheckupId, input.getId()))) {
                if (!enteredCodes.contains(existing.getItemCode())) {
                    itemResultMapper.deleteById(existing.getId());
                }
            }
        }
        audit("HEALTH_CHECKUP_SAVED", "HEALTH_CHECKUP", input.getId());
        return input;
    }

    /** 健診の種類は決まった値だけ、年度は正しい範囲だけを受け付ける（#1437・#1870）。 */
    private static void requireCheckupTypeAndYear(String checkupType, Integer fiscalYear) {
        if (checkupType != null && !CHECKUP_TYPES.contains(checkupType)) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "checkupType");
        }
        if (fiscalYear != null && (fiscalYear < 1900 || fiscalYear > 2200)) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "fiscalYear");
        }
    }

    /**
     * 列の長さを超える入力は、DBで失敗して500になる前に欄名つきで断る（#1384）。
     * 就業区分は既存データが自由文（例「通常勤務」）のため、値の列挙は強制しない。
     */
    private void validateCheckupLengths(HealthCheckup input, List<HealthCheckupItemResult> items) {
        requireMaxLength(input.getWorkCategory(), 30, "error.health.workCategoryTooLong");
        requireMaxLength(input.getInstitutionName(), 300, "error.health.institutionTooLong");
        requireMaxLength(input.getDoctorName(), 200, "error.health.doctorNameTooLong");
        requireMaxLength(input.getExcludedReason(), 1000, "error.health.excludedReasonTooLong");
        // #1437: 残りの文字列列も同じく列長で断る。TEXT列は10000文字を上限にする
        // （MySQL TEXTのバイト上限で500になる前に断る。意見・措置の文として十分な長さ）。
        requireFieldMaxLength("health.field.checkupType", input.getCheckupType(), 30);
        requireFieldMaxLength("health.field.status", input.getStatus(), 30);
        requireFieldMaxLength("health.field.restrictionNote", input.getRestrictionNote(), 500);
        requireFieldMaxLength("health.field.doctorOpinion", input.getDoctorOpinion(), 10000);
        requireFieldMaxLength("health.field.measure", input.getMeasureText(), 10000);
        if (items != null) {
            for (HealthCheckupItemResult item : items) {
                if (item != null && StringUtils.hasText(item.getResultStatus())) {
                    requireMaxLength(item.getOmitReason(), 1000, "error.health.omitReasonTooLong");
                    requireFieldMaxLength("health.field.item", item.getItemCode(), 50);
                    requireFieldMaxLength("health.field.status", item.getResultStatus(), 30);
                }
            }
        }
    }

    /**
     * 面接指導も列の長さを超える入力は欄名つき400で断る（#1384同型）。
     * t_doctor_interview: doctor_name VARCHAR(200)・doctor_affiliation VARCHAR(300)・
     * work_category VARCHAR(30)。就業区分は健診側と同じく自由文のまま列挙は強制しない。
     */
    private void validateInterviewLengths(DoctorInterview input) {
        requireMaxLength(input.getDoctorName(), 200, "error.health.doctorNameTooLong");
        requireMaxLength(input.getDoctorAffiliation(), 300, "error.health.doctorAffiliationTooLong");
        requireMaxLength(input.getWorkCategory(), 30, "error.health.workCategoryTooLong");
        // #1437: trigger_type VARCHAR(30) とTEXT列（意見・措置）も列長で断る。
        requireFieldMaxLength("health.field.triggerType", input.getTriggerType(), 30);
        requireFieldMaxLength("health.field.doctorOpinion", input.getDoctorOpinion(), 10000);
        requireFieldMaxLength("health.field.measure", input.getMeasureText(), 10000);
    }

    /**
     * 項目名と上限つきの長さ検証（#1437）。項目名は内部のfield名でなく、画面の
     * ラベルのmessage key（health.field.*）を渡す。表示時に利用者の言語の項目名へ
     * 解決する（SafeErrorPolicy）。未知のkeyは項目名にせず「入力値」に倒れる。
     */
    private void requireFieldMaxLength(String labelKey, String value, int max) {
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw BusinessException.of(400, "error.validation.fieldTooLong", labelKey, max);
        }
    }

    private void requireMaxLength(String value, int max, String messageKey) {
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw BusinessException.of(400, messageKey);
        }
    }

    private void validateCheckupItems(HealthCheckup input, HealthWorker worker,
                                      List<HealthCheckupItemResult> items) {
        LocalDate taken = input.getTakenDate() == null ? today() : input.getTakenDate();
        Map<String, HealthCheckupItemDef> defs = itemDefs(taken).stream()
                .collect(Collectors.toMap(HealthCheckupItemDef::getItemCode, d -> d, (a, b) -> a));
        for (HealthCheckupItemResult item : items) {
            HealthCheckupItemDef def = defs.get(item.getItemCode());
            if (def == null) {
                throw BusinessException.of(400, "error.health.itemNotValidOnDate", item.getItemCode());
            }
            if ("OMITTED_BY_DOCTOR".equals(item.getResultStatus())) {
                // 雇入れ時では医師の判断で省けない。
                if ("HIRE".equals(input.getCheckupType())) {
                    throw BusinessException.of(400, "error.health.hireCannotOmit");
                }
                if (!StringUtils.hasText(item.getOmitReason())) {
                    throw BusinessException.of(400, "error.health.omitReasonRequired");
                }
                if (!HealthRules.canOmitByDoctor(def, worker.getBirthDate(), taken)) {
                    throw BusinessException.of(400, "error.health.omitNotAllowedForAge");
                }
            }
            if (!Set.of("DONE", "OMITTED_BY_DOCTOR", "SUBSTITUTED").contains(item.getResultStatus())) {
                throw BusinessException.of(400, "error.health.itemStatusInvalid");
            }
        }
    }

    private void validateCheckupCompletion(HealthCheckup input) {
        if (!"COMPLETED".equals(input.getStatus())) {
            return;
        }
        // 中身がそろわない完了を止める（#1361）。受診日・所見の有無・本人通知が前提で、
        // 所見ありは医師の意見の文・医師名・聞いた日・措置までそろって初めて完了。
        if (input.getTakenDate() == null) {
            throw BusinessException.of(400, "error.health.takenDateRequired");
        }
        if (input.getFindingFlag() == null) {
            throw BusinessException.of(400, "error.health.findingRequired");
        }
        if (input.getNotifiedDate() == null) {
            throw BusinessException.of(400, "error.health.notifiedDateRequired");
        }
        if (Integer.valueOf(1).equals(input.getFindingFlag())
                && (input.getOpinionDate() == null || !StringUtils.hasText(input.getDoctorOpinion())
                || !StringUtils.hasText(input.getDoctorName())
                || !StringUtils.hasText(input.getMeasureText()))) {
            throw BusinessException.of(400, "error.health.opinionAndMeasureRequired");
        }
    }

    /**
     * 健診の個人票PDFだけを登録する（#1361）。
     * 完了の判定は完了に変える時と内容を編集する時（{@link #saveCheckup}）だけに行い、
     * ファイルの登録だけの時は行わない。必須項目が増える前に完了した古い記録
     * （所見ありで医師名などが空）にも、PDFを後から付けられるようにするため。
     * 内容の列は一切書き換えず、文書番号と版だけを更新する。
     */
    @Transactional(rollbackFor = Exception.class)
    public HealthCheckup uploadCheckupDocument(Long checkupId, MultipartFile file) {
        require(CHECKUP_EDIT);
        HealthCheckup checkup = requireCheckup(checkupId);
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        // 結果の登録なので、保存時と同じく有効な取扱規程が無いと止める。
        requireEffectivePolicy();
        HealthWorker worker = requireWorker(checkup.getWorkerId());
        Long documentId = registerHealthDocument("HEALTH_CHECKUP_RECORD", file,
                worker.getEngineerId());
        // 版を上げて、開いたままの古い窓の保存が登録を上書きしないようにする（#1366と同型）。
        if (checkupMapper.update(null, new UpdateWrapper<HealthCheckup>()
                .eq("id", checkup.getId()).eq("tenant_id", tenantId())
                .eq(checkup.getVersion() != null, "version", checkup.getVersion())
                .isNull(checkup.getVersion() == null, "version")
                .set("document_id", documentId)
                .set("version", checkup.getVersion() == null ? 1 : checkup.getVersion() + 1)
                .set("updated_at", LocalDateTime.now(clock))) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        disposeReplacedHealthDocument(checkup.getDocumentId(), documentId,
                "HEALTH_CHECKUP_RECORD", checkup.getId());
        audit("HEALTH_CHECKUP_SAVED", "HEALTH_CHECKUP", checkupId);
        return requireCheckup(checkupId);
    }

    /** 本人が個人票を提出する。担当者が確かめるまで正式にしない。 */
    @Transactional(rollbackFor = Exception.class)
    public HealthCheckup submitOwnCheckupDocument(Long checkupId, MultipartFile file) {
        HealthWorker own = ownWorker();
        HealthCheckup checkup = requireCheckup(checkupId);
        if (own == null || !own.getId().equals(checkup.getWorkerId())) {
            throw notFound();
        }
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.health.documentInvalid");
        }
        Long documentId = registerHealthDocument("HEALTH_CHECKUP_RECORD", file, own.getEngineerId());
        // 版を上げて、開いたままの古い窓の保存が提出を上書きしないようにする（#1366と同型）。
        if (checkupMapper.update(null, new UpdateWrapper<HealthCheckup>()
                .eq("id", checkup.getId()).eq("tenant_id", tenantId())
                .eq("version", checkup.getVersion())
                .set("submitted_document_id", documentId).set("submitted_status", "PENDING")
                .set("version", checkup.getVersion() == null ? 1 : checkup.getVersion() + 1)
                .set("updated_at", LocalDateTime.now(clock))) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        disposeReplacedHealthDocument(checkup.getSubmittedDocumentId(), documentId,
                "HEALTH_CHECKUP_RECORD", checkup.getId());
        // 提出のたびに文書が新しくなるので、差し戻し後の出し直しも担当者へ届く。
        notifyOfficers("health-checkup-submitted:" + checkup.getId() + ":" + documentId);
        return requireCheckup(checkupId);
    }

    @Transactional(rollbackFor = Exception.class)
    public HealthCheckup confirmSubmittedDocument(Long checkupId, boolean confirm) {
        require(CHECKUP_EDIT);
        requireEffectivePolicy();
        HealthCheckup checkup = requireCheckup(checkupId);
        if (checkup.getSubmittedDocumentId() == null) {
            throw BusinessException.of(400, "error.health.noSubmittedDocument");
        }
        UpdateWrapper<HealthCheckup> update = new UpdateWrapper<HealthCheckup>()
                .eq("id", checkup.getId()).eq("tenant_id", tenantId())
                .eq("version", checkup.getVersion())
                .set("submitted_status", confirm ? "CONFIRMED" : "REJECTED")
                .set("version", checkup.getVersion() == null ? 1 : checkup.getVersion() + 1)
                .set("updated_at", LocalDateTime.now(clock));
        if (confirm) {
            update.set("document_id", checkup.getSubmittedDocumentId());
        }
        if (checkupMapper.update(null, update) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (confirm) {
            disposeReplacedHealthDocument(checkup.getDocumentId(), checkup.getSubmittedDocumentId(),
                    "HEALTH_CHECKUP_RECORD", checkup.getId());
        }
        audit("HEALTH_CHECKUP_SUBMISSION_" + (confirm ? "CONFIRMED" : "REJECTED"),
                "HEALTH_CHECKUP", checkupId);
        return requireCheckup(checkupId);
    }

    /**
     * CSV取込み（対象者番号・受診日・機関・項目ごとの した/所見）。
     * 先に全行を確かめ、1行でも間違いがあれば1件も入れない。数値の列は拒む。
     * 悪い行・列は行番号と列名で知らせる（#1374）。対象外の人（#1373）と
     * 完了済みの記録（#1378）は取り込まない。所見だけあって実施が無い列は
     * 黙って捨てずに断る（#1377）。所見が分からないときは「なし」にしない。
     */
    private record ParsedCheckupCsvRow(int rowNumber, HealthWorker worker, LocalDate taken,
                                       String institution, List<HealthCheckupItemResult> items,
                                       Integer findingFlag, HealthCheckup existing) {
    }

    private List<ParsedCheckupCsvRow> parseCheckupCsv(String csvText, Integer fiscalYear) {
        require(CHECKUP_EDIT);
        requireEffectivePolicy();
        // Shift_JIS等をUTF-8として読んだ跡（置換文字）があれば、文字化けを保存せず断る（#1375）。
        if (csvText != null && csvText.indexOf('\uFFFD') >= 0) {
            throw BusinessException.of(400, "error.health.csvEncoding");
        }
        List<CsvRow> rows = parseCsvRows(csvText);
        if (rows.size() < 2) {
            // 空・見出しだけは「許可されていない列」ではなく中身が無いと知らせる（#1374）。
            throw BusinessException.of(400, "error.health.csvEmpty");
        }
        List<String> header = rows.get(0).cells();
        List<String> base = List.of("worker_id", "taken_date", "institution_name");
        // 項目コードは受診日で切り替わるため、既知コードは全期間分を許可し、
        // 受診日に有効かどうかは保存時の validateCheckupItems が確かめる。
        Set<String> itemCodes = itemDefMapper.selectList(new LambdaQueryWrapper<HealthCheckupItemDef>()
                        .eq(HealthCheckupItemDef::getTenantId, tenantId()))
                .stream().map(HealthCheckupItemDef::getItemCode)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> seen = new LinkedHashSet<>();
        for (String column : header) {
            String name = column.trim();
            boolean ok = base.contains(name)
                    || (name.endsWith("_done") && itemCodes.contains(name.substring(0, name.length() - 5)))
                    || (name.endsWith("_finding") && itemCodes.contains(name.substring(0, name.length() - 8)));
            if (!ok || !seen.add(name)) {
                throw BusinessException.of(400, "error.health.csvUnknownColumnDetail", name);
            }
        }
        for (String requiredColumn : base) {
            if (!seen.contains(requiredColumn)) {
                throw BusinessException.of(400, "error.health.csvMissingColumnDetail", requiredColumn);
            }
        }
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        List<ParsedCheckupCsvRow> parsed = new ArrayList<>();
        Set<Long> seenWorkers = new LinkedHashSet<>();
        for (int i = 1; i < rows.size(); i++) {
            int rowNumber = rows.get(i).rowNumber();
            List<String> row = rows.get(i).cells();
            if (row.stream().allMatch(v -> v == null || v.isBlank())) {
                continue;
            }
            if (row.size() != header.size()) {
                throw BusinessException.of(400, "error.health.csvRowInvalid", rowNumber);
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (int c = 0; c < header.size(); c++) {
                values.put(header.get(c).trim(), row.get(c).trim());
            }
            Long workerId;
            LocalDate taken;
            try {
                workerId = Long.valueOf(values.get("worker_id"));
            } catch (RuntimeException e) {
                throw BusinessException.of(400, "error.health.csvColumnValueInvalid",
                        rowNumber, "worker_id");
            }
            try {
                taken = LocalDate.parse(values.get("taken_date"));
            } catch (RuntimeException e) {
                // 2026/12/12 のような形も行だけでなく列まで知らせる（#1374再試験）。
                throw BusinessException.of(400, "error.health.csvColumnValueInvalid",
                        rowNumber, "taken_date");
            }
            if (!seenWorkers.add(workerId)) {
                throw BusinessException.of(400, "error.health.csvDuplicateWorkerDetail",
                        rowNumber, workerId);
            }
            HealthWorker worker;
            try {
                worker = requireWorker(workerId);
            } catch (BusinessException e) {
                throw BusinessException.of(400, "error.health.csvWorkerNotFound",
                        rowNumber, workerId);
            }
            // 対象外の人の記録を作らない（#1373）。
            if (!"ELIGIBLE".equals(workerView(worker).checkupEligibility())) {
                throw BusinessException.of(400, "error.health.csvWorkerIneligible",
                        rowNumber, workerId);
            }
            HealthCheckup existing = checkupMapper.selectOne(new LambdaQueryWrapper<HealthCheckup>()
                    .eq(HealthCheckup::getTenantId, tenantId())
                    .eq(HealthCheckup::getWorkerId, worker.getId())
                    .eq(HealthCheckup::getCheckupType, "PERIODIC")
                    .eq(HealthCheckup::getFiscalYear, year));
            // 完了済み・対象外にした記録を黙って戻さない（#1378）。
            if (existing != null && Set.of("COMPLETED", "EXCLUDED").contains(existing.getStatus())) {
                throw BusinessException.of(400, "error.health.csvCompleted",
                        rowNumber, workerId);
            }
            List<HealthCheckupItemResult> items = new ArrayList<>();
            for (String code : itemCodes) {
                String done = values.get(code + "_done");
                String finding = values.get(code + "_finding");
                boolean doneEntered = done != null && !done.isBlank();
                boolean findingEntered = finding != null && !finding.isBlank();
                if (!doneEntered) {
                    if (findingEntered) {
                        // 所見ありを黙って捨てて「なし」にしない（#1377）。
                        throw BusinessException.of(400, "error.health.csvFindingWithoutDone",
                                rowNumber, code + "_finding");
                    }
                    continue;
                }
                if (!"1".equals(done) && !"DONE".equalsIgnoreCase(done)) {
                    throw BusinessException.of(400, "error.health.csvDoneInvalid",
                            rowNumber, code + "_done");
                }
                Integer findingFlag = null;
                if (findingEntered) {
                    if ("1".equals(finding)) {
                        findingFlag = 1;
                    } else if ("0".equals(finding)) {
                        findingFlag = 0;
                    } else {
                        // 空・列なしは未入力。0/1以外は行と列を示して断る（#1376）。
                        throw BusinessException.of(400, "error.health.csvFindingInvalid",
                                rowNumber, code + "_finding");
                    }
                }
                HealthCheckupItemResult item = new HealthCheckupItemResult();
                item.setItemCode(code);
                item.setResultStatus("DONE");
                item.setFindingFlag(findingFlag);
                items.add(item);
            }
            // 受診日に有効でない項目は確認（preview）の時点で断る。取込み時だけ
            // 断ると、確認を通った内容が取り込めないことになる（#1374・#1357）。
            Set<String> validCodes = itemDefs(taken).stream()
                    .map(HealthCheckupItemDef::getItemCode).collect(Collectors.toSet());
            for (HealthCheckupItemResult item : items) {
                if (!validCodes.contains(item.getItemCode())) {
                    throw BusinessException.of(400, "error.health.itemNotValidOnDate",
                            item.getItemCode());
                }
            }
            // CSVに無い項目は消さない（#1472）。既存の項目を引き継ぎ、CSVにある項目だけを
            // 上書きする。所見が空の列も、既存の所見ありを黙って「なし」にしない。
            if (existing != null) {
                Map<String, HealthCheckupItemResult> merged = new LinkedHashMap<>();
                for (HealthCheckupItemResult old : itemResultMapper.selectList(
                        new LambdaQueryWrapper<HealthCheckupItemResult>()
                                .eq(HealthCheckupItemResult::getTenantId, tenantId())
                                .eq(HealthCheckupItemResult::getCheckupId, existing.getId()))) {
                    merged.put(old.getItemCode(), old);
                }
                for (HealthCheckupItemResult item : items) {
                    HealthCheckupItemResult old = merged.get(item.getItemCode());
                    if (item.getFindingFlag() == null && old != null) {
                        item.setFindingFlag(old.getFindingFlag());
                    }
                    merged.put(item.getItemCode(), item);
                }
                items = new ArrayList<>(merged.values());
            }
            // 引き継いだ項目も受診日に有効か確認の時点で確かめる（確認を通って取り込めない形にしない）。
            for (HealthCheckupItemResult item : items) {
                if (!validCodes.contains(item.getItemCode())) {
                    throw BusinessException.of(400, "error.health.itemNotValidOnDate",
                            item.getItemCode());
                }
            }
            Integer findingFlag;
            if (items.stream().anyMatch(item -> Integer.valueOf(1).equals(item.getFindingFlag()))) {
                findingFlag = 1;
            } else if (!items.isEmpty()
                    && items.stream().allMatch(item -> item.getFindingFlag() != null)) {
                findingFlag = 0;
            } else {
                // 項目が無い・所見が空のときは分からないので「なし」にしない（#1377）。
                findingFlag = null;
            }
            // 全体の所見もCSVで黙って消さない（#1472）。既存が「あり」なら項目の計算が
            // 「なし」でも残し、計算できないときは既存値を引き継ぐ。直すときは画面で直す。
            if (existing != null && (findingFlag == null
                    || Integer.valueOf(1).equals(existing.getFindingFlag()))) {
                findingFlag = existing.getFindingFlag();
            }
            parsed.add(new ParsedCheckupCsvRow(rowNumber, worker, taken,
                    values.get("institution_name"), items, findingFlag, existing));
        }
        if (parsed.isEmpty()) {
            throw BusinessException.of(400, "error.health.csvEmpty");
        }
        return parsed;
    }

    /** 取込み前の確認（#1374）。検証だけ行い、1件も入れない。 */
    public HealthDtos.CsvPreview previewCheckupCsv(String csvText, Integer fiscalYear) {
        return new HealthDtos.CsvPreview(parseCheckupCsv(csvText, fiscalYear).stream()
                .map(row -> new HealthDtos.CsvPreviewRow(row.worker().getId(),
                        row.worker().getDisplayName(), row.taken(), row.institution(),
                        row.items().size(), row.findingFlag(),
                        row.existing() == null ? null : row.existing().getStatus()))
                .toList());
    }

    @Transactional(rollbackFor = Exception.class)
    public HealthDtos.CsvImportResult importCheckupCsv(String csvText, Integer fiscalYear) {
        List<ParsedCheckupCsvRow> parsed = parseCheckupCsv(csvText, fiscalYear);
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        for (ParsedCheckupCsvRow row : parsed) {
            HealthCheckup checkup = row.existing();
            if (checkup == null) {
                checkup = new HealthCheckup();
                checkup.setWorkerId(row.worker().getId());
                checkup.setCheckupType("PERIODIC");
                checkup.setFiscalYear(year);
            }
            checkup.setTakenDate(row.taken());
            checkup.setInstitutionName(row.institution());
            checkup.setStatus("RESULT_RECEIVED");
            checkup.setResultReceivedDate(today());
            checkup.setFindingFlag(row.findingFlag());
            saveCheckupInternal(checkup, row.items());
        }
        audit("HEALTH_CHECKUP_CSV_IMPORTED", "HEALTH_CHECKUP", null);
        return new HealthDtos.CsvImportResult(parsed.size());
    }

    private void saveCheckupInternal(HealthCheckup checkup, List<HealthCheckupItemResult> items) {
        // saveCheckup は権限・規程を確かめる。取込みでも同じ経路を通す。
        saveCheckup(checkup, items, null);
    }

    /** 空行を読み飛ばしてもファイル本来の行番号（1始まり）を失わないための行表現（#1489）。 */
    record CsvRow(int rowNumber, List<String> cells) {
    }

    static List<CsvRow> parseCsvRows(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.startsWith("\uFEFF")) {
            normalized = normalized.substring(1);
        }
        List<CsvRow> rows = new ArrayList<>();
        String[] lines = normalized.split("\n", -1);
        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            String line = lines[lineIndex];
            if (line.isBlank()) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            StringBuilder cell = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < line.length(); i++) {
                char ch = line.charAt(i);
                if (quoted) {
                    if (ch == '"') {
                        if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                            cell.append('"');
                            i++;
                        } else {
                            quoted = false;
                        }
                    } else {
                        cell.append(ch);
                    }
                } else if (ch == '"') {
                    quoted = true;
                } else if (ch == ',') {
                    cells.add(cell.toString());
                    cell.setLength(0);
                } else {
                    cell.append(ch);
                }
            }
            cells.add(cell.toString());
            rows.add(new CsvRow(lineIndex + 1, cells));
        }
        return rows;
    }

    static List<List<String>> parseCsv(String text) {
        return parseCsvRows(text).stream().map(CsvRow::cells).toList();
    }

    /** 様式第6号へ書き写すための集計。所見の実数は1人を1回だけ数える。 */
    public HealthDtos.CheckupReportView checkupReport(Long workplaceId, Integer fiscalYear) {
        require(CHECKUP_VIEW);
        LaborWorkplace workplace = requireWorkplace(workplaceId);
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        // 人数が未入力なら判定できない（#1382）。50人未満と言い切らない。
        Boolean required = workplace.getConfirmedHeadcount() == null ? null
                : workplace.getConfirmedHeadcount() >= 50;
        List<HealthCheckup> rows = checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId())
                .eq(HealthCheckup::getWorkplaceId, workplaceId)
                .eq(HealthCheckup::getFiscalYear, year)
                .eq(HealthCheckup::getCheckupType, "PERIODIC"));
        long enrolled = workerMapper.selectCount(new LambdaQueryWrapper<HealthWorker>()
                .eq(HealthWorker::getTenantId, tenantId())
                .eq(HealthWorker::getWorkplaceId, workplaceId));
        List<HealthCheckup> taken = rows.stream().filter(r -> r.getTakenDate() != null).toList();
        long findingPersons = taken.stream()
                .filter(r -> Integer.valueOf(1).equals(r.getFindingFlag()))
                .map(HealthCheckup::getWorkerId).distinct().count();
        long instruction = taken.stream()
                .filter(r -> Integer.valueOf(1).equals(r.getDoctorInstructionFlag()))
                .map(HealthCheckup::getWorkerId).distinct().count();
        List<HealthDtos.ItemAggregate> aggregates = new ArrayList<>();
        if (!taken.isEmpty()) {
            List<Long> ids = taken.stream().map(HealthCheckup::getId).toList();
            List<HealthCheckupItemResult> items = itemResultMapper.selectList(
                    new LambdaQueryWrapper<HealthCheckupItemResult>()
                            .eq(HealthCheckupItemResult::getTenantId, tenantId())
                            .in(HealthCheckupItemResult::getCheckupId, ids));
            for (HealthCheckupItemDef def : itemDefs(LocalDate.of(year, 4, 1))) {
                List<HealthCheckupItemResult> mine = items.stream()
                        .filter(i -> def.getItemCode().equals(i.getItemCode())).toList();
                aggregates.add(new HealthDtos.ItemAggregate(def.getItemCode(), def.getItemName(),
                        mine.stream().filter(i -> "DONE".equals(i.getResultStatus())).count(),
                        mine.stream().filter(i -> Integer.valueOf(1).equals(i.getFindingFlag())).count()));
            }
        }
        HealthCheckupReport report = checkupReportMapper.selectOne(
                new LambdaQueryWrapper<HealthCheckupReport>()
                        .eq(HealthCheckupReport::getTenantId, tenantId())
                        .eq(HealthCheckupReport::getWorkplaceId, workplaceId)
                        .eq(HealthCheckupReport::getFiscalYear, year));
        // 様式第6号・対象年度・集計日を一緒に出す（#1381）。
        return new HealthDtos.CheckupReportView(required, 6, year, today(), enrolled, taken.size(),
                findingPersons, instruction, aggregates,
                report == null ? null : report.getSubmittedDate());
    }

    @Transactional(rollbackFor = Exception.class)
    public void recordCheckupReportSubmitted(Long workplaceId, Integer fiscalYear, LocalDate submitted) {
        require(CHECKUP_EDIT);
        if (submitted == null) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "submittedDate");
        }
        if (fiscalYear != null && (fiscalYear < 1900 || fiscalYear > 2200)) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "fiscalYear");
        }
        requireWorkplace(workplaceId);
        int year = fiscalYear == null ? HealthRules.fiscalYear(today()) : fiscalYear;
        HealthCheckupReport report = checkupReportMapper.selectOne(
                new LambdaQueryWrapper<HealthCheckupReport>()
                        .eq(HealthCheckupReport::getTenantId, tenantId())
                        .eq(HealthCheckupReport::getWorkplaceId, workplaceId)
                        .eq(HealthCheckupReport::getFiscalYear, year));
        if (report == null) {
            report = new HealthCheckupReport();
            report.setTenantId(tenantId());
            report.setWorkplaceId(workplaceId);
            report.setFiscalYear(year);
            report.setSubmittedDate(submitted);
            try {
                checkupReportMapper.insert(report);
            } catch (DuplicateKeyException e) {
                // 同じ年度の報告を並行して初めて記録したとき。成功の監査を残さず
                // 409で断る（#1697）。
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } else {
            report.setSubmittedDate(submitted);
            if (checkupReportMapper.updateById(report) != 1) {
                // 版違いで0件（#1697）。提出日が保存されていないのに成功の
                // 監査（下の audit）を残さない。
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        }
        audit("HEALTH_CHECKUP_REPORT_SUBMITTED", "LABOR_WORKPLACE", workplaceId);
    }

    /**
     * 就業の制限を配置に必要な最小限だけマネージャーへ伝える。理由と結果は渡さない。
     * 派遣先と顧客にはシステムから何も渡さない。
     */
    @Transactional(rollbackFor = Exception.class)
    public void shareRestriction(Long checkupId, Long managerUserId, String restrictionNote) {
        require(CHECKUP_EDIT);
        HealthCheckup checkup = requireCheckup(checkupId);
        if (!StringUtils.hasText(restrictionNote)) {
            throw BusinessException.of(400, "error.health.restrictionNoteRequired");
        }
        // restriction_note VARCHAR(500)。保存する形（trim後）で確かめる（#1437）。
        requireFieldMaxLength("health.field.restrictionNote", restrictionNote.trim(), 500);
        SysUser manager = sysUserMapper.selectById(managerUserId);
        if (manager == null || !tenantId().equals(manager.getTenantId())
                || !"マネージャー".equals(manager.getRole()) || !Integer.valueOf(1).equals(manager.getStatus())) {
            throw BusinessException.of(400, "error.health.managerInvalid");
        }
        // 版を上げる（#1366）。共有前に開いていた窓が保存すると版違いで断られ、
        // 伝えた制限の文が黙って消えない。
        if (checkupMapper.update(null, new UpdateWrapper<HealthCheckup>()
                .eq("id", checkup.getId()).eq("tenant_id", tenantId())
                .eq("version", checkup.getVersion())
                .set("restriction_note", restrictionNote.trim())
                .set("version", checkup.getVersion() == null ? 1 : checkup.getVersion() + 1)
                .set("updated_at", LocalDateTime.now(clock))) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        // 伝えるのは制限の文だけ（対象者名・理由・結果は入れない）。誰の制限かは担当者が別途伝える。
        // マネージャーは健康の画面を開けないので、リンクは付けない（本文に全部ある）。
        String text = com.ses.service.notification.NotificationMessageText
                .truncateForColumn(restrictionNote.trim(), 500);
        String prefix = "health-restriction:" + checkupId + ":" + managerUserId + ":";
        List<Notification> sent = notificationMapper.selectList(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getTenantId, tenantId())
                .eq(Notification::getRecipientUserId, managerUserId)
                .likeRight(Notification::getDedupeKey, prefix)
                .orderByDesc(Notification::getId));
        // 直前に伝えた文と同じなら送らない。文が変わったら（元の文に戻した場合も）知らせる。
        if (sent.isEmpty() || !text.equals(sent.get(0).getMessage())) {
            notificationService.publishToUser(managerUserId, "HEALTH_RESTRICTION",
                    com.ses.service.notification.NotificationMessageText.keyForm("health.notification.title"),
                    text, null, prefix + sent.size(), "health-worker");
        }
        audit("HEALTH_RESTRICTION_SHARED", "HEALTH_CHECKUP", checkupId);
    }

    // ------------------------------------------------------------------
    // #1262 面接指導
    // ------------------------------------------------------------------

    /**
     * 月80時間超の対象を、36協定の警告とは別に計算する。適用除外の人も含め、
     * 健診の対象外の人も計算に入れる。勤怠の無い人は「時間が分からない」。
     */
    public List<HealthDtos.InterviewCandidate> interviewCandidates(YearMonth month) {
        require(INTERVIEW_VIEW);
        YearMonth target = month == null ? YearMonth.from(today()).minusMonths(1) : month;
        boolean provisional = !target.isBefore(YearMonth.from(today()));
        List<HealthWorker> workers = workerMapper.selectList(new LambdaQueryWrapper<HealthWorker>()
                .eq(HealthWorker::getTenantId, tenantId()).orderByAsc(HealthWorker::getId));
        Map<Long, Engineer> engineers = engineersById(workers);
        Set<Long> engineerIds = workers.stream()
                .filter(w -> {
                    LocalDate retiredAt = effectiveRetirementDate(w,
                            w.getEngineerId() == null ? null : engineers.get(w.getEngineerId()));
                    return retiredAt == null || !retiredAt.isBefore(target.atDay(1));
                })
                .map(HealthWorker::getEngineerId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        // 月次勤怠は対象者ごとに引かず1回でまとめて読む（#1484）。
        Map<Long, AttendanceMonth> attendanceByEngineer = engineerIds.isEmpty() ? Map.of()
                : attendanceMonthMapper.selectList(new LambdaQueryWrapper<AttendanceMonth>()
                        .in(AttendanceMonth::getEngineerId, engineerIds)
                        .eq(AttendanceMonth::getWorkMonth, target.atDay(1)))
                .stream().collect(Collectors.toMap(
                        AttendanceMonth::getEngineerId, a -> a, (a, b) -> a));
        List<HealthDtos.InterviewCandidate> result = new ArrayList<>();
        for (HealthWorker worker : workers) {
            LocalDate retiredAt = effectiveRetirementDate(worker,
                    worker.getEngineerId() == null ? null : engineers.get(worker.getEngineerId()));
            if (retiredAt != null && retiredAt.isBefore(target.atDay(1))) {
                continue;
            }
            AttendanceMonth attendance = worker.getEngineerId() == null ? null
                    : attendanceByEngineer.get(worker.getEngineerId());
            if (attendance == null || attendance.getWorkedMinutes() == null) {
                result.add(new HealthDtos.InterviewCandidate(worker.getId(), worker.getDisplayName(),
                        worker.getEngineerId(), target.toString(), null, null, provisional, true,
                        false, false));
                continue;
            }
            long worked = attendance.getWorkedMinutes();
            boolean lateNight = attendance.getLateNightMinutes() != null
                    && attendance.getLateNightMinutes() > 0;
            // 締める前の月は、80時間超でも深夜労働だけの行でも「速報」と分かるようにする（#1406）。
            boolean provisionalRow = provisional || !"CLOSED".equals(attendance.getStatus())
                    && attendance.getClosedAt() == null;
            if (HealthRules.isLongHoursTarget(worked, target)) {
                result.add(new HealthDtos.InterviewCandidate(worker.getId(), worker.getDisplayName(),
                        worker.getEngineerId(), target.toString(), worked,
                        HealthRules.excessMinutes(worked, target), provisionalRow,
                        false, HealthRules.exceeds100Hours(worked, target), lateNight));
            } else if (lateNight && !Integer.valueOf(1).equals(worker.getSpecificWorkFlag())) {
                // 深夜勤務がある人を「特定業務かもしれない」と出す（自動で特定業務にはしない）。
                result.add(new HealthDtos.InterviewCandidate(worker.getId(), worker.getDisplayName(),
                        worker.getEngineerId(), target.toString(), worked, 0L, provisionalRow, false,
                        false, true));
            }
        }
        return result;
    }

    private HealthDtos.InterviewView interviewView(DoctorInterview interview) {
        HealthWorker worker = workerMapper.selectById(interview.getWorkerId());
        int implementMonths = configInt("health.doctor-interview.implement-months", 1);
        int opinionMonths = configInt("health.doctor-interview.opinion-months", 1);
        return interviewView(interview, worker, implementMonths, opinionMonths);
    }

    private HealthDtos.InterviewView interviewView(DoctorInterview interview, HealthWorker worker,
                                                   int implementMonths, int opinionMonths) {
        return new HealthDtos.InterviewView(interview,
                worker == null ? null : worker.getDisplayName(),
                interview.getRequestedDate() == null ? null
                        : interview.getRequestedDate().plusMonths(implementMonths),
                interview.getImplementedDate() == null ? null
                        : interview.getImplementedDate().plusMonths(opinionMonths));
    }

    public List<HealthDtos.InterviewView> interviews(String status) {
        require(INTERVIEW_VIEW);
        List<DoctorInterview> rows = interviewMapper.selectList(new LambdaQueryWrapper<DoctorInterview>()
                .eq(DoctorInterview::getTenantId, tenantId())
                .eq(StringUtils.hasText(status), DoctorInterview::getStatus, status)
                .orderByDesc(DoctorInterview::getId));
        if (rows.isEmpty()) {
            return List.of();
        }
        // 対象者と期限設定は件数分引かずまとめて読む（#1484）。
        Set<Long> workerIds = rows.stream().map(DoctorInterview::getWorkerId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<Long, HealthWorker> workers = workerIds.isEmpty() ? Map.of()
                : workerMapper.selectBatchIds(workerIds).stream()
                .filter(w -> tenantId().equals(w.getTenantId()))
                .collect(Collectors.toMap(HealthWorker::getId, w -> w, (a, b) -> a));
        int implementMonths = configInt("health.doctor-interview.implement-months", 1);
        int opinionMonths = configInt("health.doctor-interview.opinion-months", 1);
        return rows.stream()
                .map(interview -> interviewView(interview, workers.get(interview.getWorkerId()),
                        implementMonths, opinionMonths))
                .toList();
    }

    public DoctorInterview requireInterview(Long id) {
        DoctorInterview interview = id == null ? null : interviewMapper.selectOne(
                new LambdaQueryWrapper<DoctorInterview>().eq(DoctorInterview::getId, id)
                        .eq(DoctorInterview::getTenantId, tenantId()));
        if (interview == null) {
            throw notFound();
        }
        return interview;
    }

    public HealthDtos.InterviewView interviewDetail(Long id) {
        require(INTERVIEW_VIEW);
        DoctorInterview interview = requireInterview(id);
        logAccess(interview.getWorkerId(), "DOCTOR_INTERVIEW", "VIEW");
        return interviewView(interview);
    }

    /** 担当者が対象の一覧を確かめてから案内する（二重の案内は作らない）。 */
    @Transactional(rollbackFor = Exception.class)
    public DoctorInterview createInterview(Long workerId, YearMonth month, boolean notifyWorker) {
        require(INTERVIEW_EDIT);
        HealthWorker worker = requireWorker(workerId);
        YearMonth target = month == null ? YearMonth.from(today()).minusMonths(1) : month;
        DoctorInterview existing = interviewMapper.selectOne(new LambdaQueryWrapper<DoctorInterview>()
                .eq(DoctorInterview::getTenantId, tenantId())
                .eq(DoctorInterview::getWorkerId, workerId)
                .eq(DoctorInterview::getTriggerType, "LONG_HOURS")
                .eq(DoctorInterview::getTargetMonth, target.atDay(1)));
        if (existing != null) {
            // 既にある記録でも、まだ本人へ知らせていなければ知らせる（黙って「済み」にしない。#1412）。
            // アカウントが無く届けられなくても記録は BEFORE_NOTICE のまま残し、
            // 届いていないことは応答（notifiedWorkerDate が空）で担当者に伝える。
            if (notifyWorker && existing.getNotifiedWorkerDate() == null) {
                notifyInterviewWorker(existing, worker);
                return requireInterview(existing.getId());
            }
            return existing;
        }
        HealthDtos.InterviewCandidate candidate = interviewCandidates(target).stream()
                .filter(c -> c.workerId().equals(workerId)).findFirst().orElse(null);
        if (candidate == null || candidate.unknownHours()
                || candidate.excessMinutes() == null || candidate.excessMinutes() <= 0) {
            throw BusinessException.of(400, "error.health.notLongHoursTarget");
        }
        DoctorInterview interview = new DoctorInterview();
        interview.setTenantId(tenantId());
        interview.setWorkerId(workerId);
        interview.setTriggerType("LONG_HOURS");
        interview.setTargetMonth(target.atDay(1));
        interview.setExcessMinutes(candidate.excessMinutes().intValue());
        interview.setProvisionalFlag(candidate.provisional() ? 1 : 0);
        interview.setMandatoryFlag(candidate.mandatory() ? 1 : 0);
        interview.setStatus("BEFORE_NOTICE");
        interviewMapper.insert(interview);
        if (notifyWorker) {
            // アカウントが無く本人へ届けられなくても、作った記録を取り消さない。
            // BEFORE_NOTICE・notifiedWorkerDate 空のまま残し、画面が担当者に
            // 「届けられませんでした」と伝える（#1412 再レビュー中2）。
            notifyInterviewWorker(interview, worker);
        }
        audit("HEALTH_INTERVIEW_CREATED", "DOCTOR_INTERVIEW", interview.getId());
        // 知らせた場合の状態・日付が応答に反映されるよう読み直す。
        return requireInterview(interview.getId());
    }

    @Transactional(rollbackFor = Exception.class)
    public DoctorInterview notifyInterview(Long id) {
        require(INTERVIEW_EDIT);
        DoctorInterview interview = requireInterview(id);
        HealthWorker worker = requireWorker(interview.getWorkerId());
        // 明示的な「お知らせ」では、届け先が無ければ理由を返して断る
        // （記録を作る createInterview と違い、取り消すものが無い）。
        if (!notifyInterviewWorker(interview, worker)) {
            throw BusinessException.of(400, "error.health.workerNoAccount");
        }
        return requireInterview(id);
    }

    /**
     * 対象者へお知らせを届ける利用者。対象者に利用者が紐付いていなくても、
     * 要員とアカウントの紐付けから探す（後からアカウントを作った人。#1412）。
     * 面接指導の案内とストレスチェックの案内で同じ解決を使う。
     */
    private Long resolveWorkerUserId(HealthWorker worker) {
        if (worker == null) {
            return null;
        }
        if (worker.getUserId() != null) {
            return worker.getUserId();
        }
        if (worker.getEngineerId() == null) {
            return null;
        }
        EngineerAccountLink link = accountLinkMapper.selectOne(
                new LambdaQueryWrapper<EngineerAccountLink>()
                        .eq(EngineerAccountLink::getTenantId, tenantId())
                        .eq(EngineerAccountLink::getEngineerId, worker.getEngineerId()));
        return link == null ? null : link.getSysUserId();
    }

    /**
     * 本人へ知らせる。対象者に利用者が紐付いていなくても、要員とアカウントの
     * 紐付けから探す（後からアカウントを作った人。#1412）。届け先が無ければ
     * 状態を進めず {@code false} を返す（「お知らせ済み」にしない）。
     * 断るかどうかは呼出側が決める: 記録作成時は記録を残し、明示的な
     * お知らせでは理由を返して断る。
     */
    private boolean notifyInterviewWorker(DoctorInterview interview, HealthWorker worker) {
        Long userId = resolveWorkerUserId(worker);
        if (userId == null) {
            return false;
        }
        notifyGeneric(userId, "health-interview-notice:" + interview.getId(),
                NotificationLinks.PROFILE_HEALTH);
        // 版を上げて、開いたままの古い窓の保存が知らせた事実を上書きしないようにする（#1402）。
        if (interviewMapper.update(null, new UpdateWrapper<DoctorInterview>()
                .eq("id", interview.getId()).eq("tenant_id", tenantId())
                .set("notified_worker_date", today())
                .set("status", "BEFORE_NOTICE".equals(interview.getStatus()) ? "NOTIFIED" : interview.getStatus())
                .setSql("version = version + 1")
                .set("updated_at", LocalDateTime.now(clock))) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public DoctorInterview saveInterview(DoctorInterview input, MultipartFile file) {
        require(INTERVIEW_EDIT);
        if (input == null || input.getWorkerId() == null) {
            throw BusinessException.of(400, "error.health.interviewInvalid");
        }
        // 健診と同じく対象者は後から変えられない（#1438同型）。付け替えると
        // 医師の報告書が別の人の「自分の健康」に出る。
        DoctorInterview existingInterview = input.getId() == null ? null : requireInterview(input.getId());
        if (existingInterview != null && !existingInterview.getWorkerId().equals(input.getWorkerId())) {
            throw BusinessException.of(400, "error.health.workerImmutable");
        }
        validateInterviewLengths(input);
        HealthWorker worker = requireWorker(input.getWorkerId());
        // 文書番号は画面から受け取らない（高4）。
        input.setDocumentId(null);
        boolean hasResult = StringUtils.hasText(input.getDoctorOpinion())
                || input.getImplementedDate() != null || file != null && !file.isEmpty();
        if (hasResult) {
            requireEffectivePolicy();
        }
        input.setTenantId(tenantId());
        if (input.getTriggerType() == null && input.getId() == null) {
            input.setTriggerType("LONG_HOURS");
        }
        // 希望ありは申出日が要る（実施期限と「申出から2週間」の通知の起点）。記録済みの日は上書きしない。
        if (Integer.valueOf(1).equals(input.getRequestedFlag()) && input.getRequestedDate() == null) {
            LocalDate recorded = existingInterview == null ? null : existingInterview.getRequestedDate();
            input.setRequestedDate(recorded != null ? recorded : today());
        }
        // 予定→実施→意見→措置の順。前の段が無いまま後ろだけ入れると、
        // 期限の知らせが止まり本人の申出も断られるため、保存せず知らせる（#1415）。
        boolean hasOpinion = input.getOpinionDate() != null || StringUtils.hasText(input.getDoctorOpinion());
        boolean hasMeasure = input.getMeasureDate() != null || StringUtils.hasText(input.getMeasureText());
        if ((hasOpinion && input.getImplementedDate() == null)
                || (hasMeasure && (input.getImplementedDate() == null || input.getOpinionDate() == null))) {
            throw BusinessException.of(400, "error.health.interviewStageOrder");
        }
        // 状態はサーバーが入力内容から決める。送られた値は使わない（#1416）。
        input.setStatus(deriveInterviewStatus(input));
        if (file != null && !file.isEmpty()) {
            input.setDocumentId(registerHealthDocument("HEALTH_DOCTOR_REPORT", file, worker.getEngineerId()));
        }
        if (input.getId() == null) {
            linkStressRound(input, null);
            interviewMapper.insert(input);
        } else {
            DoctorInterview existing = existingInterview;
            if (input.getDocumentId() == null) {
                input.setDocumentId(existing.getDocumentId());
            }
            if (input.getTriggerType() == null) {
                input.setTriggerType(existing.getTriggerType());
            }
            if (input.getStressRoundId() == null) {
                input.setStressRoundId(existing.getStressRoundId());
            }
            // 回と結び付いていない既存の申出も、担当者が保存した時点で結び付ける（#1431）。
            // 結び付かないままだと報告の「面接指導を受けた人数」に数えられない。
            linkStressRound(input, "STRESS_CHECK".equals(existing.getTriggerType())
                    ? existing.getStressRoundId() : null);
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            if (interviewMapper.updateById(input) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            disposeReplacedHealthDocument(existing.getDocumentId(), input.getDocumentId(),
                    "HEALTH_DOCTOR_REPORT", input.getId());
        }
        audit("HEALTH_INTERVIEW_SAVED", "DOCTOR_INTERVIEW", input.getId());
        return input;
    }

    private String deriveInterviewStatus(DoctorInterview input) {
        if (input.getMeasureDate() != null || StringUtils.hasText(input.getMeasureText())) {
            return "MEASURED";
        }
        if (input.getOpinionDate() != null) {
            return "OPINION_HEARD";
        }
        if (input.getImplementedDate() != null) {
            return "IMPLEMENTED";
        }
        if (input.getScheduledAt() != null) {
            return "SCHEDULED";
        }
        if (Integer.valueOf(1).equals(input.getRequestedFlag())) {
            return "REQUESTED";
        }
        if (Integer.valueOf(0).equals(input.getRequestedFlag())) {
            return "DECLINED";
        }
        if (input.getNotifiedWorkerDate() != null) {
            return "NOTIFIED";
        }
        return "BEFORE_NOTICE";
    }

    /**
     * 対象者が属する回のうち、基準日に合う回（#1431）。実施期間に基準日が入る回を優先し、
     * 無ければ期間の始まった最新の回、それも無ければ最も新しい年度の回。対象でなければ null。
     */
    private Long resolveStressRoundId(Long workerId, LocalDate reference) {
        LocalDate ref = reference == null ? today() : reference;
        List<StressCheckRound> rounds = new ArrayList<>();
        for (StressCheckTarget target : targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                .eq(StressCheckTarget::getTenantId, tenantId())
                .eq(StressCheckTarget::getWorkerId, workerId))) {
            StressCheckRound round = roundMapper.selectOne(new LambdaQueryWrapper<StressCheckRound>()
                    .eq(StressCheckRound::getTenantId, tenantId())
                    .eq(StressCheckRound::getId, target.getRoundId()));
            if (round != null && rounds.stream().noneMatch(r -> r.getId().equals(round.getId()))) {
                rounds.add(round);
            }
        }
        if (rounds.isEmpty()) {
            return null;
        }
        for (StressCheckRound round : rounds) {
            boolean fromOk = round.getPeriodFrom() == null || !ref.isBefore(round.getPeriodFrom());
            boolean toOk = round.getPeriodTo() == null || !ref.isAfter(round.getPeriodTo());
            if (fromOk && toOk && (round.getPeriodFrom() != null || round.getPeriodTo() != null)) {
                return round.getId();
            }
        }
        StressCheckRound started = null;
        for (StressCheckRound round : rounds) {
            if (round.getPeriodFrom() != null && !ref.isBefore(round.getPeriodFrom())
                    && (started == null || round.getPeriodFrom().isAfter(started.getPeriodFrom()))) {
                started = round;
            }
        }
        if (started != null) {
            return started.getId();
        }
        rounds.sort((a, b) -> {
            int yearA = a.getFiscalYear() == null ? 0 : a.getFiscalYear();
            int yearB = b.getFiscalYear() == null ? 0 : b.getFiscalYear();
            return yearA != yearB ? Integer.compare(yearB, yearA) : Long.compare(b.getId(), a.getId());
        });
        return rounds.get(0).getId();
    }

    /**
     * ストレスチェックの面接指導を回へ結び付ける（#1431）。他のきっかけでは回の番号を持たない。
     * 本文で指定された回は、本人が対象の回だけを受け付ける（自review同型漏れ。本人の申出と
     * 同じ規則で、対象でない回・他tenantの回へ報告の人数を数えさせない）。既存の結び付きを
     * そのまま残す保存は止めない（対象者行が後から消えても実施日の保存はできる）。
     */
    private void linkStressRound(DoctorInterview input, Long existingRoundId) {
        if (!"STRESS_CHECK".equals(input.getTriggerType())) {
            input.setStressRoundId(null);
            return;
        }
        if (input.getStressRoundId() != null
                && !input.getStressRoundId().equals(existingRoundId)
                && targetMapper.selectCount(new LambdaQueryWrapper<StressCheckTarget>()
                        .eq(StressCheckTarget::getTenantId, tenantId())
                        .eq(StressCheckTarget::getRoundId, input.getStressRoundId())
                        .eq(StressCheckTarget::getWorkerId, input.getWorkerId())) == 0) {
            throw notFound();
        }
        if (input.getStressRoundId() == null) {
            LocalDate reference = input.getRequestedDate() != null ? input.getRequestedDate()
                    : input.getImplementedDate();
            input.setStressRoundId(resolveStressRoundId(input.getWorkerId(), reference));
        }
    }

    /** 本人の申出。営業・マネージャーには知らせない。担当者だけに通知する。 */
    @Transactional(rollbackFor = Exception.class)
    public DoctorInterview requestOwnInterview(Long interviewId, String triggerType, Long stressRoundId) {
        HealthWorker own = ownWorker();
        if (own == null) {
            throw notFound();
        }
        // 番号の無い申出でも、知らせ済み（対象月・時間のある）の記録があれば
        // その記録へ申出を付ける。別の月・時間の無い記録を増やさない（#1476）。
        if (interviewId == null) {
            String trigger = "STRESS_CHECK".equals(triggerType) ? "STRESS_CHECK" : "LONG_HOURS";
            DoctorInterview notified = interviewMapper.selectOne(new LambdaQueryWrapper<DoctorInterview>()
                    .eq(DoctorInterview::getTenantId, tenantId())
                    .eq(DoctorInterview::getWorkerId, own.getId())
                    .eq(DoctorInterview::getTriggerType, trigger)
                    .in(DoctorInterview::getStatus, "BEFORE_NOTICE", "NOTIFIED")
                    .isNull(DoctorInterview::getImplementedDate)
                    // 古い月の記録へ今の申出を付けない（PR #1486 review 低2）。
                    // 対象月が無い記録（ストレスチェック・番号なしの長時間労働申出）はそのまま拾う
                    // （PR #1486 再レビュー 低1）。
                    .and(w -> w.isNull(DoctorInterview::getTargetMonth)
                            .or()
                            .ge(DoctorInterview::getTargetMonth,
                                    java.time.YearMonth.from(today()).minusMonths(2).atDay(1)))
                    .eq(stressRoundId != null, DoctorInterview::getStressRoundId, stressRoundId)
                    .orderByDesc(DoctorInterview::getTargetMonth)
                    .orderByDesc(DoctorInterview::getId).last("LIMIT 1"));
            if (notified != null) {
                interviewId = notified.getId();
            }
        }
        DoctorInterview interview;
        if (interviewId != null) {
            interview = requireInterview(interviewId);
            if (!own.getId().equals(interview.getWorkerId())) {
                throw notFound();
            }
            if (interview.getImplementedDate() != null
                    || Set.of("IMPLEMENTED", "OPINION_HEARD", "MEASURED").contains(interview.getStatus())) {
                throw BusinessException.of(400, "error.health.interviewAlreadyImplemented");
            }
            // 回と結び付いていないストレスチェックの記録は、申出の時点で結び付ける（#1431）。
            Long linkedRoundId = interview.getStressRoundId();
            if ("STRESS_CHECK".equals(interview.getTriggerType()) && linkedRoundId == null) {
                linkedRoundId = stressRoundId != null
                        && targetMapper.selectCount(new LambdaQueryWrapper<StressCheckTarget>()
                                .eq(StressCheckTarget::getTenantId, tenantId())
                                .eq(StressCheckTarget::getRoundId, stressRoundId)
                                .eq(StressCheckTarget::getWorkerId, own.getId())) > 0
                        ? stressRoundId : resolveStressRoundId(own.getId(), today());
            }
            boolean scheduled = "SCHEDULED".equals(interview.getStatus());
            if (Integer.valueOf(1).equals(interview.getRequestedFlag())
                    && (scheduled || "REQUESTED".equals(interview.getStatus()))) {
                // 既に申し出済み。押すたびに通知・監査を増やさない。
                // 回と結び付いていない既存記録だけは、ここで結び付ける（#1431）。
                if (linkedRoundId != null && interview.getStressRoundId() == null) {
                    interviewMapper.update(null, new UpdateWrapper<DoctorInterview>()
                            .eq("id", interview.getId()).eq("tenant_id", tenantId())
                            .set("stress_round_id", linkedRoundId)
                            .set("updated_at", LocalDateTime.now(clock)));
                    return requireInterview(interviewId);
                }
                return interview;
            }
            // 日程が決まっている面接は、希望と申出日だけを記録して状態は戻さない。
            // 版を上げて、担当者が開いたままの古い窓の保存が申出を消さないようにする（#1402）。
            if (interviewMapper.update(null, new UpdateWrapper<DoctorInterview>()
                    .eq("id", interview.getId()).eq("tenant_id", tenantId())
                    .set("requested_flag", 1)
                    .set("requested_date", scheduled && interview.getRequestedDate() != null
                            ? interview.getRequestedDate() : today())
                    .set(!scheduled, "status", "REQUESTED")
                    .set(linkedRoundId != null, "stress_round_id", linkedRoundId)
                    .setSql("version = version + 1")
                    .set("updated_at", LocalDateTime.now(clock))) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            interview = requireInterview(interviewId);
        } else {
            // 同じきっかけで未対応の申出が既にあれば増やさない（押すたびに申込みが増えるのを防ぐ）
            String requestedTrigger = "STRESS_CHECK".equals(triggerType) ? "STRESS_CHECK" : "LONG_HOURS";
            // 回の番号が送られなくても本人の対象の回へ結び付ける（#1431）。送られた回は
            // 本人が対象の回だけを受け付ける（他事業場の回へ数えさせない）。
            Long linkedRoundId = null;
            if ("STRESS_CHECK".equals(requestedTrigger)) {
                if (stressRoundId != null) {
                    Long inRound = targetMapper.selectCount(new LambdaQueryWrapper<StressCheckTarget>()
                            .eq(StressCheckTarget::getTenantId, tenantId())
                            .eq(StressCheckTarget::getRoundId, stressRoundId)
                            .eq(StressCheckTarget::getWorkerId, own.getId()));
                    if (inRound == null || inRound == 0) {
                        throw notFound();
                    }
                    linkedRoundId = stressRoundId;
                } else {
                    linkedRoundId = resolveStressRoundId(own.getId(), today());
                }
            }
            DoctorInterview existing = interviewMapper.selectOne(new LambdaQueryWrapper<DoctorInterview>()
                    .eq(DoctorInterview::getTenantId, tenantId())
                    .eq(DoctorInterview::getWorkerId, own.getId())
                    .eq(DoctorInterview::getTriggerType, requestedTrigger)
                    // 回ごとに分ける。翌年度の申出を前年度の未対応の記録に吸収させない（#1431）。
                    .eq(linkedRoundId != null, DoctorInterview::getStressRoundId, linkedRoundId)
                    .isNull(linkedRoundId == null, DoctorInterview::getStressRoundId)
                    .eq(DoctorInterview::getRequestedFlag, 1)
                    .in(DoctorInterview::getStatus, "REQUESTED", "SCHEDULED")
                    .orderByAsc(DoctorInterview::getId).last("LIMIT 1"));
            if (existing != null) {
                return existing;
            }
            // ストレスチェックの申出は、申し出た人だけを登録する（高ストレスの一覧は作らない）。
            interview = new DoctorInterview();
            interview.setTenantId(tenantId());
            interview.setWorkerId(own.getId());
            interview.setTriggerType(requestedTrigger);
            interview.setStressRoundId(linkedRoundId);
            interview.setRequestedFlag(1);
            interview.setRequestedDate(today());
            interview.setStatus("REQUESTED");
            interviewMapper.insert(interview);
        }
        // 申出が消えた後・希望しないにした後の申出は新しい申出として知らせる。
        // 鍵に申出日と版を入れ、同じ記録への再申出でも重複よけに当たらないようにする（#1403）。
        notifyOfficers("health-interview-requested:" + interview.getId()
                + ":" + interview.getRequestedDate()
                + ":" + (interview.getVersion() == null ? 0 : interview.getVersion()));
        audit("HEALTH_INTERVIEW_REQUESTED", "DOCTOR_INTERVIEW", interview.getId());
        return interview;
    }

    // ------------------------------------------------------------------
    // #1263 ストレスチェック
    // ------------------------------------------------------------------

    private LocalDate smallWorkplaceMandatoryFrom() {
        try {
            return LocalDate.parse(config("health.stress-check.small-workplace-mandatory-from", "2028-04-01"));
        } catch (RuntimeException e) {
            return LocalDate.of(2028, 4, 1);
        }
    }

    public List<HealthDtos.StressRoundView> stressRounds() {
        require(STRESS_VIEW);
        return roundMapper.selectList(new LambdaQueryWrapper<StressCheckRound>()
                        .eq(StressCheckRound::getTenantId, tenantId())
                        .orderByDesc(StressCheckRound::getFiscalYear).orderByAsc(StressCheckRound::getId))
                .stream().map(round -> stressRoundView(round, false)).toList();
    }

    public StressCheckRound requireRound(Long id) {
        StressCheckRound round = id == null ? null : roundMapper.selectOne(
                new LambdaQueryWrapper<StressCheckRound>().eq(StressCheckRound::getId, id)
                        .eq(StressCheckRound::getTenantId, tenantId()));
        if (round == null) {
            throw notFound();
        }
        return round;
    }

    private List<String> missingStressSteps(StressCheckRound round) {
        List<String> missing = new ArrayList<>();
        if (round.getPolicyNotifiedDate() == null) {
            missing.add("POLICY_NOTIFIED");
        }
        if (round.getOpinionHeardDate() == null || !StringUtils.hasText(round.getOpinionMethod())) {
            missing.add("OPINION_HEARD");
        }
        if (round.getRuleNotifiedDate() == null) {
            missing.add("RULE_NOTIFIED");
        }
        if (!StringUtils.hasText(round.getVendorName())
                || !StringUtils.hasText(round.getImplementerName())
                || !StringUtils.hasText(round.getImplementerQualification())) {
            missing.add("VENDOR_AND_IMPLEMENTER");
        }
        return missing;
    }

    private HealthDtos.StressRoundView stressRoundView(StressCheckRound round, boolean withTargets) {
        LaborWorkplace workplace = workplaceMapper.selectById(round.getWorkplaceId());
        List<StressCheckTarget> targets = withTargets
                ? targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                        .eq(StressCheckTarget::getTenantId, tenantId())
                        .eq(StressCheckTarget::getRoundId, round.getId()))
                : List.of();
        // 対象者名は1人ずつ引かずまとめて読む（#1484）。
        Map<Long, String> names = new LinkedHashMap<>();
        List<Long> onLeaveWorkerIds = List.of();
        if (!targets.isEmpty()) {
            Set<Long> workerIds = targets.stream().map(StressCheckTarget::getWorkerId)
                    .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
            Map<Long, HealthWorker> workerMap = workerIds.isEmpty() ? Map.of()
                    : workerMapper.selectBatchIds(workerIds).stream()
                    .filter(w -> tenantId().equals(w.getTenantId()))
                    .collect(Collectors.toMap(HealthWorker::getId, w -> w, (a, b) -> a));
            for (StressCheckTarget target : targets) {
                HealthWorker worker = workerMap.get(target.getWorkerId());
                if (worker != null) {
                    names.put(worker.getId(), worker.getDisplayName());
                }
            }
            Set<Long> onLeave = onLeaveEngineerIds(workerMap.values());
            onLeaveWorkerIds = workerMap.values().stream().filter(w -> isOnLeave(w, onLeave))
                    .map(HealthWorker::getId).toList();
        }
        List<StressCheckGroupAnalysis> analyses = withTargets
                ? groupAnalysisMapper.selectList(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                        .eq(StressCheckGroupAnalysis::getRoundId, round.getId()))
                : List.of();
        boolean reportRequired = workplace != null && workplace.getConfirmedHeadcount() != null
                && workplace.getConfirmedHeadcount() >= 50;
        // 閲覧者の一覧（#1428）と、自分が開ける集団分析（#1430。開けないリンクを出さない）。
        List<HealthDtos.GroupViewerView> viewers = new ArrayList<>();
        List<Long> openable = new ArrayList<>();
        if (withTargets && !analyses.isEmpty()) {
            List<Long> analysisIds = analyses.stream().map(StressCheckGroupAnalysis::getId).toList();
            List<StressCheckGroupViewer> viewerRows = groupViewerMapper.selectList(
                    new LambdaQueryWrapper<StressCheckGroupViewer>()
                            .eq(StressCheckGroupViewer::getTenantId, tenantId())
                            .in(StressCheckGroupViewer::getAnalysisId, analysisIds)
                            .orderByAsc(StressCheckGroupViewer::getAnalysisId)
                            .orderByAsc(StressCheckGroupViewer::getId));
            Set<Long> viewerUserIds = viewerRows.stream().map(StressCheckGroupViewer::getUserId)
                    .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
            Map<Long, SysUser> viewerUsers = viewerUserIds.isEmpty() ? Map.of()
                    : sysUserMapper.selectBatchIds(viewerUserIds).stream()
                    .filter(u -> tenantId().equals(u.getTenantId()))
                    .collect(Collectors.toMap(SysUser::getId, u -> u, (a, b) -> a));
            for (StressCheckGroupViewer viewer : viewerRows) {
                SysUser viewerUser = viewerUsers.get(viewer.getUserId());
                viewers.add(new HealthDtos.GroupViewerView(viewer.getAnalysisId(), viewer.getUserId(),
                        viewerUser == null ? null
                                : StringUtils.hasText(viewerUser.getRealName())
                                        ? viewerUser.getRealName() : viewerUser.getUsername(),
                        viewer.getExpiresOn()));
            }
            if (allowed(CHECKUP_VIEW)) {
                analyses.stream().filter(a -> a.getDocumentId() != null)
                        .forEach(a -> openable.add(a.getId()));
            } else if (SecurityUtils.currentUserId() != null) {
                for (HealthDtos.GroupViewerView viewer : viewers) {
                    if (viewer.userId().equals(SecurityUtils.currentUserId())
                            && viewer.expiresOn() != null && !viewer.expiresOn().isBefore(today())
                            && analyses.stream().anyMatch(a -> a.getId().equals(viewer.analysisId())
                                    && a.getDocumentId() != null)) {
                        openable.add(viewer.analysisId());
                    }
                }
            }
        }
        return new HealthDtos.StressRoundView(round,
                workplace == null ? null : workplace.getName(),
                HealthRules.stressObligation(
                        workplace == null ? null : workplace.getConfirmedHeadcount(),
                        today(), smallWorkplaceMandatoryFrom()),
                reportRequired, missingStressSteps(round), targets, names, onLeaveWorkerIds, analyses, viewers, openable);
    }

    public HealthDtos.StressRoundView stressRoundDetail(Long id) {
        require(STRESS_VIEW);
        StressCheckRound round = requireRound(id);
        logAccess(null, "STRESS_CHECK", "VIEW");
        return stressRoundView(round, true);
    }

    @Transactional(rollbackFor = Exception.class)
    public StressCheckRound saveStressRound(StressCheckRound input, MultipartFile ruleFile) {
        require(STRESS_EDIT);
        if (input == null || input.getWorkplaceId() == null || input.getFiscalYear() == null) {
            throw BusinessException.of(400, "error.health.stressRoundInvalid");
        }
        if (input.getFiscalYear() < 1900 || input.getFiscalYear() > 2200) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "fiscalYear");
        }
        // 列の長さを超える入力はDBで500になる前に項目名つき400で断る（#1437）。
        requireFieldMaxLength("health.field.opinionMethod", input.getOpinionMethod(), 200);
        requireFieldMaxLength("health.field.vendor", input.getVendorName(), 300);
        requireFieldMaxLength("health.field.implementer", input.getImplementerName(), 200);
        requireFieldMaxLength("health.field.qualification", input.getImplementerQualification(), 100);
        requireFieldMaxLength("health.field.resultCustodian", input.getResultCustodian(), 300);
        requireFieldMaxLength("health.field.status", input.getStatus(), 20);
        requireWorkplace(input.getWorkplaceId());
        // 実施期間の前後が逆のまま保存しない（#1433）。本人の画面にもそのまま出てしまう。
        if (input.getPeriodFrom() != null && input.getPeriodTo() != null
                && input.getPeriodFrom().isAfter(input.getPeriodTo())) {
            throw BusinessException.of(400, "error.health.stressPeriodReversed");
        }
        // 終わった日は次回の起算。未来の日を終わった日にしない（#1432）。
        if ("FINISHED".equals(input.getStatus()) && input.getFinishedDate() != null
                && input.getFinishedDate().isAfter(today())) {
            throw BusinessException.of(400, "error.health.finishedDateFuture");
        }
        input.setTenantId(tenantId());
        // 同じ事業場・年度の回は1つだけ（#1417）。DBの一意制約で500にせず409で断る。
        Long duplicate = roundMapper.selectCount(new LambdaQueryWrapper<StressCheckRound>()
                .eq(StressCheckRound::getTenantId, tenantId())
                .eq(StressCheckRound::getWorkplaceId, input.getWorkplaceId())
                .eq(StressCheckRound::getFiscalYear, input.getFiscalYear())
                .ne(input.getId() != null, StressCheckRound::getId, input.getId()));
        if (duplicate != null && duplicate > 0) {
            throw BusinessException.of(409, "error.health.stressRoundDuplicate");
        }
        // 規程文書の番号は画面から受け取らない（高4）。
        input.setRuleDocumentId(null);
        StressCheckRound existing = input.getId() == null ? null : requireRound(input.getId());
        if (input.getStatus() == null) {
            input.setStatus(existing == null || existing.getStatus() == null
                    ? "PLANNING" : existing.getStatus());
        }
        // 状態は正規の語だけを受け付け、順番を飛び越えさせない（#1438）。
        // 新規は必ず計画中から始め、計画中→実施中→終了の順にだけ進める。
        // 逆戻り（終了→実施中など）も受け付けない。修正前に決まりに無い語で
        // 保存された既存行は、計画中として扱い、正規の状態へ戻せるようにする。
        if (!STRESS_ROUND_STATUSES.contains(input.getStatus())) {
            throw BusinessException.of(400, "error.health.stressStatusInvalid");
        }
        String currentStatus = existing == null ? null
                : existing.getStatus() != null && STRESS_ROUND_STATUSES.contains(existing.getStatus())
                        ? existing.getStatus() : "PLANNING";
        boolean transitionAllowed = existing == null
                ? "PLANNING".equals(input.getStatus())
                : input.getStatus().equals(currentStatus)
                        || ("PLANNING".equals(currentStatus) && "IN_PROGRESS".equals(input.getStatus()))
                        || ("IN_PROGRESS".equals(currentStatus) && "FINISHED".equals(input.getStatus()));
        if (!transitionAllowed) {
            // 手順未了のまま実施中へ進もうとした場合は、従来どおり
            // 足りない手順があることを知らせる（新規・更新とも）。
            if ("IN_PROGRESS".equals(input.getStatus()) && !missingStressSteps(input).isEmpty()) {
                throw BusinessException.of(400, "error.health.stressStepsIncomplete");
            }
            throw BusinessException.of(400, "error.health.stressStatusTransitionInvalid");
        }
        // 実施中・終了の回は、実施前の手順がそろっていることが前提。
        // 終了への遷移や、実施中・終了のまま手順を空に戻す保存も止める。
        if (!"PLANNING".equals(input.getStatus()) && !missingStressSteps(input).isEmpty()) {
            throw BusinessException.of(400, "error.health.stressStepsIncomplete");
        }
        // 報告提出日は専用の記録経路で入れる派生値。保存の本文からは
        // 新規・更新とも受け取らず、既存値をそのまま引き継ぐ（#1438）。
        input.setReportSubmittedDate(existing == null ? null : existing.getReportSubmittedDate());
        // 終わった日は次回の起算。終了へ進んだ日は当日で、終了後の編集では
        // 実際に終わった日へ直せる（空なら既存値を保つ）。終了でなければ持たない。
        if ("FINISHED".equals(input.getStatus())) {
            // 終了への遷移日は当日。終了後の編集では実際に終わった日へ直せる（#1432）。
            input.setFinishedDate("FINISHED".equals(currentStatus)
                    ? input.getFinishedDate() != null ? input.getFinishedDate()
                            : existing.getFinishedDate() != null ? existing.getFinishedDate() : today()
                    : today());
        } else {
            input.setFinishedDate(null);
        }
        if (existing != null && input.getVersion() != null
                && !input.getVersion().equals(existing.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (ruleFile != null && !ruleFile.isEmpty()) {
            input.setRuleDocumentId(registerHealthDocument("HEALTH_STRESS_RULE", ruleFile, null));
        }
        if (input.getId() == null) {
            if ("FINISHED".equals(input.getStatus())) {
                if (input.getFinishedDate() == null) {
                    input.setFinishedDate(today());
                }
            } else {
                input.setFinishedDate(null);
            }
            try {
                roundMapper.insert(input);
            } catch (DuplicateKeyException e) {
                // 同時保存で事前確認をすり抜けても500にしない（#1417）。
                throw BusinessException.withCause(409, "error.health.stressRoundDuplicate", e);
            }
        } else {
            if (input.getRuleDocumentId() == null) {
                input.setRuleDocumentId(existing.getRuleDocumentId());
            }
            input.setVersion(existing.getVersion());
            int updated;
            try {
                updated = roundMapper.updateById(input);
            } catch (DuplicateKeyException e) {
                throw BusinessException.withCause(409, "error.health.stressRoundDuplicate", e);
            }
            if (updated != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            disposeReplacedHealthDocument(existing.getRuleDocumentId(), input.getRuleDocumentId(),
                    "HEALTH_STRESS_RULE", input.getId());
        }
        audit("HEALTH_STRESS_ROUND_SAVED", "STRESS_CHECK_ROUND", input.getId());
        return input;
    }

    /** 対象者を確定する（#1260 の判定。2回押しても増えない）。 */
    @Transactional(rollbackFor = Exception.class)
    public int confirmStressTargets(Long roundId) {
        require(STRESS_EDIT);
        StressCheckRound round = requireRound(roundId);
        int created = 0;
        for (HealthDtos.WorkerView view : workers(round.getWorkplaceId())) {
            if (!"ELIGIBLE".equals(view.stressEligibility())) {
                continue;
            }
            Long existing = targetMapper.selectCount(new LambdaQueryWrapper<StressCheckTarget>()
                    .eq(StressCheckTarget::getTenantId, tenantId())
                    .eq(StressCheckTarget::getRoundId, roundId)
                    .eq(StressCheckTarget::getWorkerId, view.worker().getId()));
            if (existing != null && existing > 0) {
                continue;
            }
            StressCheckTarget target = new StressCheckTarget();
            target.setTenantId(tenantId());
            target.setRoundId(roundId);
            target.setWorkerId(view.worker().getId());
            target.setTargetReason(view.stressReason());
            target.setReminderCount(0);
            targetMapper.insert(target);
            created++;
        }
        audit("HEALTH_STRESS_TARGETS_CONFIRMED", "STRESS_CHECK_ROUND", roundId);
        return created;
    }

    /** 案内する。受けていない人への案内は上限まで。強制する文にしない。 */
    @Transactional(rollbackFor = Exception.class)
    public HealthDtos.StressInviteResult inviteStressTargets(Long roundId, boolean reminderOnly) {
        require(STRESS_EDIT);
        StressCheckRound round = requireRound(roundId);
        if (!missingStressSteps(round).isEmpty()) {
            throw BusinessException.of(400, "error.health.stressStepsIncomplete");
        }
        int limit = configInt("health.stress-check.reminder-limit", 2);
        int sent = 0;
        int skippedAtLimit = 0;
        int skippedNoAccount = 0;
        for (StressCheckTarget target : targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                .eq(StressCheckTarget::getTenantId, tenantId())
                .eq(StressCheckTarget::getRoundId, roundId))) {
            boolean taken = Integer.valueOf(1).equals(target.getTakenFlag());
            if (taken) {
                continue;
            }
            if (reminderOnly) {
                if (target.getInvitedDate() == null) {
                    continue;
                }
            } else if (target.getInvitedDate() != null) {
                // 「受検を案内」を押し直しても、既に届いている人へ再案内せず回数も増やさない（#1488）。
                continue;
            }
            int reminderCount = target.getReminderCount() == null ? 0 : target.getReminderCount();
            if (target.getInvitedDate() != null && reminderCount >= limit) {
                skippedAtLimit++;
                continue;
            }
            HealthWorker worker = workerMapper.selectById(target.getWorkerId());
            LocalDate retiredAt = effectiveRetirementDate(worker, engineerFor(worker));
            if (retiredAt != null && retiredAt.isBefore(today())) {
                continue;
            }
            // 対象者に利用者が入っていなくても要員とアカウントの紐付けから探す（#1412）。
            // 届け先が無ければ案内日・回数を進めず、送った人数にも数えない。
            Long userId = resolveWorkerUserId(worker);
            if (userId == null || !isActiveTenantUser(userId)) {
                skippedNoAccount++;
                continue;
            }
            // 最初の案内と再案内で重複防止keyを分ける（#1418）。同じkeyだと
            // 1回目の再案内が重複として捨てられ、回数だけ増えていた。
            String kind = target.getInvitedDate() == null
                    ? "initial" : "reminder:" + (reminderCount + 1);
            notifyGeneric(userId,
                    "health-stress-invite:" + roundId + ":" + target.getId() + ":" + kind,
                    NotificationLinks.PROFILE_HEALTH);
            UpdateWrapper<StressCheckTarget> update = new UpdateWrapper<StressCheckTarget>()
                    .eq("id", target.getId()).eq("tenant_id", tenantId())
                    .set("updated_at", LocalDateTime.now(clock));
            if (target.getInvitedDate() == null) {
                update.set("invited_date", today());
            } else {
                update.set("reminder_count", reminderCount + 1);
            }
            targetMapper.update(null, update);
            sent++;
        }
        audit("HEALTH_STRESS_INVITED", "STRESS_CHECK_ROUND", roundId);
        return new HealthDtos.StressInviteResult(sent, skippedAtLimit, limit, skippedNoAccount);
    }

    /**
     * 受検状況のCSV（受けた・受けていないだけ）。知らない列が1つでもあれば
     * ファイル全体を拒み、中身を保存も log への出力もしない。
     * 悪い行・列は行番号と列名で知らせる（#1374・#1426）。空・見出しだけは
     * 「許可されていない列」ではなく中身が無いと知らせる。
     */
    private record ParsedStressCsvRow(Long workerId, String workerName, int taken,
                                      LocalDate takenDate, Integer existingTakenFlag,
                                      LocalDate existingTakenDate) {
    }

    private List<ParsedStressCsvRow> parseStressCsv(Long roundId, String csvText) {
        require(STRESS_EDIT);
        StressCheckRound round = requireRound(roundId);
        if (csvText != null && csvText.indexOf('\uFFFD') >= 0) {
            throw BusinessException.of(400, "error.health.csvEncoding");
        }
        List<CsvRow> rows = parseCsvRows(csvText);
        if (rows.size() < 2) {
            throw BusinessException.of(400, "error.health.csvEmpty");
        }
        List<String> allowed = List.of("worker_id", "taken", "taken_date");
        List<String> header = rows.get(0).cells().stream().map(String::trim).toList();
        Set<String> seenColumns = new LinkedHashSet<>();
        for (String column : header) {
            if (!allowed.contains(column) || !seenColumns.add(column)) {
                throw BusinessException.of(400, "error.health.csvUnknownColumnDetail", column);
            }
        }
        for (String requiredColumn : allowed) {
            if (!seenColumns.contains(requiredColumn)) {
                throw BusinessException.of(400, "error.health.csvMissingColumnDetail", requiredColumn);
            }
        }
        List<ParsedStressCsvRow> parsed = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        for (int i = 1; i < rows.size(); i++) {
            int rowNumber = rows.get(i).rowNumber();
            List<String> row = rows.get(i).cells();
            if (row.stream().allMatch(v -> v == null || v.isBlank())) {
                continue;
            }
            if (row.size() != header.size()) {
                throw BusinessException.of(400, "error.health.csvRowInvalid", rowNumber);
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (int c = 0; c < header.size(); c++) {
                values.put(header.get(c), row.get(c).trim());
            }
            Long workerId;
            try {
                workerId = Long.valueOf(values.get("worker_id"));
            } catch (RuntimeException e) {
                throw BusinessException.of(400, "error.health.csvColumnValueInvalid",
                        rowNumber, "worker_id");
            }
            if (!seen.add(workerId)) {
                throw BusinessException.of(400, "error.health.csvDuplicateWorkerDetail",
                        rowNumber, workerId);
            }
            String taken = values.get("taken");
            if (!"1".equals(taken) && !"0".equals(taken)) {
                throw BusinessException.of(400, "error.health.csvColumnValueInvalid",
                        rowNumber, "taken");
            }
            LocalDate takenDate = null;
            if (StringUtils.hasText(values.get("taken_date"))) {
                try {
                    takenDate = LocalDate.parse(values.get("taken_date"));
                } catch (RuntimeException e) {
                    throw BusinessException.of(400, "error.health.csvColumnValueInvalid",
                            rowNumber, "taken_date");
                }
            }
            // あり得ない受検日をそのまま入れない（#1426）。受検済みは再案内と報告の人数に関わる。
            if ("1".equals(taken) && takenDate == null) {
                throw BusinessException.of(400, "error.health.stressCsvTakenDateRequired", rowNumber);
            }
            if ("0".equals(taken) && takenDate != null) {
                throw BusinessException.of(400, "error.health.stressCsvTakenDateNotAllowed", rowNumber);
            }
            if (takenDate != null && takenDate.isAfter(today())) {
                throw BusinessException.of(400, "error.health.stressCsvTakenDateFuture", rowNumber);
            }
            if (takenDate != null && ((round.getPeriodFrom() != null
                    && takenDate.isBefore(round.getPeriodFrom()))
                    || (round.getPeriodTo() != null && takenDate.isAfter(round.getPeriodTo())))) {
                throw BusinessException.of(400, "error.health.stressCsvTakenDateOutsidePeriod", rowNumber);
            }
            // 別の事業場・対象外の人が混ざっていたら全体を拒む。
            StressCheckTarget target = targetMapper.selectOne(new LambdaQueryWrapper<StressCheckTarget>()
                    .eq(StressCheckTarget::getTenantId, tenantId())
                    .eq(StressCheckTarget::getRoundId, roundId)
                    .eq(StressCheckTarget::getWorkerId, workerId));
            if (target == null) {
                throw BusinessException.of(400, "error.health.csvWorkerNotInRoundDetail",
                        rowNumber, workerId);
            }
            HealthWorker worker = workerMapper.selectById(workerId);
            parsed.add(new ParsedStressCsvRow(workerId,
                    worker == null ? null : worker.getDisplayName(),
                    Integer.parseInt(taken), takenDate,
                    target.getTakenFlag(), target.getTakenDate()));
        }
        if (parsed.isEmpty()) {
            throw BusinessException.of(400, "error.health.csvEmpty");
        }
        return parsed;
    }

    /** 取込み前の確認（#1374）。検証だけ行い、1件も入れない。 */
    public HealthDtos.StressCsvPreview previewStressCsv(Long roundId, String csvText) {
        return new HealthDtos.StressCsvPreview(parseStressCsv(roundId, csvText).stream()
                .map(row -> new HealthDtos.StressCsvPreviewRow(row.workerId(), row.workerName(),
                        row.taken(), row.takenDate(), row.existingTakenFlag(),
                        row.existingTakenDate()))
                .toList());
    }

    @Transactional(rollbackFor = Exception.class)
    public HealthDtos.CsvImportResult importStressCsv(Long roundId, String csvText) {
        List<ParsedStressCsvRow> parsed = parseStressCsv(roundId, csvText);
        for (ParsedStressCsvRow row : parsed) {
            targetMapper.update(null, new UpdateWrapper<StressCheckTarget>()
                    .eq("tenant_id", tenantId()).eq("round_id", roundId)
                    .eq("worker_id", row.workerId())
                    .set("taken_flag", row.taken()).set("taken_date", row.takenDate())
                    .set("updated_at", LocalDateTime.now(clock)));
        }
        audit("HEALTH_STRESS_CSV_IMPORTED", "STRESS_CHECK_ROUND", roundId);
        return new HealthDtos.CsvImportResult(parsed.size());
    }

    @Transactional(rollbackFor = Exception.class)
    public StressCheckGroupAnalysis saveGroupAnalysis(StressCheckGroupAnalysis input, MultipartFile file) {
        require(STRESS_EDIT);
        if (input == null || input.getRoundId() == null || !StringUtils.hasText(input.getGroupName())) {
            throw BusinessException.of(400, "error.health.groupAnalysisInvalid");
        }
        requireFieldMaxLength("health.field.groupName", input.getGroupName(), 300);
        requireFieldMaxLength("health.field.improvementNote", input.getImprovementNote(), 10000);
        requireRound(input.getRoundId());
        if (!HealthRules.groupAnalysisAllowed(input.getTakenCount())) {
            throw BusinessException.of(400, "error.health.groupTooSmall");
        }
        // 属する実施回は後から変えられない（#1438同型）。付け替えると
        // 別の回の集団分析として、閲覧権を持つ人へ出てしまう。
        StressCheckGroupAnalysis existingGroup = input.getId() == null ? null
                : groupAnalysisMapper.selectOne(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getId, input.getId())
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId()));
        if (input.getId() != null && existingGroup == null) {
            throw notFound();
        }
        if (existingGroup != null && !existingGroup.getRoundId().equals(input.getRoundId())) {
            throw BusinessException.of(400, "error.health.groupRoundImmutable");
        }
        input.setTenantId(tenantId());
        // 文書番号は画面から受け取らない（高4）。他人の健診文書の番号を
        // 入れて集団分析経由で開く経路を断つ。
        input.setDocumentId(null);
        if (file != null && !file.isEmpty()) {
            input.setDocumentId(registerHealthDocument("HEALTH_STRESS_GROUP", file, null));
        }
        if (input.getId() == null) {
            groupAnalysisMapper.insert(input);
        } else {
            StressCheckGroupAnalysis existing = existingGroup;
            if (input.getDocumentId() == null) {
                input.setDocumentId(existing.getDocumentId());
            }
            if (input.getVersion() != null && !input.getVersion().equals(existing.getVersion())) {

                throw BusinessException.of(409, "error.common.optimisticLock");
            }

            input.setVersion(existing.getVersion());
            if (groupAnalysisMapper.updateById(input) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            disposeReplacedHealthDocument(existing.getDocumentId(), input.getDocumentId(),
                    "HEALTH_STRESS_GROUP", input.getId());
        }
        audit("HEALTH_STRESS_GROUP_SAVED", "STRESS_CHECK_GROUP", input.getId());
        return input;
    }

    @Transactional(rollbackFor = Exception.class)
    public StressCheckGroupViewer grantGroupViewer(Long analysisId, Long userId, LocalDate expiresOn) {
        require(STRESS_EDIT);
        if (expiresOn == null || expiresOn.isBefore(today()) || userId == null) {
            throw BusinessException.of(400, "error.health.groupViewerInvalid");
        }
        // 自分自身への閲覧権の付与は断る（高4）。集団分析の担当者が
        // 自分で自分に開く権限を作れないようにする。
        if (userId.equals(SecurityUtils.currentUserId())) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        StressCheckGroupAnalysis analysis = groupAnalysisMapper.selectOne(
                new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getId, analysisId)
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId()));
        SysUser viewerUser = sysUserMapper.selectById(userId);
        if (analysis == null || viewerUser == null || !tenantId().equals(viewerUser.getTenantId())) {
            throw notFound();
        }
        // 同じ人への指名し直しは期限の変更として受ける（#1427）。一意制約で500にしない。
        // 期限が切れた行も残るため、切れた後の指名し直しもここで期限を更新する。
        StressCheckGroupViewer viewer = groupViewerMapper.selectOne(
                new LambdaQueryWrapper<StressCheckGroupViewer>()
                        .eq(StressCheckGroupViewer::getTenantId, tenantId())
                        .eq(StressCheckGroupViewer::getAnalysisId, analysisId)
                        .eq(StressCheckGroupViewer::getUserId, userId));
        if (viewer != null) {
            if (groupViewerMapper.update(null, new UpdateWrapper<StressCheckGroupViewer>()
                    .eq("id", viewer.getId()).eq("tenant_id", tenantId())
                    .set("expires_on", expiresOn)
                    .setSql("version = version + 1")
                    .set("updated_at", LocalDateTime.now(clock))) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            viewer.setExpiresOn(expiresOn);
        } else {
            viewer = new StressCheckGroupViewer();
            viewer.setTenantId(tenantId());
            viewer.setAnalysisId(analysisId);
            viewer.setUserId(userId);
            viewer.setExpiresOn(expiresOn);
            try {
                groupViewerMapper.insert(viewer);
            } catch (DuplicateKeyException e) {
                // 同時指名で事前確認をすり抜けても500にせず、期限の更新として受ける。
                StressCheckGroupViewer raced = groupViewerMapper.selectOne(
                        new LambdaQueryWrapper<StressCheckGroupViewer>()
                                .eq(StressCheckGroupViewer::getTenantId, tenantId())
                                .eq(StressCheckGroupViewer::getAnalysisId, analysisId)
                                .eq(StressCheckGroupViewer::getUserId, userId));
                if (raced == null) {
                    throw BusinessException.withCause(409, "error.common.optimisticLock", e);
                }
                groupViewerMapper.update(null, new UpdateWrapper<StressCheckGroupViewer>()
                        .eq("id", raced.getId()).eq("tenant_id", tenantId())
                        .set("expires_on", expiresOn)
                        .setSql("version = version + 1")
                        .set("updated_at", LocalDateTime.now(clock)));
                viewer = raced;
                viewer.setExpiresOn(expiresOn);
            }
        }
        audit("HEALTH_STRESS_GROUP_VIEWER_GRANTED", "STRESS_CHECK_GROUP", analysisId);
        // 指名されたことが分かるように知らせる（#1429）。内容は入れず、入口は自分の健康画面。
        // 期限を変えた指名し直しでも届くよう、鍵に期限を入れる。
        notifyGeneric(userId, "health-stress-group-viewer:" + analysisId + ":" + userId
                        + ":" + viewer.getId() + ":" + expiresOn,
                NotificationLinks.PROFILE_HEALTH);
        return viewer;
    }

    /** 集団分析の閲覧者の指名を取り消す（#1428）。間違えた指名を期限まで残さない。 */
    @Transactional(rollbackFor = Exception.class)
    public void revokeGroupViewer(Long analysisId, Long userId) {
        require(STRESS_EDIT);
        StressCheckGroupViewer viewer = analysisId == null || userId == null ? null
                : groupViewerMapper.selectOne(new LambdaQueryWrapper<StressCheckGroupViewer>()
                        .eq(StressCheckGroupViewer::getTenantId, tenantId())
                        .eq(StressCheckGroupViewer::getAnalysisId, analysisId)
                        .eq(StressCheckGroupViewer::getUserId, userId));
        if (viewer == null) {
            throw notFound();
        }
        if (groupViewerMapper.deletePhysically(viewer.getId(), tenantId()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        audit("HEALTH_STRESS_GROUP_VIEWER_REVOKED", "STRESS_CHECK_GROUP", analysisId);
        notifyGeneric(userId, "health-stress-group-viewer-revoked:" + analysisId + ":" + userId
                        + ":" + viewer.getId(),
                NotificationLinks.PROFILE_HEALTH);
    }

    /** 集団分析ファイルは health-officer と、選ばれた人（期限付き）だけ。 */
    public InputStream openGroupAnalysisDocument(Long analysisId) {
        StressCheckGroupAnalysis analysis = groupAnalysisMapper.selectOne(
                new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getId, analysisId)
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId()));
        if (analysis == null || analysis.getDocumentId() == null) {
            throw notFound();
        }
        boolean allowed = allowed(CHECKUP_VIEW);
        if (!allowed) {
            Long userId = SecurityUtils.currentUserId();
            allowed = userId != null && groupViewerMapper.selectCount(
                    new LambdaQueryWrapper<StressCheckGroupViewer>()
                            .eq(StressCheckGroupViewer::getTenantId, tenantId())
                            .eq(StressCheckGroupViewer::getAnalysisId, analysisId)
                            .eq(StressCheckGroupViewer::getUserId, userId)
                            .ge(StressCheckGroupViewer::getExpiresOn, today())) > 0;
        }
        if (!allowed) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        return openHealthDocument(analysis.getDocumentId(), null, "GROUP_ANALYSIS");
    }

    @Transactional(rollbackFor = Exception.class)
    public void attachGroupAnalysisDocument(Long analysisId, MultipartFile file) {
        require(STRESS_EDIT);
        StressCheckGroupAnalysis analysis = groupAnalysisMapper.selectOne(
                new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getId, analysisId)
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId()));
        if (analysis == null) {
            throw notFound();
        }
        Long documentId = registerHealthDocument("HEALTH_STRESS_GROUP", file, null);
        groupAnalysisMapper.update(null, new UpdateWrapper<StressCheckGroupAnalysis>()
                .eq("id", analysisId).eq("tenant_id", tenantId())
                .set("document_id", documentId).set("updated_at", LocalDateTime.now(clock)));
        disposeReplacedHealthDocument(analysis.getDocumentId(), documentId,
                "HEALTH_STRESS_GROUP", analysisId);
        audit("HEALTH_STRESS_GROUP_DOCUMENT_SAVED", "STRESS_CHECK_GROUP", analysisId);
    }

    public HealthDtos.StressReportView stressReport(Long roundId) {
        require(STRESS_VIEW);
        StressCheckRound round = requireRound(roundId);
        LaborWorkplace workplace = requireWorkplace(round.getWorkplaceId());
        // 人数が未入力なら判定できない（#1382同型）。50人未満と言い切らない。
        Boolean required = workplace.getConfirmedHeadcount() == null ? null
                : workplace.getConfirmedHeadcount() >= 50;
        List<StressCheckTarget> targets = targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                .eq(StressCheckTarget::getTenantId, tenantId())
                .eq(StressCheckTarget::getRoundId, roundId));
        long taken = targets.stream().filter(t -> Integer.valueOf(1).equals(t.getTakenFlag())).count();
        long interviews = interviewMapper.selectCount(new LambdaQueryWrapper<DoctorInterview>()
                .eq(DoctorInterview::getTenantId, tenantId())
                .eq(DoctorInterview::getStressRoundId, roundId)
                .isNotNull(DoctorInterview::getImplementedDate));
        boolean groupDone = groupAnalysisMapper.selectCount(
                new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                        .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                        .eq(StressCheckGroupAnalysis::getRoundId, roundId)) > 0;
        // 様式第6号の3・対象年度・集計日を一緒に出す（#1381）。
        return new HealthDtos.StressReportView(required, "6の3", round.getFiscalYear(), today(),
                targets.size(), taken, interviews, groupDone,
                round.getImplementerQualification(), round.getReportSubmittedDate());
    }

    @Transactional(rollbackFor = Exception.class)
    public void recordStressReportSubmitted(Long roundId, LocalDate submitted) {
        require(STRESS_EDIT);
        if (submitted == null) {
            throw BusinessException.of(400, "error.validation.fieldInvalid", "submittedDate");
        }
        StressCheckRound round = requireRound(roundId);
        roundMapper.update(null, new UpdateWrapper<StressCheckRound>()
                .eq("id", round.getId()).eq("tenant_id", tenantId())
                .set("report_submitted_date", submitted)
                .set("updated_at", LocalDateTime.now(clock)));
        audit("HEALTH_STRESS_REPORT_SUBMITTED", "STRESS_CHECK_ROUND", roundId);
    }

    // ------------------------------------------------------------------
    // 本人（/api/profile/health）
    // ------------------------------------------------------------------

    /**
     * 自分が開ける集団分析（#1429）。健康情報の担当者（health-check.view）と、
     * 期限付きで指名された人だけ。割当ての無い管理者・HRには出ない。
     * 健康管理の対象者として登録されていない指名者・担当者にも入口が要るため、
     * 本人の記録の有無とは分けて返す。
     */
    private List<HealthDtos.GroupAnalysisAccessView> accessibleGroupAnalyses() {
        List<StressCheckGroupAnalysis> analyses;
        Map<Long, LocalDate> expiryByAnalysis = new LinkedHashMap<>();
        if (allowed(CHECKUP_VIEW)) {
            analyses = groupAnalysisMapper.selectList(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                    .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                    .isNotNull(StressCheckGroupAnalysis::getDocumentId)
                    .orderByDesc(StressCheckGroupAnalysis::getId));
        } else {
            Long userId = SecurityUtils.currentUserId();
            if (userId == null) {
                return List.of();
            }
            for (StressCheckGroupViewer viewer : groupViewerMapper.selectList(
                    new LambdaQueryWrapper<StressCheckGroupViewer>()
                            .eq(StressCheckGroupViewer::getTenantId, tenantId())
                            .eq(StressCheckGroupViewer::getUserId, userId)
                            .ge(StressCheckGroupViewer::getExpiresOn, today()))) {
                expiryByAnalysis.put(viewer.getAnalysisId(), viewer.getExpiresOn());
            }
            if (expiryByAnalysis.isEmpty()) {
                return List.of();
            }
            analyses = groupAnalysisMapper.selectList(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                    .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                    .in(StressCheckGroupAnalysis::getId, expiryByAnalysis.keySet())
                    .isNotNull(StressCheckGroupAnalysis::getDocumentId)
                    .orderByDesc(StressCheckGroupAnalysis::getId));
        }
        List<HealthDtos.GroupAnalysisAccessView> views = new ArrayList<>();
        for (StressCheckGroupAnalysis analysis : analyses) {
            StressCheckRound round = roundMapper.selectById(analysis.getRoundId());
            LaborWorkplace workplace = round == null ? null
                    : workplaceMapper.selectById(round.getWorkplaceId());
            views.add(new HealthDtos.GroupAnalysisAccessView(analysis.getId(), analysis.getGroupName(),
                    round == null ? null : round.getFiscalYear(),
                    workplace == null ? null : workplace.getName(),
                    expiryByAnalysis.get(analysis.getId())));
        }
        return views;
    }

    public HealthDtos.ProfileHealthView profileHealth() {
        List<HealthDtos.GroupAnalysisAccessView> groupAnalyses = accessibleGroupAnalyses();
        HealthDtos.EffectivePolicyView policyView = toEffectivePolicyView(effectivePolicy());
        HealthWorker own = ownWorker();
        if (own == null) {
            return new HealthDtos.ProfileHealthView(null, List.of(), List.of(), List.of(), List.of(),
                    groupAnalyses, policyView);
        }
        List<HealthDtos.CheckupView> checkups = checkupMapper.selectList(
                        new LambdaQueryWrapper<HealthCheckup>()
                                .eq(HealthCheckup::getTenantId, tenantId())
                                .eq(HealthCheckup::getWorkerId, own.getId())
                                .orderByDesc(HealthCheckup::getId))
                .stream().map(c -> checkupView(c, true)).toList();
        int implementMonths = configInt("health.doctor-interview.implement-months", 1);
        int opinionMonths = configInt("health.doctor-interview.opinion-months", 1);
        List<HealthDtos.InterviewView> interviews = interviewMapper.selectList(
                        new LambdaQueryWrapper<DoctorInterview>()
                                .eq(DoctorInterview::getTenantId, tenantId())
                                .eq(DoctorInterview::getWorkerId, own.getId())
                                .orderByDesc(DoctorInterview::getId))
                .stream().map(interview -> interviewView(interview, own, implementMonths, opinionMonths))
                .toList();
        List<HealthDtos.StressTargetView> stress = targetMapper.selectList(
                        new LambdaQueryWrapper<StressCheckTarget>()
                                .eq(StressCheckTarget::getTenantId, tenantId())
                                .eq(StressCheckTarget::getWorkerId, own.getId())
                                .orderByDesc(StressCheckTarget::getId))
                .stream().map(target -> {
                    StressCheckRound round = roundMapper.selectById(target.getRoundId());
                    return new HealthDtos.StressTargetView(target,
                            round == null ? null : round.getFiscalYear(),
                            round == null ? null : round.getPeriodFrom(),
                            round == null ? null : round.getPeriodTo());
                }).toList();
        List<HealthAccessLog> logs = accessLogMapper.selectList(new LambdaQueryWrapper<HealthAccessLog>()
                .eq(HealthAccessLog::getTenantId, tenantId())
                .eq(HealthAccessLog::getWorkerId, own.getId())
                .orderByDesc(HealthAccessLog::getId).last("LIMIT 100"));
        return new HealthDtos.ProfileHealthView(own, checkups, interviews, stress, logs, groupAnalyses,
                policyView);
    }

    private static HealthDtos.EffectivePolicyView toEffectivePolicyView(HealthPolicy policy) {
        if (policy == null) {
            return null;
        }
        return new HealthDtos.EffectivePolicyView(
                policy.getVersionLabel(),
                policy.getEffectiveFrom(),
                policy.getNotifiedOn(),
                policy.getDocumentId() != null);
    }

    /** いま有効な取扱い方針の文書だけを開く（本人向け。番号は受け取らない。#1534 KA-23b）。 */
    public InputStream openOwnEffectivePolicyDocument() {
        HealthPolicy policy = effectivePolicy();
        if (policy == null || policy.getDocumentId() == null) {
            throw notFound();
        }
        return openHealthDocument(policy.getDocumentId(), null, "POLICY");
    }

    /** 本人の個人票だけ。他の人の id では404。 */
    public InputStream openOwnCheckupDocument(Long checkupId) {
        HealthWorker own = ownWorker();
        HealthCheckup checkup = requireCheckup(checkupId);
        if (own == null || !own.getId().equals(checkup.getWorkerId()) || checkup.getDocumentId() == null) {
            throw notFound();
        }
        return openHealthDocument(checkup.getDocumentId(), own.getId(), "CHECKUP");
    }

    // ------------------------------------------------------------------
    // 保存と廃棄（期間の中は消せない）
    // ------------------------------------------------------------------

    public List<HealthDtos.DisposalCandidate> disposalCandidates() {
        require(WORKER_VIEW);
        LocalDate today = today();
        List<HealthDtos.DisposalCandidate> result = new ArrayList<>();
        Map<Long, String> workerNames = workerMapper.selectList(new LambdaQueryWrapper<HealthWorker>()
                        .eq(HealthWorker::getTenantId, tenantId()))
                .stream().collect(Collectors.toMap(HealthWorker::getId, HealthWorker::getDisplayName, (a, b) -> a));
        int checkupYears = retentionYears("CHECKUP");
        for (HealthCheckup checkup : checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId()).isNotNull(HealthCheckup::getTakenDate))) {
            LocalDate until = checkup.getTakenDate().plusYears(checkupYears);
            if (!until.isAfter(today)) {
                result.add(new HealthDtos.DisposalCandidate("CHECKUP", checkup.getId(),
                        checkup.getWorkerId(), checkup.getTakenDate(), until,
                        workerNames.get(checkup.getWorkerId())));
            }
        }
        int interviewYears = retentionYears("DOCTOR_INTERVIEW");
        for (DoctorInterview interview : interviewMapper.selectList(new LambdaQueryWrapper<DoctorInterview>()
                .eq(DoctorInterview::getTenantId, tenantId())
                .isNotNull(DoctorInterview::getImplementedDate))) {
            LocalDate until = interview.getImplementedDate().plusYears(interviewYears);
            if (!until.isAfter(today)) {
                result.add(new HealthDtos.DisposalCandidate("DOCTOR_INTERVIEW", interview.getId(),
                        interview.getWorkerId(), interview.getImplementedDate(), until,
                        workerNames.get(interview.getWorkerId())));
            }
        }
        int stressYears = retentionYears("STRESS_CHECK");
        for (StressCheckRound round : roundMapper.selectList(new LambdaQueryWrapper<StressCheckRound>()
                .eq(StressCheckRound::getTenantId, tenantId())
                .isNotNull(StressCheckRound::getFinishedDate))) {
            LocalDate until = round.getFinishedDate().plusYears(stressYears);
            if (!until.isAfter(today)) {
                LaborWorkplace workplace = workplaceMapper.selectById(round.getWorkplaceId());
                // ストレスチェックは人ではなく回の記録なので、事業場の名前を出す。
                result.add(new HealthDtos.DisposalCandidate("STRESS_CHECK", round.getId(), null,
                        round.getFinishedDate(), until,
                        (workplace == null ? "" : workplace.getName()) + " " + round.getFiscalYear()));
            }
        }
        // 差し替え時に保全等の理由で廃棄を見送った健康文書や、参照されなくなった旧健康文書を候補へ含める（#1513）。
        addUnreferencedHealthDocumentCandidates(result);
        return result;
    }

    /** 廃棄候補一覧へ、未参照の旧健康文書を追加する（#1513）。個人名は含めない。 */
    private void addUnreferencedHealthDocumentCandidates(List<HealthDtos.DisposalCandidate> result) {
        List<Document> healthDocs = documentMapper.selectList(new LambdaQueryWrapper<Document>()
                .eq(Document::getTenantId, tenantId())
                .in(Document::getDocumentType, HEALTH_DOCUMENT_TYPES)
                .in(Document::getStatus, DISPOSABLE_DOCUMENT_STATUSES)
                .orderByAsc(Document::getId));
        if (healthDocs == null || healthDocs.isEmpty()) {
            return;
        }
        Set<Long> referencedIds = allReferencedHealthDocumentIds();
        Set<Long> supersededIds = markedSupersededHealthDocumentIds();
        LocalDateTime cutoff = LocalDateTime.now(clock).minusMinutes(UNREFERENCED_DOC_GRACE_MINUTES);
        for (Document doc : healthDocs) {
            if (doc.getId() == null || referencedIds.contains(doc.getId())) {
                continue;
            }
            boolean marked = supersededIds.contains(doc.getId());
            boolean pastGrace = doc.getCreatedAt() != null && !doc.getCreatedAt().isAfter(cutoff);
            if (!marked && !pastGrace) {
                continue;
            }
            result.add(new HealthDtos.DisposalCandidate("HEALTH_DOCUMENT", doc.getId(), null,
                    doc.getTransactionDate(), null, healthDocumentLabel(doc)));
        }
    }

    private String healthDocumentLabel(Document doc) {
        String key = "privacyDataElement.DOCUMENT." + doc.getDocumentType();
        String label = MessageUtils.getMessage(key);
        return (key.equals(label) ? doc.getDocumentType() : label) + " #" + doc.getId();
    }

    private Set<Long> allReferencedHealthDocumentIds() {
        Set<Long> ids = new java.util.HashSet<>();
        policyMapper.selectList(new LambdaQueryWrapper<HealthPolicy>()
                .select(HealthPolicy::getDocumentId)
                .eq(HealthPolicy::getTenantId, tenantId())
                .isNotNull(HealthPolicy::getDocumentId))
                .forEach(p -> ids.add(p.getDocumentId()));
        checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                .select(HealthCheckup::getDocumentId, HealthCheckup::getSubmittedDocumentId)
                .eq(HealthCheckup::getTenantId, tenantId())
                .and(w -> w.isNotNull(HealthCheckup::getDocumentId)
                        .or().isNotNull(HealthCheckup::getSubmittedDocumentId)))
                .forEach(c -> {
                    if (c.getDocumentId() != null) {
                        ids.add(c.getDocumentId());
                    }
                    if (c.getSubmittedDocumentId() != null) {
                        ids.add(c.getSubmittedDocumentId());
                    }
                });
        interviewMapper.selectList(new LambdaQueryWrapper<DoctorInterview>()
                .select(DoctorInterview::getDocumentId)
                .eq(DoctorInterview::getTenantId, tenantId())
                .isNotNull(DoctorInterview::getDocumentId))
                .forEach(i -> ids.add(i.getDocumentId()));
        roundMapper.selectList(new LambdaQueryWrapper<StressCheckRound>()
                .select(StressCheckRound::getRuleDocumentId)
                .eq(StressCheckRound::getTenantId, tenantId())
                .isNotNull(StressCheckRound::getRuleDocumentId))
                .forEach(r -> ids.add(r.getRuleDocumentId()));
        groupAnalysisMapper.selectList(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                .select(StressCheckGroupAnalysis::getDocumentId)
                .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                .isNotNull(StressCheckGroupAnalysis::getDocumentId))
                .forEach(g -> ids.add(g.getDocumentId()));
        return ids;
    }

    private Set<Long> markedSupersededHealthDocumentIds() {
        if (documentLinkMapper == null) {
            return Set.of();
        }
        List<com.ses.entity.DocumentLink> links = documentLinkMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.DocumentLink>()
                        .select(com.ses.entity.DocumentLink::getDocumentId)
                        .eq(com.ses.entity.DocumentLink::getTenantId, tenantId())
                        .in(com.ses.entity.DocumentLink::getTargetType, REPLACED_HEALTH_LINK_TYPES));
        if (links == null || links.isEmpty()) {
            return Set.of();
        }
        return links.stream()
                .map(com.ses.entity.DocumentLink::getDocumentId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /**
     * 保存期間を過ぎた記録だけ廃棄できる。文書添付の有無にかかわらず法的保全
     * （SUBJECT / DATA_ELEMENT Legal Hold）を PrivacyHoldPathGuard で確認する（#1483）。
     * 期間の中の記録は画面からも API からも消せない。
     */
    @Transactional(rollbackFor = Exception.class)
    public void dispose(String kind, Long id) {
        require(WORKER_EDIT);
        LocalDate today = today();
        Map<Long, String> docsToDispose = new LinkedHashMap<>();
        switch (kind == null ? "" : kind) {
            case "CHECKUP" -> {
                HealthCheckup checkup = requireCheckup(id);
                LocalDate base = checkup.getTakenDate();
                if (base == null || base.plusYears(retentionYears("CHECKUP")).isAfter(today)) {
                    throw BusinessException.of(400, "error.health.retentionNotExpired");
                }
                requireHealthSubjectsDisposable(List.of(checkup.getWorkerId()),
                        List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM"));
                requireDocumentDisposable(checkup.getDocumentId(), "HEALTH_CHECKUP_RECORD");
                requireDocumentDisposable(checkup.getSubmittedDocumentId(), "HEALTH_CHECKUP_RECORD");
                if (checkup.getDocumentId() != null) {
                    docsToDispose.put(checkup.getDocumentId(), "HEALTH_CHECKUP_RECORD");
                }
                if (checkup.getSubmittedDocumentId() != null) {
                    docsToDispose.put(checkup.getSubmittedDocumentId(), "HEALTH_CHECKUP_RECORD");
                }
                collectSupersededHealthDocuments(REPLACED_LINK_CHECKUP, id, "HEALTH_CHECKUP_RECORD", docsToDispose);
                itemResultMapper.delete(new LambdaQueryWrapper<HealthCheckupItemResult>()
                        .eq(HealthCheckupItemResult::getTenantId, tenantId())
                        .eq(HealthCheckupItemResult::getCheckupId, id));
                checkupMapper.deleteById(id);
            }
            case "DOCTOR_INTERVIEW" -> {
                DoctorInterview interview = requireInterview(id);
                LocalDate base = interview.getImplementedDate();
                if (base == null || base.plusYears(retentionYears("DOCTOR_INTERVIEW")).isAfter(today)) {
                    throw BusinessException.of(400, "error.health.retentionNotExpired");
                }
                requireHealthSubjectsDisposable(List.of(interview.getWorkerId()),
                        List.of("DOCTOR_INTERVIEW"));
                requireDocumentDisposable(interview.getDocumentId(), "HEALTH_DOCTOR_REPORT");
                if (interview.getDocumentId() != null) {
                    docsToDispose.put(interview.getDocumentId(), "HEALTH_DOCTOR_REPORT");
                }
                collectSupersededHealthDocuments(REPLACED_LINK_INTERVIEW, id, "HEALTH_DOCTOR_REPORT", docsToDispose);
                interviewMapper.deleteById(id);
            }
            case "STRESS_CHECK" -> {
                StressCheckRound round = requireRound(id);
                LocalDate base = round.getFinishedDate();
                if (base == null || base.plusYears(retentionYears("STRESS_CHECK")).isAfter(today)) {
                    throw BusinessException.of(400, "error.health.retentionNotExpired");
                }
                List<Long> targetWorkerIds = targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                                .eq(StressCheckTarget::getTenantId, tenantId())
                                .eq(StressCheckTarget::getRoundId, id))
                        .stream().map(StressCheckTarget::getWorkerId).toList();
                requireHealthSubjectsDisposable(targetWorkerIds,
                        List.of("STRESS_CHECK_ROUND", "STRESS_CHECK_TARGET"));
                requireDocumentDisposable(round.getRuleDocumentId(), "HEALTH_STRESS_RULE");
                if (round.getRuleDocumentId() != null) {
                    docsToDispose.put(round.getRuleDocumentId(), "HEALTH_STRESS_RULE");
                }
                collectSupersededHealthDocuments(REPLACED_LINK_STRESS_RULE, id, "HEALTH_STRESS_RULE", docsToDispose);
                targetMapper.delete(new LambdaQueryWrapper<StressCheckTarget>()
                        .eq(StressCheckTarget::getTenantId, tenantId())
                        .eq(StressCheckTarget::getRoundId, id));
                roundMapper.deleteById(id);
            }
            case "HEALTH_DOCUMENT" -> {
                Document doc = id == null ? null : documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                        .eq(Document::getId, id)
                        .eq(Document::getTenantId, tenantId()));
                if (doc == null || !HEALTH_DOCUMENT_TYPES.contains(doc.getDocumentType())
                        || "DISPOSED".equals(doc.getStatus())) {
                    throw notFound();
                }
                if (!DISPOSABLE_DOCUMENT_STATUSES.contains(doc.getStatus())) {
                    throw BusinessException.of(400, "error.document.notDisposable");
                }
                if (isHealthDocumentReferenced(doc.getId(), doc.getDocumentType())) {
                    throw BusinessException.of(400, "error.health.documentStillReferenced");
                }
                List<com.ses.entity.DocumentLink> replacedLinks = replacedLinksForDocument(doc.getId());
                boolean pastGrace = doc.getCreatedAt() != null
                        && !doc.getCreatedAt().isAfter(LocalDateTime.now(clock).minusMinutes(UNREFERENCED_DOC_GRACE_MINUTES));
                if (replacedLinks.isEmpty() && !pastGrace) {
                    throw BusinessException.of(400, "error.health.documentNotSuperseded");
                }
                if (!replacedLinks.isEmpty()) {
                    requireLinkedHealthSubjectsDisposable(replacedLinks, doc.getId(), doc.getDocumentType());
                } else if (PERSONAL_HEALTH_DOCUMENT_TYPES.contains(doc.getDocumentType())
                        && !hasEngineerLink(doc.getId())) {
                    // 追跡の印も ENGINEER リンクも無い旧個人票・報告書は、社内利用者の文書等で
                    // 持ち主を特定できないため、保全機能を利用中の tenant では廃棄させない（#1525 review 中2）。
                    requireUnresolvedHealthDocumentDisposable(doc.getDocumentType());
                }
                requireDocumentDisposable(doc.getId(), doc.getDocumentType());
                if (Integer.valueOf(1).equals(doc.getLegalHoldFlag())) {
                    throw BusinessException.of(400, "error.document.legalHoldActive");
                }
                docsToDispose.put(doc.getId(), doc.getDocumentType());
            }
            default -> throw BusinessException.of(400, "error.health.disposalKindInvalid");
        }
        // 記録を廃棄した時に、他行から参照されていない添付文書も DISPOSED にして実体を削除する（#1491）。
        disposeUnreferencedHealthDocuments(docsToDispose);
        audit("HEALTH_RECORD_DISPOSED", kind, id);
    }

    /**
     * 差し替えで参照されなくなった旧健康PDFを廃棄する（#1491）。
     * 旧文書が法的保全・プライバシー保全の対象である場合は、差し替え操作自体は妨げずに廃棄を見送り、
     * 保全解除後に元の記録と一緒に、または廃棄候補一覧から廃棄できるよう印を残す（#1513）。
     */
    private void disposeReplacedHealthDocument(Long oldDocumentId, Long newDocumentId,
                                               String documentType, Long recordId) {
        if (oldDocumentId == null || oldDocumentId.equals(newDocumentId)) {
            return;
        }
        if (isHealthDocumentReferenced(oldDocumentId, documentType)) {
            return;
        }
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            return;
        }
        Document oldDoc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                .eq(Document::getId, oldDocumentId)
                .eq(Document::getTenantId, tenantId()));
        if (oldDoc == null || "DISPOSED".equals(oldDoc.getStatus())
                || !documentType.equals(oldDoc.getDocumentType())) {
            return;
        }
        if (Integer.valueOf(1).equals(oldDoc.getLegalHoldFlag())) {
            log.warn("[健康管理] 差し替え前の文書が法的保全中のため廃棄を見送ります: documentId={} type={}",
                    oldDocumentId, documentType);
            markSupersededHealthDocument(documentService, oldDocumentId, documentType, recordId);
            return;
        }
        PrivacyHoldPathGuard guard = privacyHoldGuardProvider.getIfAvailable();
        if (guard == null) {
            log.warn("[健康管理] 保全判定を利用できないため差し替え前文書の廃棄を見送ります: documentId={} type={}",
                    oldDocumentId, documentType);
            markSupersededHealthDocument(documentService, oldDocumentId, documentType, recordId);
            return;
        }
        try {
            // 判定時点で元の記録は新しい文書を指しているため、社内利用者など ENGINEER リンクの無い文書は
            // 文書側からの導出だけでは本人へ届かない。元の記録から対象者を引いて先に保全を確認する（#1525 review 中1）。
            requireReplacedRecordSubjectsDisposable(documentType, recordId);
            guard.requireDocumentDisposable(PrivacyHoldPath.D2, tenantId(), oldDocumentId, documentType);
        } catch (BusinessException e) {
            log.warn("[健康管理] 差し替え前の文書が保全対象のため廃棄を見送ります: documentId={} type={}",
                    oldDocumentId, documentType);
            markSupersededHealthDocument(documentService, oldDocumentId, documentType, recordId);
            return;
        }
        documentService.disposeHealthDocument(tenantId(), oldDocumentId, documentType);
    }

    private void markSupersededHealthDocument(DocumentService documentService, Long oldDocumentId,
                                              String documentType, Long recordId) {
        String linkType = replacedLinkType(documentType);
        if (recordId == null || linkType == null) {
            return;
        }
        documentService.markHealthDocumentSuperseded(tenantId(), oldDocumentId, documentType, linkType, recordId);
    }

    private static String replacedLinkType(String documentType) {
        return switch (documentType) {
            case "HEALTH_POLICY" -> REPLACED_LINK_POLICY;
            case "HEALTH_CHECKUP_RECORD" -> REPLACED_LINK_CHECKUP;
            case "HEALTH_DOCTOR_REPORT" -> REPLACED_LINK_INTERVIEW;
            case "HEALTH_STRESS_RULE" -> REPLACED_LINK_STRESS_RULE;
            case "HEALTH_STRESS_GROUP" -> REPLACED_LINK_STRESS_GROUP;
            default -> null;
        };
    }

    private void collectSupersededHealthDocuments(String linkType, Long recordId, String documentType,
                                                  Map<Long, String> docsToDispose) {
        if (documentLinkMapper == null || recordId == null) {
            return;
        }
        List<Long> docIds = documentLinkMapper.findDocumentIdsByTargetForTenant(tenantId(), linkType, recordId);
        if (docIds == null || docIds.isEmpty()) {
            return;
        }
        for (Long docId : docIds) {
            if (docId == null || docsToDispose.containsKey(docId)) {
                continue;
            }
            Document doc = documentMapper.selectOne(new LambdaQueryWrapper<Document>()
                    .eq(Document::getId, docId)
                    .eq(Document::getTenantId, tenantId())
                    .eq(Document::getDocumentType, documentType));
            if (doc == null || "DISPOSED".equals(doc.getStatus())
                    || !DISPOSABLE_DOCUMENT_STATUSES.contains(doc.getStatus())
                    || isHealthDocumentReferenced(docId, documentType)) {
                continue;
            }
            requireDocumentDisposable(docId, documentType);
            if (Integer.valueOf(1).equals(doc.getLegalHoldFlag())) {
                throw BusinessException.of(400, "error.document.legalHoldActive");
            }
            docsToDispose.put(docId, documentType);
        }
    }

    private List<com.ses.entity.DocumentLink> replacedLinksForDocument(Long documentId) {
        if (documentLinkMapper == null) {
            return List.of();
        }
        List<com.ses.entity.DocumentLink> links = documentLinkMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.DocumentLink>()
                        .eq(com.ses.entity.DocumentLink::getTenantId, tenantId())
                        .eq(com.ses.entity.DocumentLink::getDocumentId, documentId)
                        .in(com.ses.entity.DocumentLink::getTargetType, REPLACED_HEALTH_LINK_TYPES));
        return links == null ? List.of() : links;
    }

    private void requireLinkedHealthSubjectsDisposable(List<com.ses.entity.DocumentLink> replacedLinks,
                                                       Long documentId, String documentType) {
        boolean resolvedAny = false;
        for (com.ses.entity.DocumentLink link : replacedLinks) {
            if (link.getTargetId() == null) {
                continue;
            }
            if (requireRecordSubjectsDisposable(link.getTargetType(), link.getTargetId())) {
                resolvedAny = true;
            }
        }
        if (!resolvedAny && PERSONAL_HEALTH_DOCUMENT_TYPES.contains(documentType)
                && !hasEngineerLink(documentId)) {
            requireUnresolvedHealthDocumentDisposable(documentType);
        }
    }

    private void requireReplacedRecordSubjectsDisposable(String documentType, Long recordId) {
        String linkType = replacedLinkType(documentType);
        boolean resolved = linkType != null && recordId != null
                && requireRecordSubjectsDisposable(linkType, recordId);
        if (!resolved && PERSONAL_HEALTH_DOCUMENT_TYPES.contains(documentType)) {
            requireUnresolvedHealthDocumentDisposable(documentType);
        }
    }

    /** 追跡リンク先の記録が存在し対象者の保全判定を実行できたら true。 */
    private boolean requireRecordSubjectsDisposable(String linkType, Long targetId) {
        switch (linkType) {
            case REPLACED_LINK_CHECKUP -> {
                HealthCheckup checkup = checkupMapper.selectOne(new LambdaQueryWrapper<HealthCheckup>()
                        .eq(HealthCheckup::getId, targetId)
                        .eq(HealthCheckup::getTenantId, tenantId()));
                if (checkup == null) {
                    return false;
                }
                requireHealthSubjectsDisposable(List.of(checkup.getWorkerId()),
                        List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM"));
                return true;
            }
            case REPLACED_LINK_INTERVIEW -> {
                DoctorInterview interview = interviewMapper.selectOne(new LambdaQueryWrapper<DoctorInterview>()
                        .eq(DoctorInterview::getId, targetId)
                        .eq(DoctorInterview::getTenantId, tenantId()));
                if (interview == null) {
                    return false;
                }
                requireHealthSubjectsDisposable(List.of(interview.getWorkerId()),
                        List.of("DOCTOR_INTERVIEW"));
                return true;
            }
            case REPLACED_LINK_STRESS_RULE -> {
                StressCheckRound round = roundMapper.selectOne(new LambdaQueryWrapper<StressCheckRound>()
                        .eq(StressCheckRound::getId, targetId)
                        .eq(StressCheckRound::getTenantId, tenantId()));
                if (round == null) {
                    return false;
                }
                List<Long> workerIds = targetMapper.selectList(new LambdaQueryWrapper<StressCheckTarget>()
                                .eq(StressCheckTarget::getTenantId, tenantId())
                                .eq(StressCheckTarget::getRoundId, round.getId()))
                        .stream().map(StressCheckTarget::getWorkerId).toList();
                requireHealthSubjectsDisposable(workerIds,
                        List.of("STRESS_CHECK_ROUND", "STRESS_CHECK_TARGET"));
                return true;
            }
            default -> {
                // 取扱い方針・集団分析は特定の個人を対象としない。
                return true;
            }
        }
    }

    private boolean hasEngineerLink(Long documentId) {
        if (documentLinkMapper == null || documentId == null) {
            return false;
        }
        Long count = documentLinkMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.DocumentLink>()
                .eq(com.ses.entity.DocumentLink::getTenantId, tenantId())
                .eq(com.ses.entity.DocumentLink::getDocumentId, documentId)
                .eq(com.ses.entity.DocumentLink::getTargetType, "ENGINEER"));
        return count != null && count > 0;
    }

    private void requireUnresolvedHealthDocumentDisposable(String documentType) {
        PrivacyHoldPathGuard guard = privacyHoldGuardProvider.getIfAvailable();
        if (guard == null) {
            throw BusinessException.of(409, "error.privacy.holdUnverifiable");
        }
        List<String> elements = "HEALTH_DOCTOR_REPORT".equals(documentType)
                ? List.of("DOCTOR_INTERVIEW")
                : List.of("HEALTH_CHECKUP", "HEALTH_CHECKUP_ITEM");
        guard.requireHealthRecordDisposable(PrivacyHoldPath.D2, tenantId(), Set.of(), elements, true);
    }

    private void disposeUnreferencedHealthDocuments(Map<Long, String> docsToDispose) {
        if (docsToDispose.isEmpty()) {
            return;
        }
        DocumentService documentService = documentServiceProvider.getIfAvailable();
        if (documentService == null) {
            return;
        }
        for (Map.Entry<Long, String> entry : docsToDispose.entrySet()) {
            Long docId = entry.getKey();
            String docType = entry.getValue();
            if (!isHealthDocumentReferenced(docId, docType)) {
                documentService.disposeHealthDocument(tenantId(), docId, docType);
            }
        }
    }

    private boolean isHealthDocumentReferenced(Long documentId, String documentType) {
        return switch (documentType) {
            case "HEALTH_POLICY" -> policyMapper.selectCount(new LambdaQueryWrapper<HealthPolicy>()
                    .eq(HealthPolicy::getTenantId, tenantId())
                    .eq(HealthPolicy::getDocumentId, documentId)) > 0;
            case "HEALTH_CHECKUP_RECORD" -> checkupMapper.selectCount(new LambdaQueryWrapper<HealthCheckup>()
                    .eq(HealthCheckup::getTenantId, tenantId())
                    .and(w -> w.eq(HealthCheckup::getDocumentId, documentId)
                            .or().eq(HealthCheckup::getSubmittedDocumentId, documentId))) > 0;
            case "HEALTH_DOCTOR_REPORT" -> interviewMapper.selectCount(new LambdaQueryWrapper<DoctorInterview>()
                    .eq(DoctorInterview::getTenantId, tenantId())
                    .eq(DoctorInterview::getDocumentId, documentId)) > 0;
            case "HEALTH_STRESS_RULE" -> roundMapper.selectCount(new LambdaQueryWrapper<StressCheckRound>()
                    .eq(StressCheckRound::getTenantId, tenantId())
                    .eq(StressCheckRound::getRuleDocumentId, documentId)) > 0;
            case "HEALTH_STRESS_GROUP" -> groupAnalysisMapper.selectCount(new LambdaQueryWrapper<StressCheckGroupAnalysis>()
                    .eq(StressCheckGroupAnalysis::getTenantId, tenantId())
                    .eq(StressCheckGroupAnalysis::getDocumentId, documentId)) > 0;
            default -> true;
        };
    }

    private boolean isActiveTenantUser(Long userId) {
        if (userId == null) {
            return false;
        }
        SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId());
        return user != null && Integer.valueOf(1).equals(user.getStatus());
    }

    private void requireHealthSubjectsDisposable(List<Long> workerIds, List<String> dataElementIds) {
        PrivacyHoldPathGuard guard = privacyHoldGuardProvider.getIfAvailable();
        if (guard == null) {
            throw BusinessException.of(409, "error.privacy.holdUnverifiable");
        }
        Set<Long> uniqueIds = new LinkedHashSet<>();
        boolean subjectUnresolved = false;
        if (workerIds != null) {
            for (Long workerId : workerIds) {
                if (workerId == null) {
                    subjectUnresolved = true;
                } else {
                    uniqueIds.add(workerId);
                }
            }
        }
        Set<String> subjectRefs = new LinkedHashSet<>();
        if (!uniqueIds.isEmpty()) {
            Map<Long, HealthWorker> workers = workerMapper.selectBatchIds(uniqueIds).stream()
                    .filter(w -> tenantId().equals(w.getTenantId()))
                    .collect(Collectors.toMap(HealthWorker::getId, w -> w, (a, b) -> a));
            for (Long workerId : uniqueIds) {
                HealthWorker worker = workers.get(workerId);
                if (worker == null) {
                    subjectUnresolved = true;
                    continue;
                }
                if (worker.getEngineerId() != null) {
                    subjectRefs.add("ENGINEER:" + worker.getEngineerId());
                }
                if (worker.getUserId() != null) {
                    subjectRefs.add("SYS_USER:" + worker.getUserId());
                }
            }
        }
        guard.requireHealthRecordDisposable(PrivacyHoldPath.D2, tenantId(), subjectRefs,
                dataElementIds, subjectUnresolved);
    }

    private void requireDocumentDisposable(Long documentId, String documentType) {
        if (documentId == null) {
            return;
        }
        PrivacyHoldPathGuard guard = privacyHoldGuardProvider.getIfAvailable();
        if (guard == null) {
            throw BusinessException.of(409, "error.privacy.holdUnverifiable");
        }
        guard.requireDocumentDisposable(PrivacyHoldPath.D2, tenantId(), documentId, documentType);
    }

    // ------------------------------------------------------------------
    // 通知の定期判定（中身は書かない。1回ずつ）
    // ------------------------------------------------------------------

    @Transactional(rollbackFor = Exception.class)
    public int dispatchNotifications() {
        LocalDate today = today();
        int sent = 0;
        // 健診: 本人へ期限の60・30・7日前。担当者へ期限切れ・結果待ち30日・意見期限30/7日前。
        List<HealthCheckup> openCheckups = checkupMapper.selectList(new LambdaQueryWrapper<HealthCheckup>()
                .eq(HealthCheckup::getTenantId, tenantId())
                .notIn(HealthCheckup::getStatus, "COMPLETED", "EXCLUDED"));
        Set<Long> checkupWorkerIds = openCheckups.stream()
                .map(HealthCheckup::getWorkerId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, HealthWorker> workersById = checkupWorkerIds.isEmpty() ? java.util.Collections.emptyMap()
                : workerMapper.selectBatchIds(checkupWorkerIds).stream()
                .filter(w -> tenantId().equals(w.getTenantId()))
                .collect(Collectors.toMap(HealthWorker::getId, w -> w, (a, b) -> a));
        Map<Long, Engineer> checkupEngineers = engineersById(new ArrayList<>(workersById.values()));
        Set<Long> checkupUserIds = workersById.values().stream()
                .map(HealthWorker::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, SysUser> usersById = checkupUserIds.isEmpty() ? java.util.Collections.emptyMap()
                : sysUserMapper.selectBatchIds(checkupUserIds).stream()
                .filter(u -> tenantId().equals(u.getTenantId()))
                .collect(Collectors.toMap(SysUser::getId, u -> u, (a, b) -> a));
        for (HealthCheckup checkup : openCheckups) {
            HealthWorker worker = checkup.getWorkerId() == null ? null : workersById.get(checkup.getWorkerId());
            Engineer engineer = worker == null || worker.getEngineerId() == null ? null
                    : checkupEngineers.get(worker.getEngineerId());
            LocalDate retiredAt = effectiveRetirementDate(worker, engineer);
            boolean retired = retiredAt != null && retiredAt.isBefore(today);
            SysUser workerUser = worker == null || worker.getUserId() == null ? null
                    : usersById.get(worker.getUserId());
            boolean userActive = workerUser != null && Integer.valueOf(1).equals(workerUser.getStatus());
            // 退職済み・アカウント無効の本人には受診予定のお知らせを送らない（#1500）。
            if (!retired && userActive && checkup.getDueDate() != null && checkup.getTakenDate() == null) {
                Integer stage = dueStage(today, checkup.getDueDate(), 7, 30, 60);
                if (stage != null) {
                    notifyGeneric(worker.getUserId(),
                            "health-checkup-due:" + checkup.getId() + ":" + stage, NotificationLinks.PROFILE_HEALTH);
                    sent++;
                }
            }
            // 重複防止のkeyに当日の日付を入れない（入れると毎日届く。中5）。
            // 条件ごとに、起算日を含む安定したkeyで1回だけ知らせる。
            if (!retired && checkup.getDueDate() != null && checkup.getDueDate().isBefore(today)) {
                notifyOfficers("health-checkup-officer:" + checkup.getId()
                        + ":OVERDUE:" + checkup.getDueDate());
                sent++;
            }
            if ("TAKEN".equals(checkup.getStatus()) && checkup.getTakenDate() != null
                    && !checkup.getTakenDate().plusDays(30).isAfter(today)
                    && checkup.getResultReceivedDate() == null) {
                notifyOfficers("health-checkup-officer:" + checkup.getId()
                        + ":RESULT_WAITING:" + checkup.getTakenDate());
                sent++;
            }
            if (checkup.getOpinionDueDate() != null && checkup.getOpinionDate() == null) {
                Integer stage = dueStage(today, checkup.getOpinionDueDate(), 7, 30);
                if (stage != null) {
                    notifyOfficers("health-checkup-officer:" + checkup.getId()
                            + ":OPINION_DUE:" + checkup.getOpinionDueDate() + ":" + stage);
                    sent++;
                }
            }
        }
        // 面接指導: 案内していない人、申出から2週間たっても予定の無い人、期限の近い人。
        for (DoctorInterview interview : interviewMapper.selectList(new LambdaQueryWrapper<DoctorInterview>()
                .eq(DoctorInterview::getTenantId, tenantId())
                .notIn(DoctorInterview::getStatus, "MEASURED", "DECLINED"))) {
            HealthDtos.InterviewView view = interviewView(interview);
            // こちらも当日の日付をkeyに入れず、条件ごとに1回だけ（中5）。
            if ("BEFORE_NOTICE".equals(interview.getStatus())) {
                notifyOfficers("health-interview-officer:" + interview.getId() + ":BEFORE_NOTICE");
                sent++;
            }
            if (interview.getRequestedDate() != null && interview.getScheduledAt() == null
                    && interview.getImplementedDate() == null
                    && !interview.getRequestedDate().plusWeeks(2).isAfter(today)) {
                notifyOfficers("health-interview-officer:" + interview.getId()
                        + ":REQUESTED_WAITING:" + interview.getRequestedDate());
                sent++;
            }
            if (view.opinionDueDate() != null && interview.getOpinionDate() == null
                    && !view.opinionDueDate().isAfter(today.plusDays(7))) {
                notifyOfficers("health-interview-officer:" + interview.getId()
                        + ":OPINION_DUE:" + view.opinionDueDate());
                sent++;
            }
        }
        // ストレスチェック: 前の回の終わりから1年が近づいたら90・30日前に担当者へ。
        for (StressCheckRound round : roundMapper.selectList(new LambdaQueryWrapper<StressCheckRound>()
                .eq(StressCheckRound::getTenantId, tenantId())
                .eq(StressCheckRound::getStatus, "FINISHED")
                .isNotNull(StressCheckRound::getFinishedDate))) {
            Integer stage = dueStage(today, round.getFinishedDate().plusYears(1), 30, 90);
            // 同じ事業場の次の年度の回がもうあれば、知らせる必要は無い。
            if (stage != null && !hasLaterRound(round)) {
                for (Long userId : groupMemberIds("stress-check-operator")) {
                    notifyGeneric(userId, "health-stress-next:" + round.getId() + ":" + stage, NotificationLinks.HEALTH_STRESS);
                }
                sent++;
            }
        }
        return sent;
    }

    /**
     * 期限までの日数が入る段（昇順で渡す）。どの段にもまだ入らなければ null。
     * 判定の日に止まっていても次の日に届くように範囲で見る。過ぎた段はまとめて、今の段の1回だけになる。
     */
    private static Integer dueStage(LocalDate today, LocalDate due, int... stages) {
        long days = java.time.temporal.ChronoUnit.DAYS.between(today, due);
        for (int stage : stages) {
            if (days <= stage) {
                return stage;
            }
        }
        return null;
    }

    private boolean hasLaterRound(StressCheckRound round) {
        return round.getFiscalYear() != null && roundMapper.selectCount(new LambdaQueryWrapper<StressCheckRound>()
                .eq(StressCheckRound::getTenantId, tenantId())
                .eq(StressCheckRound::getWorkplaceId, round.getWorkplaceId())
                .gt(StressCheckRound::getFiscalYear, round.getFiscalYear())) > 0;
    }
}
