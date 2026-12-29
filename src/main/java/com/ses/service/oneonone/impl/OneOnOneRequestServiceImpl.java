package com.ses.service.oneonone.impl;

import com.ses.common.constant.NotificationLinks;
import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.OneOnOneRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.OneOnOneRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerSalesService;
import com.ses.service.oneonone.OneOnOneRequestService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 1on1サービス実装（T092 / design §5/§6.2/§6.3）。
 * 母集団: 要員=本人のみ。HR/管理者=全件（private note可視）。マネージャー=組織scope配下（private不可視）。
 * 営業=担当要員（private不可視）。
 * private_noteはHRおよび明示designationされた管理者のみ閲覧・更新可能（非HR/一般管理者はnullマスク）。
 */
@Service
@RequiredArgsConstructor
public class OneOnOneRequestServiceImpl implements OneOnOneRequestService {

    private static final int MAX_CANDIDATES = 5;
    private static final int MAX_NOTE_LENGTH = 2000;
    private static final Set<String> COUNTERPART_ROLES = Set.of("営業", "マネージャー", "HR");

    private final OneOnOneRequestMapper oneOnOneMapper;
    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final EngineerAccountLinkService accountLinkService;
    private final EngineerSalesService engineerSalesService;
    private final OrganizationScopeService organizationScopeService;
    private final AuthorizationService authorizationService;
    private final DocumentService documentService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** 面談予定への結び付けと通知（#1255）。未配線の単体テストではnull。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.interview.InterviewService interviewService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.NotificationService notificationService;
    /** 異動後も主催者が自分の1on1を開けるようにするための予定参照（#1502）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.InterviewScheduleMapper interviewScheduleMapper;

    // ----------------------------------------------------------------
    // 本人
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<OneOnOneDto> pageOwn(Long engineerId, String status, long current, long size) {
        LambdaQueryWrapper<OneOnOneRequest> query = new LambdaQueryWrapper<OneOnOneRequest>()
                .eq(OneOnOneRequest::getEngineerId, engineerId)
                .orderByDesc(OneOnOneRequest::getId);
        if (status != null && !status.isBlank()) {
            query.eq(OneOnOneRequest::getStatus, status);
        }
        Page<OneOnOneRequest> page = oneOnOneMapper.selectPage(PageUtils.safePage(current, size), query);
        return toDtoPage(page, false, false);
    }

    @Override
    @Transactional(readOnly = true)
    public OneOnOneDto detailOwn(Long engineerId, Long id) {
        OneOnOneRequest request = requireOwned(engineerId, id);
        return toDto(request, false, false);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto create(Long engineerId, Long counterpartUserId, List<LocalDate> candidateDates) {
        if (counterpartUserId == null) {
            throw BusinessException.of(400, "error.oneOnOne.counterpartRequired");
        }
        SysUser counterpart = sysUserMapper.selectById(counterpartUserId);
        if (counterpart == null) {
            throw BusinessException.of(404, "error.user.notFound");
        }
        if (!COUNTERPART_ROLES.contains(counterpart.getRole())) {
            throw BusinessException.of(400, "error.oneOnOne.invalidCounterpartRole");
        }
        if (counterpart.getStatus() == null || counterpart.getStatus() != 1) {
            throw BusinessException.of(400, "error.user.inactive");
        }
        assertCounterpartRelationship(engineerId, counterpart);
        if (candidateDates == null || candidateDates.isEmpty() || candidateDates.size() > MAX_CANDIDATES) {
            throw BusinessException.of(400, "error.oneOnOne.invalidDates");
        }
        List<LocalDate> normalized = candidateDates.stream().sorted().distinct().toList();
        LocalDate today = LocalDate.now(clock);
        // decision table §6.1: 候補日は翌日以降（todayを含む当日は拒否）。
        if (normalized.size() != candidateDates.size()
                || normalized.stream().anyMatch(d -> d.isBefore(today.plusDays(1)))) {
            throw BusinessException.of(400, "error.oneOnOne.invalidDates");
        }
        OneOnOneRequest request = OneOnOneRequest.builder()
                .engineerId(engineerId)
                .counterpartUserId(counterpartUserId)
                .candidateDatesJson(writeJson(normalized))
                .status(STATUS_REQUESTED)
                .build();
        oneOnOneMapper.insert(request);
        notifyOneOnOne(request, "ONE_ON_ONE_REQUESTED");
        return toDto(request, false, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CounterpartDto> counterpartCandidates(Long engineerId) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        java.util.LinkedHashMap<Long, CounterpartDto> candidates = new java.util.LinkedHashMap<>();
        // 担当営業（現任のみ）
        engineerSalesService.list(new LambdaQueryWrapper<com.ses.entity.EngineerSales>()
                        .eq(com.ses.entity.EngineerSales::getEngineerId, engineerId)
                        .isNull(com.ses.entity.EngineerSales::getReleasedAt))
                .forEach(assignment -> addCandidate(candidates, assignment.getSalesUserId(), "営業", tenantId));
        // HR（相談窓口として常に選択可）
        sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getTenantId, tenantId).eq(SysUser::getRole, "HR")
                        .eq(SysUser::getStatus, 1).orderByAsc(SysUser::getId))
                .forEach(user -> candidates.putIfAbsent(user.getId(),
                        new CounterpartDto(user.getId(), user.getRealName(), user.getRole())));
        // 上長マネージャー（直属、または本人の所属組織を主所属とするマネージャー）
        LocalDate asOf = LocalDate.now(clock);
        Engineer engineer = engineerMapper.selectById(engineerId);
        Long userId = linkedUserId(engineerId);
        sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getTenantId, tenantId).eq(SysUser::getRole, "マネージャー")
                        .eq(SysUser::getStatus, 1).orderByAsc(SysUser::getId))
                .forEach(manager -> {
                    boolean direct = userId != null && userOrganizationMapper
                            .selectActiveByManagerUserId(manager.getId(), asOf).stream()
                            .anyMatch(uo -> uo.getUserId().equals(userId));
                    boolean org = !direct && engineer != null && engineer.getOrganizationId() != null
                            && engineer.getOrganizationId().equals(
                                    userOrganizationMapper.selectPrimaryOrganizationId(manager.getId(), asOf));
                    if (direct || org) {
                        candidates.putIfAbsent(manager.getId(),
                                new CounterpartDto(manager.getId(), manager.getRealName(), manager.getRole()));
                    }
                });
        return List.copyOf(candidates.values());
    }

    private void addCandidate(java.util.Map<Long, CounterpartDto> candidates, Long userId,
                              String expectedRole, String tenantId) {
        if (userId == null || candidates.containsKey(userId)) {
            return;
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user != null && expectedRole.equals(user.getRole())
                && Integer.valueOf(1).equals(user.getStatus())
                && tenantId.equals(user.getTenantId())) {
            candidates.put(user.getId(), new CounterpartDto(user.getId(), user.getRealName(), user.getRole()));
        }
    }

    private void assertCounterpartRelationship(Long engineerId, SysUser counterpart) {
        String role = counterpart.getRole();
        if ("HR".equals(role)) {
            return; // HRは相談窓口として常に選択可
        }
        if ("営業".equals(role)) {
            boolean isAssignedSales = engineerSalesService.list(new LambdaQueryWrapper<com.ses.entity.EngineerSales>()
                    .eq(com.ses.entity.EngineerSales::getEngineerId, engineerId)
                    .eq(com.ses.entity.EngineerSales::getSalesUserId, counterpart.getId())
                    .isNull(com.ses.entity.EngineerSales::getReleasedAt))
                    .size() > 0;
            if (!isAssignedSales) {
                throw BusinessException.of(400, "error.oneOnOne.notAssignedSales");
            }
            return;
        }
        if ("マネージャー".equals(role)) {
            LocalDate asOf = LocalDate.now(clock);
            Engineer engineer = engineerMapper.selectById(engineerId);
            Long userId = linkedUserId(engineerId);
            boolean directManaged = false;
            if (userId != null) {
                directManaged = userOrganizationMapper.selectActiveByManagerUserId(counterpart.getId(), asOf)
                        .stream().anyMatch(uo -> uo.getUserId().equals(userId));
            }
            boolean orgManaged = false;
            if (!directManaged && engineer != null && engineer.getOrganizationId() != null) {
                Long managerOrgId = userOrganizationMapper.selectPrimaryOrganizationId(counterpart.getId(), asOf);
                orgManaged = (managerOrgId != null && managerOrgId.equals(engineer.getOrganizationId()));
            }
            if (!directManaged && !orgManaged) {
                throw BusinessException.of(400, "error.oneOnOne.notAssignedManager");
            }
            return;
        }
        throw BusinessException.of(400, "error.oneOnOne.invalidCounterpart");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto cancelOwn(Long engineerId, Long id) {
        OneOnOneRequest request = requireOwned(engineerId, id);
        if (!STATUS_REQUESTED.equals(request.getStatus())) {
            throw BusinessException.of(400, "error.oneOnOne.invalidTransition",
                    request.getStatus(), STATUS_CANCELLED);
        }
        casStatus(request, STATUS_CANCELLED);
        if (interviewService != null) interviewService.cancelOneOnOneSchedule(id);
        notifyOneOnOne(request, "ONE_ON_ONE_CANCELLED");
        return toDto(requireOwned(engineerId, id), false, false);
    }

    // ----------------------------------------------------------------
    // 管理
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<OneOnOneDto> pageManagement(String engineerName, String status, long current, long size) {
        Scope scope = managementScope();
        if (scope.engineerIds() != null && scope.engineerIds().isEmpty() && scope.ownRequestIds().isEmpty()) {
            return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
        }
        LambdaQueryWrapper<OneOnOneRequest> query = new LambdaQueryWrapper<OneOnOneRequest>()
                .orderByDesc(OneOnOneRequest::getId);
        if (scope.engineerIds() != null) {
            query.and(w -> {
                boolean hasEngineers = !scope.engineerIds().isEmpty();
                boolean hasOwn = !scope.ownRequestIds().isEmpty();
                if (hasEngineers) {
                    w.in(OneOnOneRequest::getEngineerId, scope.engineerIds());
                }
                if (hasOwn) {
                    if (hasEngineers) {
                        w.or();
                    }
                    w.in(OneOnOneRequest::getId, scope.ownRequestIds());
                }
            });
        }
        if (status != null && !status.isBlank()) {
            query.eq(OneOnOneRequest::getStatus, status);
        }
        if (engineerName != null && !engineerName.isBlank()) {
            Set<Long> nameIds = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                            .like(Engineer::getFullName, LikeEscape.escape(engineerName.trim())))
                    .stream().map(Engineer::getId).collect(Collectors.toSet());
            if (nameIds.isEmpty()) {
                return new Page<>(current <= 0 ? 1 : current, size <= 0 ? PageUtils.DEFAULT_PAGE_SIZE : size);
            }
            query.in(OneOnOneRequest::getEngineerId, nameIds);
        }
        Page<OneOnOneRequest> page = oneOnOneMapper.selectPage(PageUtils.safePage(current, size), query);
        return toDtoPage(page, scope.withPrivateNote(), true);
    }

    @Override
    @Transactional(readOnly = true)
    public OneOnOneDto detailManagement(Long id) {
        OneOnOneRequest request = require(id);
        Scope scope = managementScope();
        assertScope(request, scope);
        return toDto(request, scope.withPrivateNote(), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto createByManagement(Long engineerId, Long counterpartUserId, List<LocalDate> candidateDates) {
        Scope scope = assertEngineerInScope(engineerId);
        // 営業は自分が相手の1on1だけを進められる（assertManagementAction）ため、登録も自分に限る。
        if ("営業".equals(SecurityUtils.currentRole())
                && !Objects.equals(counterpartUserId, SecurityUtils.currentUserId())) {
            throw BusinessException.of(403, "error.oneOnOne.notCounterpart");
        }
        OneOnOneDto created = create(engineerId, counterpartUserId, candidateDates);
        return toDto(require(created.id()), scope.withPrivateNote(), true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CounterpartDto> counterpartCandidatesForManagement(Long engineerId) {
        assertEngineerInScope(engineerId);
        List<CounterpartDto> candidates = counterpartCandidates(engineerId);
        if (!"営業".equals(SecurityUtils.currentRole())) {
            return candidates;
        }
        return candidates.stream()
                .filter(c -> Objects.equals(c.userId(), SecurityUtils.currentUserId())).toList();
    }

    private Scope assertEngineerInScope(Long engineerId) {
        Scope scope = managementScope();
        if (engineerId == null || (scope.engineerIds() != null && !scope.engineerIds().contains(engineerId))
                || engineerMapper.selectById(engineerId) == null) {
            throw BusinessException.of(404, "error.organization.scope.notFound");
        }
        return scope;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto schedule(Long id, LocalDate scheduledAt) {
        OneOnOneRequest request = require(id);
        assertManagementAction(request);
        if (scheduledAt == null || scheduledAt.isBefore(LocalDate.now(clock))) {
            throw BusinessException.of(400, "error.oneOnOne.invalidScheduledDate");
        }
        int updated = oneOnOneMapper.update(null, new UpdateWrapper<OneOnOneRequest>()
                .eq("id", id).eq("status", STATUS_REQUESTED)
                .set("status", STATUS_SCHEDULED)
                .set("scheduled_at", scheduledAt)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        notifyOneOnOne(require(id), "ONE_ON_ONE_SCHEDULED");
        return toDto(require(id), managementScope().withPrivateNote(), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto schedule(Long id, java.time.LocalDateTime startAt, Integer durationMinutes,
                                String locationType, String locationText, String meetingUrl) {
        if (startAt == null) {
            throw BusinessException.of(400, "error.oneOnOne.invalidScheduledDate");
        }
        OneOnOneDto dto = schedule(id, startAt.toLocalDate());
        if (interviewService != null) {
            int minutes = durationMinutes == null || durationMinutes <= 0 ? 60 : durationMinutes;
            interviewService.linkOneOnOneSchedule(id, startAt, startAt.plusMinutes(minutes),
                    locationType, locationText, meetingUrl);
        }
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto complete(Long id, String employeeVisibleNote) {
        OneOnOneRequest request = require(id);
        assertManagementAction(request);
        if (employeeVisibleNote != null && employeeVisibleNote.length() > MAX_NOTE_LENGTH) {
            throw BusinessException.of(400, "error.oneOnOne.noteTooLong");
        }
        if (!STATUS_SCHEDULED.equals(request.getStatus())) {
            throw BusinessException.of(400, "error.oneOnOne.invalidTransition",
                    request.getStatus(), STATUS_DONE);
        }
        // 予定日より前の実施済は戻せない押し間違いになるため断る（#1557の同型）。
        if (request.getScheduledAt() != null
                && request.getScheduledAt().isAfter(LocalDate.now(clock))) {
            throw BusinessException.of(400, "error.oneOnOne.notStartedYet");
        }
        int updated = oneOnOneMapper.update(null, new UpdateWrapper<OneOnOneRequest>()
                .eq("id", id).eq("status", STATUS_SCHEDULED)
                .set("status", STATUS_DONE)
                .set("employee_visible_note", employeeVisibleNote == null ? null : employeeVisibleNote.trim())
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (interviewService != null) interviewService.completeOneOnOneSchedule(id);
        return toDto(require(id), managementScope().withPrivateNote(), true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto cancel(Long id, String reason) {
        OneOnOneRequest request = require(id);
        assertManagementAction(request);
        // 取消は元に戻せないため、理由なしでは実行しない。画面の必須入力だけに頼らず
        // サーバでも検証し、状態遷移と同じ条件付きUPDATEで理由を残す（#519）。
        String trimmedReason = reason == null ? "" : reason.trim();
        if (trimmedReason.isEmpty()) {
            throw BusinessException.of(400, "error.oneOnOne.cancelReasonRequired");
        }
        if (trimmedReason.length() > MAX_NOTE_LENGTH) {
            throw BusinessException.of(400, "error.oneOnOne.cancelReasonTooLong");
        }
        // 取消できるのは申請・日程確定のみ。実施済・取消済からの取消は不正な遷移として拒否する（#519）
        if (!STATUS_REQUESTED.equals(request.getStatus()) && !STATUS_SCHEDULED.equals(request.getStatus())) {
            throw BusinessException.of(400, "error.oneOnOne.invalidTransition",
                    request.getStatus(), STATUS_CANCELLED);
        }
        int updated = oneOnOneMapper.update(null, new UpdateWrapper<OneOnOneRequest>()
                .eq("id", id).eq("status", request.getStatus())
                .set("status", STATUS_CANCELLED)
                .set("cancellation_reason", trimmedReason)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (interviewService != null) interviewService.cancelOneOnOneSchedule(id);
        notifyOneOnOne(require(id), "ONE_ON_ONE_CANCELLED");
        return toDto(require(id), managementScope().withPrivateNote(), true);
    }

    /** 本人と相手への通知。相談の中身・機密メモは通知に入れない（#1255）。 */
    private void notifyOneOnOne(OneOnOneRequest request, String type) {
        if (notificationService == null || request == null) return;
        java.util.Set<Long> userIds = new java.util.HashSet<>();
        if (request.getCounterpartUserId() != null) userIds.add(request.getCounterpartUserId());
        Long engineerUserId = linkedUserId(request.getEngineerId());
        if (engineerUserId != null) userIds.add(engineerUserId);
        // 要員本人は管理画面（/one-on-ones）を開けないため、受信者ごとに本人画面へ寄せる。
        userIds.forEach(userId -> notificationService.publishToUser(userId, type,
                "notification.title." + type,
                com.ses.service.notification.NotificationMessageText.keyForm(
                        "notification.msg.ONE_ON_ONE_UPDATED"),
                userId.equals(engineerUserId)
                        ? NotificationLinks.MY_ONE_ON_ONES : NotificationLinks.ONE_ON_ONES,
                type + ":" + request.getId() + ":" + userId, "oneOnOneManagement"));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public OneOnOneDto savePrivateNote(Long id, String note) {
        OneOnOneRequest request = require(id);
        if (!canAccessPrivateNote()) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        if (note == null || note.trim().isEmpty()) {
            throw BusinessException.of(400, "error.oneOnOne.noteRequired");
        }
        if (note.length() > MAX_NOTE_LENGTH) {
            throw BusinessException.of(400, "error.oneOnOne.noteTooLong");
        }
        // confidential相談は文書台帳(PRIVATE_NOTE)へ保存し、通常DTOへはprivate_note_refのみを渡す（design §6.2）。
        String businessKey = "ONE_ON_ONE_PRIVATE:" + id;
        Long documentId = request.getPrivateNoteRef() == null
                ? null : Long.valueOf(request.getPrivateNoteRef());
        if (documentId == null) {
            com.ses.entity.Document document = documentService.registerGenerated(
                    com.ses.dto.document.DocumentRegisterRequest.builder()
                            .documentType("PRIVATE_NOTE")
                            .title("1on1相談メモ #" + id)
                            .sourceType("GENERATED")
                            .direction("INTERNAL")
                            .counterpartyType("INTERNAL")
                            .transactionDate(LocalDate.now(clock))
                            .businessKey(businessKey)
                            .versionDiscriminator("v1")
                            .originalName("private-note-" + id + ".txt")
                            .contentType("text/plain;charset=UTF-8")
                            .build(),
                    new java.io.ByteArrayInputStream(note.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            documentId = document.getId();
        } else {
            documentService.addVersion(documentId,
                    com.ses.dto.document.DocumentRegisterRequest.builder()
                            .documentType("PRIVATE_NOTE")
                            .title("1on1相談メモ #" + id)
                            .sourceType("GENERATED")
                            .direction("INTERNAL")
                            .counterpartyType("INTERNAL")
                            .transactionDate(LocalDate.now(clock))
                            .businessKey(businessKey)
                            .versionDiscriminator("v" + (clock.millis() % 1_000_000))
                            .originalName("private-note-" + id + ".txt")
                            .contentType("text/plain;charset=UTF-8")
                            .changeReason("1on1相談メモ更新")
                            .build(),
                    new java.io.ByteArrayInputStream(note.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        oneOnOneMapper.update(null, new UpdateWrapper<OneOnOneRequest>()
                .eq("id", id)
                .set("private_note_ref", String.valueOf(documentId))
                .set("updated_at", LocalDateTime.now(clock)));
        return toDto(require(id), true, true);
    }

    // ----------------------------------------------------------------
    // 内部
    // ----------------------------------------------------------------

    private boolean canAccessPrivateNote() {
        String role = SecurityUtils.currentRole();
        if ("HR".equals(role)) {
            return true;
        }
        if ("管理者".equals(role)) {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            return authorizationService == null || authorizationService.isAllowed(auth, "one-on-one.confidential");
        }
        return false;
    }

    /** 管理画面の母集団（design §6.2）: HR/管理者=全件+private可視、マネージャー=組織scope、営業=担当要員。 */
    private Scope managementScope() {
        String role = SecurityUtils.currentRole();
        switch (role == null ? "" : role) {
            case "HR" -> {
                return new Scope(null, Set.of(), true);
            }
            case "管理者" -> {
                return new Scope(null, Set.of(), canAccessPrivateNote());
            }
            case "マネージャー" -> {
                if (organizationScopeService.hasFullAccess()) {
                    return new Scope(null, Set.of(), false);
                }
                Set<Long> allowed = organizationScopeService.allowedEngineerIds(LocalDate.now(clock));
                return new Scope(allowed == null ? Set.of() : new HashSet<>(allowed),
                        ownOneOnOneRequestIds(), false);
            }
            case "営業" -> {
                Set<Long> own = engineerSalesService.list(new LambdaQueryWrapper<com.ses.entity.EngineerSales>()
                                .eq(com.ses.entity.EngineerSales::getSalesUserId, SecurityUtils.currentUserId())
                                .isNull(com.ses.entity.EngineerSales::getReleasedAt))
                        .stream().map(com.ses.entity.EngineerSales::getEngineerId).collect(Collectors.toSet());
                return new Scope(own.isEmpty() ? Set.of() : own, ownOneOnOneRequestIds(), false);
            }
            default -> throw BusinessException.of(403, "error.accessDenied");
        }
    }

    /** 相手が異動・担当解除されても、自分が相手（counterpart）または予定主催者である1on1は保持する（#1502）。 */
    private Set<Long> ownOneOnOneRequestIds() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            return Set.of();
        }
        Set<Long> ids = oneOnOneMapper.selectList(new LambdaQueryWrapper<OneOnOneRequest>()
                        .eq(OneOnOneRequest::getCounterpartUserId, userId))
                .stream().map(OneOnOneRequest::getId).collect(Collectors.toCollection(HashSet::new));
        if (interviewScheduleMapper != null) {
            String tenantId = SecurityUtils.currentTenantId();
            LambdaQueryWrapper<com.ses.entity.InterviewSchedule> sq =
                    new LambdaQueryWrapper<com.ses.entity.InterviewSchedule>()
                            .eq(com.ses.entity.InterviewSchedule::getSubjectType, "ONE_ON_ONE")
                            .eq(com.ses.entity.InterviewSchedule::getOrganizerUserId, userId);
            if (tenantId != null && !tenantId.isBlank()) {
                sq.eq(com.ses.entity.InterviewSchedule::getTenantId, tenantId);
            }
            interviewScheduleMapper.selectList(sq).stream()
                    .map(com.ses.entity.InterviewSchedule::getSubjectId)
                    .filter(Objects::nonNull)
                    .forEach(ids::add);
        }
        return ids;
    }

    private void assertManagementAction(OneOnOneRequest request) {
        Scope scope = managementScope();
        assertScope(request, scope);
        String role = SecurityUtils.currentRole();
        // 日程確定/実施済/取消は担当営業・上長（counterpart）またはHR/管理者/マネージャー
        if ("営業".equals(role)) {
            if (!Objects.equals(request.getCounterpartUserId(), SecurityUtils.currentUserId())) {
                throw BusinessException.of(403, "error.oneOnOne.notCounterpart");
            }
        }
    }

    private void assertScope(OneOnOneRequest request, Scope scope) {
        if (scope.engineerIds() == null) {
            return;
        }
        if (request.getEngineerId() != null && scope.engineerIds().contains(request.getEngineerId())) {
            return;
        }
        if (request.getId() != null && scope.ownRequestIds().contains(request.getId())) {
            return;
        }
        throw BusinessException.of(404, "error.organization.scope.notFound");
    }

    private void casStatus(OneOnOneRequest request, String target) {
        int updated = oneOnOneMapper.update(null, new UpdateWrapper<OneOnOneRequest>()
                .eq("id", request.getId()).eq("status", request.getStatus())
                .set("status", target)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private OneOnOneRequest requireOwned(Long engineerId, Long id) {
        if (id == null || engineerId == null) {
            throw BusinessException.of(404, "error.oneOnOne.notFound");
        }
        OneOnOneRequest request = oneOnOneMapper.selectOne(new LambdaQueryWrapper<OneOnOneRequest>()
                .eq(OneOnOneRequest::getId, id)
                .eq(OneOnOneRequest::getEngineerId, engineerId));
        if (request == null) {
            throw BusinessException.of(404, "error.oneOnOne.notFound");
        }
        return request;
    }

    private OneOnOneRequest require(Long id) {
        OneOnOneRequest request = id == null ? null : oneOnOneMapper.selectById(id);
        if (request == null) {
            throw BusinessException.of(404, "error.oneOnOne.notFound");
        }
        return request;
    }

    private Page<OneOnOneDto> toDtoPage(Page<OneOnOneRequest> page, boolean withPrivateNote, boolean management) {
        Set<Long> engineerIds = page.getRecords().stream().map(OneOnOneRequest::getEngineerId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> userIds = page.getRecords().stream().map(OneOnOneRequest::getCounterpartUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> engineerNames = engineerIds.isEmpty() ? Map.of()
                : engineerMapper.selectBatchIds(engineerIds).stream()
                .collect(Collectors.toMap(Engineer::getId,
                        e -> e.getFullName() == null ? "" : e.getFullName()));
        Map<Long, String> userNames = userIds.isEmpty() ? Map.of()
                : sysUserMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(SysUser::getId,
                        u -> u.getRealName() == null ? "" : u.getRealName()));
        List<OneOnOneDto> dtos = page.getRecords().stream()
                .map(r -> toDto(r, withPrivateNote, management, engineerNames.get(r.getEngineerId()),
                        userNames.get(r.getCounterpartUserId())))
                .toList();
        Page<OneOnOneDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(dtos);
        return result;
    }

    private OneOnOneDto toDto(OneOnOneRequest request, boolean withPrivateNote, boolean management) {
        return toDto(request, withPrivateNote, management,
                engineerNameOf(request.getEngineerId()), userNameOf(request.getCounterpartUserId()));
    }

    private OneOnOneDto toDto(OneOnOneRequest request, boolean withPrivateNote, boolean management,
                              String engineerName, String counterpartName) {
        List<LocalDate> dates = readDates(request.getCandidateDatesJson());
        return new OneOnOneDto(request.getId(), request.getEngineerId(), engineerName,
                request.getCounterpartUserId(), counterpartName, dates, request.getScheduledAt(),
                request.getStatus(), request.getEmployeeVisibleNote(),
                // 取消理由は管理側の判断記録であり、要員本人のAPI応答には含めない（#519）。
                management ? request.getCancellationReason() : null,
                withPrivateNote ? request.getPrivateNoteRef() : null, request.getCreatedAt(),
                management && withPrivateNote);
    }

    private String engineerNameOf(Long engineerId) {
        if (engineerId == null) {
            return null;
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
        return engineer == null ? null : engineer.getFullName();
    }

    private String userNameOf(Long userId) {
        if (userId == null) {
            return null;
        }
        SysUser user = sysUserMapper.selectById(userId);
        return user == null ? null : user.getRealName();
    }

    private List<LocalDate> readDates(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("1on1 JSONのシリアライズに失敗しました", e);
        }
    }

    private Long linkedUserId(Long engineerId) {
        EngineerAccountLink link = accountLinkService.findByEngineerId(engineerId);
        return link == null ? null : link.getSysUserId();
    }

    private record Scope(Set<Long> engineerIds, Set<Long> ownRequestIds, boolean withPrivateNote) {
    }
}
