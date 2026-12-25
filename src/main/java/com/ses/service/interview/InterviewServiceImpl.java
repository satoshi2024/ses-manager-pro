package com.ses.service.interview;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.common.util.TemplateRenderer;
import com.ses.dto.mail.MailAttachment;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Candidate;
import com.ses.entity.CustomerContact;
import com.ses.entity.EmailTemplate;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSales;
import com.ses.entity.InterviewHistory;
import com.ses.entity.InterviewMail;
import com.ses.entity.InterviewParticipant;
import com.ses.entity.InterviewReminder;
import com.ses.entity.InterviewSchedule;
import com.ses.entity.InterviewSlot;
import com.ses.entity.LeaveRequest;
import com.ses.entity.OneOnOneRequest;
import com.ses.entity.Proposal;
import com.ses.entity.SysUser;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.EmailTemplateMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.InterviewHistoryMapper;
import com.ses.mapper.InterviewMailMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.InterviewReminderMapper;
import com.ses.mapper.InterviewScheduleMapper;
import com.ses.mapper.InterviewSlotMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.mapper.MailDeliveryMapper;
import com.ses.mapper.OneOnOneRequestMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.MailService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 面談の共通予定（#1254/#1255）。
 * 一覧は種類ごとに範囲を service で確かめる（interview.* だけで全部返さない）。
 * 提案=データ範囲、候補者=管理者・営業・HR（マネージャー不可）、
 * 1on1=OneOnOneRequestServiceImpl.managementScope と同じ母集団（機密メモは扱わない）。
 */
@Service
@RequiredArgsConstructor
public class InterviewServiceImpl implements InterviewService {

    static final Set<String> SUBJECT_TYPES = Set.of("PROPOSAL", "CANDIDATE", "ONE_ON_ONE");
    static final Set<String> KINDS = Set.of("CLIENT_MEETING", "WORKPLACE_VISIT", "RECRUIT_INTERVIEW", "ONE_ON_ONE");
    static final Set<String> CONTRACT_FORMS = Set.of("OUTSOURCING", "DISPATCH", "TEMP_TO_PERM", "UNDECIDED");
    static final Set<String> LOCATION_TYPES = Set.of("ONSITE", "ONLINE", "PHONE");
    static final Set<String> STATUSES = Set.of("ADJUSTING", "CONFIRMED", "DONE", "CANCELLED", "NO_SHOW");

    private final InterviewScheduleMapper scheduleMapper;
    private final InterviewParticipantMapper participantMapper;
    private final InterviewHistoryMapper historyMapper;
    private final InterviewSlotMapper slotMapper;
    private final InterviewMailMapper interviewMailMapper;
    private final InterviewReminderMapper reminderMapper;
    private final ProposalMapper proposalMapper;
    private final ProjectMapper projectMapper;
    private final CandidateMapper candidateMapper;
    private final OneOnOneRequestMapper oneOnOneMapper;
    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;
    private final CustomerContactMapper customerContactMapper;
    private final EngineerSalesMapper engineerSalesMapper;
    private final LeaveRequestMapper leaveRequestMapper;
    private final EmailTemplateMapper emailTemplateMapper;
    private final MailDeliveryMapper mailDeliveryMapper;
    private final EngineerAccountLinkService accountLinkService;
    private final NotificationService notificationService;
    private final MailService mailService;
    private final IcsGenerator icsGenerator;
    private final Clock clock;

    @Autowired(required = false)
    private DataScopeService dataScopeService;
    @Autowired(required = false)
    private OrganizationScopeService organizationScopeService;
    @Autowired(required = false)
    private SystemConfigService systemConfigService;
    @Autowired(required = false)
    private ObjectProvider<CalendarConnectionService> calendarConnectionService;

    @Value("${app.mail.from:noreply@example.com}")
    private String mailFrom;

    // ------------------------------------------------------------ 一覧・詳細

    @Override
    @Transactional(readOnly = true)
    public Page<InterviewDto> list(String subjectType, String status, Long organizerUserId, String kind,
                                   LocalDateTime from, LocalDateTime to, long current, long size) {
        String tenantId = tenant();
        Scope scope = scope();
        LambdaQueryWrapper<InterviewSchedule> query = new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getTenantId, tenantId)
                .orderByAsc(InterviewSchedule::getStartAt).orderByAsc(InterviewSchedule::getId);
        // 種類ごとの範囲を OR で組む。見られない種類は条件自体に入れない（件数にも数えない）。
        query.and(w -> {
            boolean any = false;
            if (scope.proposalIds() != null || scope.allProposals()) {
                any = true;
                w.or(s -> {
                    s.eq(InterviewSchedule::getSubjectType, "PROPOSAL");
                    if (!scope.allProposals()) {
                        if (scope.proposalIds().isEmpty()) s.eq(InterviewSchedule::getId, -1L);
                        else s.in(InterviewSchedule::getSubjectId, scope.proposalIds());
                    }
                });
            }
            if (scope.candidates()) {
                any = true;
                w.or(s -> s.eq(InterviewSchedule::getSubjectType, "CANDIDATE"));
            }
            if (scope.oneOnOneIds() != null || scope.allOneOnOnes()) {
                any = true;
                w.or(s -> {
                    s.eq(InterviewSchedule::getSubjectType, "ONE_ON_ONE");
                    if (!scope.allOneOnOnes()) {
                        if (scope.oneOnOneIds().isEmpty()) s.eq(InterviewSchedule::getId, -1L);
                        else s.in(InterviewSchedule::getSubjectId, scope.oneOnOneIds());
                    }
                });
            }
            if (!any) {
                w.eq(InterviewSchedule::getId, -1L);
            }
        });
        if (subjectType != null && !subjectType.isBlank()) query.eq(InterviewSchedule::getSubjectType, subjectType);
        if (status != null && !status.isBlank()) query.eq(InterviewSchedule::getStatus, status);
        if (organizerUserId != null) query.eq(InterviewSchedule::getOrganizerUserId, organizerUserId);
        if (kind != null && !kind.isBlank()) query.eq(InterviewSchedule::getKind, kind);
        if (from != null) query.ge(InterviewSchedule::getStartAt, from);
        if (to != null) query.lt(InterviewSchedule::getStartAt, to);
        Page<InterviewSchedule> page = scheduleMapper.selectPage(PageUtils.safePage(current, size), query);
        Page<InterviewDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(toListDtos(page.getRecords()));
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public InterviewDto detail(Long id) {
        return toDto(requireVisible(id), List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public InterviewDto nextForSubject(String subjectType, Long subjectId) {
        assertSubjectVisible(subjectType, subjectId);
        InterviewSchedule next = scheduleMapper.selectOne(new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getTenantId, tenant())
                .eq(InterviewSchedule::getSubjectType, subjectType)
                .eq(InterviewSchedule::getSubjectId, subjectId)
                .in(InterviewSchedule::getStatus, "ADJUSTING", "CONFIRMED")
                .ge(InterviewSchedule::getStartAt, LocalDateTime.now(clock).minusHours(12))
                .orderByAsc(InterviewSchedule::getStartAt).last("LIMIT 1"));
        return next == null ? null : toDto(next, List.of());
    }

    @Override
    @Transactional(readOnly = true)
    public long futureCount(String subjectType, Long subjectId) {
        assertSubjectVisible(subjectType, subjectId);
        return scheduleMapper.selectCount(futureQuery(subjectType, subjectId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int cancelFuture(String subjectType, Long subjectId) {
        assertSubjectVisible(subjectType, subjectId);
        List<InterviewSchedule> futures = scheduleMapper.selectList(futureQuery(subjectType, subjectId));
        int cancelled = 0;
        for (InterviewSchedule s : futures) {
            boolean wasConfirmed = "CONFIRMED".equals(s.getStatus());
            if (wasConfirmed) {
                s.setCalendarSequence(s.getCalendarSequence() + 1);
            }
            if (transition(s, "CANCELLED", null, true)) {
                cancelled++;
                // 単件cancelと同じく、確定済みは参加者通知と外部カレンダーの取消同期を行う
                if (wasConfirmed) {
                    notifyParticipants(s, "INTERVIEW_CANCELLED");
                    enqueueSync(s, true);
                }
            }
        }
        return cancelled;
    }

    private LambdaQueryWrapper<InterviewSchedule> futureQuery(String subjectType, Long subjectId) {
        return new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getTenantId, tenant())
                .eq(InterviewSchedule::getSubjectType, subjectType)
                .eq(InterviewSchedule::getSubjectId, subjectId)
                .in(InterviewSchedule::getStatus, "ADJUSTING", "CONFIRMED")
                .ge(InterviewSchedule::getStartAt, LocalDateTime.now(clock));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MyInterviewDto> myInterviews(Long engineerId) {
        if (engineerId == null) return List.of();
        List<InterviewParticipant> mine = participantMapper.selectList(
                new LambdaQueryWrapper<InterviewParticipant>()
                        .eq(InterviewParticipant::getTenantId, tenant())
                        .eq(InterviewParticipant::getParticipantType, "ENGINEER")
                        .eq(InterviewParticipant::getParticipantId, engineerId));
        if (mine.isEmpty()) return List.of();
        Set<Long> ids = mine.stream().map(InterviewParticipant::getScheduleId).collect(Collectors.toSet());
        return scheduleMapper.selectBatchIds(ids).stream()
                .filter(s -> tenant().equals(s.getTenantId()))
                .sorted((a, b) -> a.getStartAt().compareTo(b.getStartAt()))
                .map(s -> new MyInterviewDto(s.getId(), s.getKind(), s.getStartAt(), s.getEndAt(),
                        s.getLocationType(), s.getLocationText(), s.getMeetingUrl(), s.getStatus()))
                .toList();
    }

    // ------------------------------------------------------------ 登録・更新・状態

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto create(SaveRequest request) {
        InterviewSchedule schedule = new InterviewSchedule();
        schedule.setTenantId(tenant());
        applyRequest(schedule, request, true);
        assertSubjectVisible(schedule.getSubjectType(), schedule.getSubjectId());
        validate(schedule);
        schedule.setStatus("ADJUSTING");
        schedule.setCalendarUid("interview-" + UUID.randomUUID() + "@ses-manager-pro");
        schedule.setCalendarSequence(0);
        schedule.setVersion(0);
        if (schedule.getOrganizerUserId() == null) {
            schedule.setOrganizerUserId(SecurityUtils.currentUserId());
        }
        scheduleMapper.insert(schedule);
        replaceParticipants(schedule, request.participants());
        history(schedule, "CREATE", null, summary(schedule));
        // 段階は自動で変えない（画面の確認で既存のchangeStatus/changeStageを呼ぶ）。
        return toDto(schedule, warnings(schedule));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto update(Long id, SaveRequest request) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, request.version());
        String before = summary(schedule);
        boolean timeOrPlaceChanged = !Objects.equals(schedule.getStartAt(), request.startAt())
                || !Objects.equals(schedule.getLocationText(), request.locationText())
                || !Objects.equals(schedule.getMeetingUrl(), request.meetingUrl())
                || !Objects.equals(schedule.getLocationType(), request.locationType());
        applyRequest(schedule, request, false);
        validate(schedule);
        if (timeOrPlaceChanged) {
            schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
        }
        casUpdate(schedule, request.version());
        if (request.participants() != null) {
            replaceParticipants(schedule, request.participants());
        }
        history(schedule, "UPDATE", before, summary(schedule));
        if ("CONFIRMED".equals(schedule.getStatus())) {
            notifyParticipants(schedule, "INTERVIEW_CHANGED");
            enqueueSync(schedule, false);
        }
        return toDto(requireVisible(id), warnings(schedule));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto confirm(Long id, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!"ADJUSTING".equals(schedule.getStatus())) throw invalidTransition(schedule, "CONFIRMED");
        validate(schedule);
        transition(schedule, "CONFIRMED", version, false);
        notifyParticipants(schedule, "INTERVIEW_CONFIRMED");
        enqueueSync(schedule, false);
        return toDto(requireVisible(id), warnings(schedule));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto reschedule(Long id, LocalDateTime startAt, LocalDateTime endAt, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!Set.of("ADJUSTING", "CONFIRMED").contains(schedule.getStatus())) {
            throw invalidTransition(schedule, "RESCHEDULE");
        }
        if (startAt == null) throw BusinessException.of(400, "error.interview.startRequired");
        String before = summary(schedule);
        schedule.setStartAt(startAt);
        schedule.setEndAt(endAt == null ? startAt.plusMinutes(60) : endAt);
        validate(schedule);
        schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
        casUpdate(schedule, version);
        history(schedule, "RESCHEDULE", before, summary(schedule));
        if ("CONFIRMED".equals(schedule.getStatus())) {
            notifyParticipants(schedule, "INTERVIEW_CHANGED");
            enqueueSync(schedule, false);
        }
        return toDto(requireVisible(id), warnings(schedule));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto complete(Long id, String resultMemo, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!"CONFIRMED".equals(schedule.getStatus())) throw invalidTransition(schedule, "DONE");
        if (resultMemo != null) schedule.setResultMemo(resultMemo);
        transition(schedule, "DONE", version, false);
        return toDto(requireVisible(id), List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto cancel(Long id, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!Set.of("ADJUSTING", "CONFIRMED").contains(schedule.getStatus())) {
            throw invalidTransition(schedule, "CANCELLED");
        }
        boolean wasConfirmed = "CONFIRMED".equals(schedule.getStatus());
        schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
        transition(schedule, "CANCELLED", version, false);
        if (wasConfirmed) {
            notifyParticipants(schedule, "INTERVIEW_CANCELLED");
            enqueueSync(schedule, true);
        }
        return toDto(requireVisible(id), List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto noShow(Long id, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!"CONFIRMED".equals(schedule.getStatus())) throw invalidTransition(schedule, "NO_SHOW");
        transition(schedule, "NO_SHOW", version, false);
        return toDto(requireVisible(id), List.of());
    }

    /** 状態CAS。version指定時は同時更新を409にする。 */
    private boolean transition(InterviewSchedule schedule, String target, Integer version, boolean internal) {
        String before = summary(schedule);
        UpdateWrapper<InterviewSchedule> update = new UpdateWrapper<InterviewSchedule>()
                .eq("id", schedule.getId()).eq("tenant_id", schedule.getTenantId())
                .eq("status", schedule.getStatus())
                .set("status", target)
                .set("calendar_sequence", schedule.getCalendarSequence())
                .set("result_memo", schedule.getResultMemo())
                .set("version", schedule.getVersion() + 1)
                .set("updated_at", LocalDateTime.now(clock));
        if (version != null) update.eq("version", version);
        int updated = scheduleMapper.update(null, update);
        if (updated != 1) {
            if (internal) return false;
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        schedule.setStatus(target);
        schedule.setVersion(schedule.getVersion() + 1);
        history(schedule, target, before, summary(schedule));
        return true;
    }

    private void casUpdate(InterviewSchedule schedule, Integer version) {
        int updated = scheduleMapper.update(null, new UpdateWrapper<InterviewSchedule>()
                .eq("id", schedule.getId()).eq("tenant_id", schedule.getTenantId())
                .eq("version", version)
                .set("kind", schedule.getKind()).set("round_no", schedule.getRoundNo())
                .set("expected_contract_form", schedule.getExpectedContractForm())
                .set("worker_requested_flag", schedule.getWorkerRequestedFlag())
                .set("worker_requested_date", schedule.getWorkerRequestedDate())
                .set("start_at", schedule.getStartAt()).set("end_at", schedule.getEndAt())
                .set("location_type", schedule.getLocationType())
                .set("location_text", schedule.getLocationText())
                .set("meeting_url", schedule.getMeetingUrl())
                .set("organizer_user_id", schedule.getOrganizerUserId())
                .set("internal_memo", schedule.getInternalMemo())
                .set("result_memo", schedule.getResultMemo())
                .set("calendar_sequence", schedule.getCalendarSequence())
                .set("version", version + 1)
                .set("updated_at", LocalDateTime.now(clock)));
        if (updated != 1) throw BusinessException.of(409, "error.common.optimisticLock");
        schedule.setVersion(version + 1);
    }

    private void applyRequest(InterviewSchedule schedule, SaveRequest request, boolean creating) {
        if (request == null) throw BusinessException.of(400, "error.interview.invalid");
        if (creating) {
            schedule.setSubjectType(request.subjectType());
            schedule.setSubjectId(request.subjectId());
        }
        schedule.setKind(request.kind());
        schedule.setRoundNo(request.roundNo() == null ? 1 : request.roundNo());
        schedule.setExpectedContractForm(request.expectedContractForm());
        schedule.setWorkerRequestedFlag(Boolean.TRUE.equals(request.workerRequested()) ? 1 : 0);
        schedule.setWorkerRequestedDate(request.workerRequestedDate());
        schedule.setStartAt(request.startAt());
        schedule.setEndAt(request.endAt() == null && request.startAt() != null
                ? request.startAt().plusMinutes(60) : request.endAt());
        schedule.setLocationType(request.locationType() == null ? "ONSITE" : request.locationType());
        schedule.setLocationText(blankToNull(request.locationText()));
        schedule.setMeetingUrl(blankToNull(request.meetingUrl()));
        if (request.organizerUserId() != null) schedule.setOrganizerUserId(request.organizerUserId());
        schedule.setInternalMemo(request.internalMemo());
        schedule.setResultMemo(request.resultMemo());
    }

    private void validate(InterviewSchedule s) {
        if (!SUBJECT_TYPES.contains(s.getSubjectType()) || s.getSubjectId() == null
                || !KINDS.contains(s.getKind())) {
            throw BusinessException.of(400, "error.interview.invalid");
        }
        if (s.getStartAt() == null) throw BusinessException.of(400, "error.interview.startRequired");
        if (s.getEndAt() == null || !s.getEndAt().isAfter(s.getStartAt())) {
            throw BusinessException.of(400, "error.interview.invalidTimeRange");
        }
        if (!LOCATION_TYPES.contains(s.getLocationType())) {
            throw BusinessException.of(400, "error.interview.invalidLocationType");
        }
        if (s.getMeetingUrl() != null && !s.getMeetingUrl().startsWith("https://")) {
            throw BusinessException.of(400, "error.interview.meetingUrlHttpsOnly");
        }
        if ("PROPOSAL".equals(s.getSubjectType())) {
            if (s.getExpectedContractForm() == null || !CONTRACT_FORMS.contains(s.getExpectedContractForm())) {
                throw BusinessException.of(400, "error.interview.contractFormRequired");
            }
        } else if (s.getExpectedContractForm() != null && !CONTRACT_FORMS.contains(s.getExpectedContractForm())) {
            throw BusinessException.of(400, "error.interview.invalid");
        }
        // 派遣: 事前面接の禁止。職場見学のみ・本人の希望と日付が必須（紹介予定派遣は面談可）。
        if ("DISPATCH".equals(s.getExpectedContractForm())) {
            if (!"WORKPLACE_VISIT".equals(s.getKind())) {
                throw BusinessException.of(400, "error.interview.dispatchMeetingForbidden");
            }
            if (!Integer.valueOf(1).equals(s.getWorkerRequestedFlag()) || s.getWorkerRequestedDate() == null) {
                throw BusinessException.of(400, "error.interview.workerRequestRequired");
            }
        }
    }

    /** 注意（保存はできる）: 重なり・準委任の指名注意・派遣へ変えた際の確定済み面談。 */
    private List<String> warnings(InterviewSchedule schedule) {
        List<String> warnings = new ArrayList<>();
        if ("OUTSOURCING".equals(schedule.getExpectedContractForm())) {
            warnings.add("interview.warning.outsourcingNomination");
        }
        if ("DISPATCH".equals(schedule.getExpectedContractForm()) && schedule.getId() != null) {
            long confirmedMeetings = scheduleMapper.selectCount(new LambdaQueryWrapper<InterviewSchedule>()
                    .eq(InterviewSchedule::getTenantId, schedule.getTenantId())
                    .eq(InterviewSchedule::getSubjectType, schedule.getSubjectType())
                    .eq(InterviewSchedule::getSubjectId, schedule.getSubjectId())
                    .ne(InterviewSchedule::getId, schedule.getId())
                    .eq(InterviewSchedule::getKind, "CLIENT_MEETING")
                    .eq(InterviewSchedule::getStatus, "CONFIRMED"));
            if (confirmedMeetings > 0) warnings.add("interview.warning.dispatchConfirmedMeetingRemains");
        }
        if (schedule.getId() != null && hasOverlap(schedule)) {
            warnings.add("interview.warning.overlap");
        }
        return warnings;
    }

    private boolean hasOverlap(InterviewSchedule schedule) {
        List<InterviewParticipant> participants = participantsOf(schedule.getId());
        Set<Long> userIds = new HashSet<>();
        Set<Long> engineerIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        participants.forEach(p -> {
            if ("USER".equals(p.getParticipantType()) && p.getParticipantId() != null) userIds.add(p.getParticipantId());
            if ("ENGINEER".equals(p.getParticipantType()) && p.getParticipantId() != null) engineerIds.add(p.getParticipantId());
        });
        if (userIds.isEmpty() && engineerIds.isEmpty()) return false;
        List<InterviewSchedule> overlapping = scheduleMapper.selectList(new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getTenantId, schedule.getTenantId())
                .ne(InterviewSchedule::getId, schedule.getId())
                .eq(InterviewSchedule::getStatus, "CONFIRMED")
                .lt(InterviewSchedule::getStartAt, schedule.getEndAt())
                .gt(InterviewSchedule::getEndAt, schedule.getStartAt()));
        for (InterviewSchedule other : overlapping) {
            if (other.getOrganizerUserId() != null && userIds.contains(other.getOrganizerUserId())) return true;
            for (InterviewParticipant p : participantsOf(other.getId())) {
                if ("USER".equals(p.getParticipantType()) && userIds.contains(p.getParticipantId())) return true;
                if ("ENGINEER".equals(p.getParticipantType()) && engineerIds.contains(p.getParticipantId())) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 候補日

    @Override
    @Transactional(readOnly = true)
    public List<SlotDto> slots(Long scheduleId) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        return slotMapper.selectList(new LambdaQueryWrapper<InterviewSlot>()
                        .eq(InterviewSlot::getTenantId, tenant())
                        .eq(InterviewSlot::getScheduleId, scheduleId)
                        .orderByAsc(InterviewSlot::getStartAt))
                .stream().map(slot -> toSlotDto(schedule, slot)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<SlotDto> addSlots(Long scheduleId, List<SlotInput> inputs) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        if (inputs == null || inputs.isEmpty()) throw BusinessException.of(400, "error.interview.slotRequired");
        long existing = slotMapper.selectCount(new LambdaQueryWrapper<InterviewSlot>()
                .eq(InterviewSlot::getScheduleId, scheduleId)
                .eq(InterviewSlot::getStatus, "CANDIDATE"));
        if (existing + inputs.size() > 10) throw BusinessException.of(400, "error.interview.slotLimit");
        for (SlotInput input : inputs) {
            if (input.startAt() == null) throw BusinessException.of(400, "error.interview.startRequired");
            InterviewSlot slot = new InterviewSlot();
            slot.setTenantId(tenant());
            slot.setScheduleId(scheduleId);
            slot.setStartAt(input.startAt());
            slot.setEndAt(input.endAt() == null ? input.startAt().plusMinutes(60) : input.endAt());
            if (!slot.getEndAt().isAfter(slot.getStartAt())) {
                throw BusinessException.of(400, "error.interview.invalidTimeRange");
            }
            slot.setStatus("CANDIDATE");
            slot.setVersion(0);
            slotMapper.insert(slot);
        }
        history(schedule, "SLOTS_ADDED", null, inputs.size() + " slots");
        return slots(scheduleId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto confirmSlot(Long scheduleId, Long slotId, Integer version) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        requireVersion(schedule, version);
        InterviewSlot slot = slotMapper.selectOne(new LambdaQueryWrapper<InterviewSlot>()
                .eq(InterviewSlot::getId, slotId).eq(InterviewSlot::getScheduleId, scheduleId)
                .eq(InterviewSlot::getTenantId, tenant()));
        if (slot == null) throw BusinessException.of(404, "error.interview.slotNotFound");
        if (!"CANDIDATE".equals(slot.getStatus())) throw BusinessException.of(400, "error.interview.slotNotCandidate");
        String before = summary(schedule);
        schedule.setStartAt(slot.getStartAt());
        schedule.setEndAt(slot.getEndAt());
        validate(schedule);
        boolean wasAdjusting = "ADJUSTING".equals(schedule.getStatus());
        if (!wasAdjusting && !"CONFIRMED".equals(schedule.getStatus())) {
            throw invalidTransition(schedule, "CONFIRMED");
        }
        schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
        casUpdate(schedule, version);
        slotMapper.update(null, new UpdateWrapper<InterviewSlot>()
                .eq("schedule_id", scheduleId).eq("status", "CANDIDATE").ne("id", slotId)
                .set("status", "DECLINED").set("updated_at", LocalDateTime.now(clock)));
        slotMapper.update(null, new UpdateWrapper<InterviewSlot>()
                .eq("id", slotId).set("status", "CONFIRMED").set("updated_at", LocalDateTime.now(clock)));
        if (wasAdjusting) {
            InterviewSchedule fresh = requireVisible(scheduleId);
            transition(fresh, "CONFIRMED", null, false);
            schedule = fresh;
        }
        history(schedule, "SLOT_CONFIRMED", before, summary(schedule));
        notifyParticipants(schedule, "INTERVIEW_CONFIRMED");
        enqueueSync(schedule, false);
        return toDto(requireVisible(scheduleId), warnings(schedule));
    }

    @Override
    @Transactional(readOnly = true)
    public String slotCopyText(Long scheduleId, String language) {
        requireVisible(scheduleId);
        List<InterviewSlot> slots = slotMapper.selectList(new LambdaQueryWrapper<InterviewSlot>()
                .eq(InterviewSlot::getTenantId, tenant()).eq(InterviewSlot::getScheduleId, scheduleId)
                .eq(InterviewSlot::getStatus, "CANDIDATE").orderByAsc(InterviewSlot::getStartAt));
        boolean english = "en".equalsIgnoreCase(language);
        StringBuilder sb = new StringBuilder();
        sb.append(english ? "Please let us know which of the following times works for you:\n"
                : "下記の候補日時のうち、ご都合のよい日時をお知らせください。\n");
        int i = 1;
        for (InterviewSlot slot : slots) {
            sb.append(i++).append(") ");
            if (english) {
                sb.append(slot.getStartAt().format(DateTimeFormatter.ofPattern("EEE, MMM d HH:mm", java.util.Locale.ENGLISH)))
                        .append("-").append(slot.getEndAt().format(DateTimeFormatter.ofPattern("HH:mm")));
            } else {
                sb.append(slot.getStartAt().getMonthValue()).append("月")
                        .append(slot.getStartAt().getDayOfMonth()).append("日（")
                        .append(dayOfWeekJa(slot.getStartAt().getDayOfWeek())).append("）")
                        .append(slot.getStartAt().format(DateTimeFormatter.ofPattern("HH:mm")))
                        .append("〜").append(slot.getEndAt().format(DateTimeFormatter.ofPattern("HH:mm")));
            }
            sb.append("\n");
        }
        return sb.toString().stripTrailing();
    }

    private SlotDto toSlotDto(InterviewSchedule schedule, InterviewSlot slot) {
        // 社内参加者の確定済み予定・要員の承認済み休暇・外部カレンダー空き時間と重なれば印を付ける。
        // 休暇は「予定あり」だけ（理由は出さない）。
        boolean busy = false;
        String reason = null;
        List<InterviewParticipant> participants = participantsOf(schedule.getId());
        Set<Long> userIds = new HashSet<>();
        Set<Long> engineerIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        participants.forEach(p -> {
            if ("USER".equals(p.getParticipantType()) && p.getParticipantId() != null) userIds.add(p.getParticipantId());
            if ("ENGINEER".equals(p.getParticipantType()) && p.getParticipantId() != null) engineerIds.add(p.getParticipantId());
        });
        InterviewSchedule probe = new InterviewSchedule();
        probe.setId(schedule.getId());
        probe.setTenantId(schedule.getTenantId());
        probe.setStartAt(slot.getStartAt());
        probe.setEndAt(slot.getEndAt());
        probe.setOrganizerUserId(schedule.getOrganizerUserId());
        if (hasOverlap(probe)) {
            busy = true;
            reason = "BUSY";
        }
        if (!busy && !engineerIds.isEmpty()) {
            long leaves = leaveRequestMapper.selectCount(new LambdaQueryWrapper<LeaveRequest>()
                    .in(LeaveRequest::getEngineerId, engineerIds)
                    .eq(LeaveRequest::getStatus, "承認済")
                    .le(LeaveRequest::getStartDate, slot.getEndAt().toLocalDate())
                    .ge(LeaveRequest::getEndDate, slot.getStartAt().toLocalDate()));
            if (leaves > 0) {
                busy = true;
                reason = "BUSY";
            }
        }
        if (!busy && calendarConnectionService != null && !userIds.isEmpty()) {
            CalendarConnectionService service = calendarConnectionService.getIfAvailable();
            if (service != null) {
                CalendarConnectionService.FreeBusyResult result =
                        service.freeBusy(List.copyOf(userIds), slot.getStartAt(), slot.getEndAt());
                if (result.unknown()) {
                    reason = "UNKNOWN";
                } else if (result.busy().stream().anyMatch(b ->
                        b.startAt().isBefore(slot.getEndAt()) && b.endAt().isAfter(slot.getStartAt()))) {
                    busy = true;
                    reason = "BUSY";
                }
            }
        }
        return new SlotDto(slot.getId(), slot.getStartAt(), slot.getEndAt(), slot.getStatus(), busy, reason);
    }

    // ------------------------------------------------------------ 案内メール

    @Override
    @Transactional(readOnly = true)
    public MailPreview mailPreview(Long scheduleId, MailRequest request) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        List<InterviewParticipant> recipients = mailRecipients(schedule, request);
        InterviewParticipant firstRecipient = recipients.isEmpty() ? null : recipients.get(0);
        String[] subjectBody = subjectBody(schedule, request, firstRecipient);
        if (firstRecipient != null) {
            // 下書きでも送信時と同じく氏名を伏せる（高5）。
            boolean showName = Boolean.TRUE.equals(request.showEngineerName());
            subjectBody = new String[]{
                    maskEngineerName(schedule, subjectBody[0], firstRecipient, showName),
                    maskEngineerName(schedule, subjectBody[1], firstRecipient, showName)};
        }
        List<String> warnings = new ArrayList<>();
        warnings.add("interview.mail.replyNotImported");
        if (!Boolean.TRUE.equals(request.showEngineerName())) {
            warnings.add("interview.mail.engineerNameHidden");
        }
        return new MailPreview(subjectBody[0], subjectBody[1],
                recipients.stream().map(InterviewParticipant::getEmail).toList(), warnings);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<MailResultDto> sendMail(Long scheduleId, MailRequest request) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        String kind = mailKind(request);
        if ("CANCEL".equals(kind)) {
            schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
            scheduleMapper.update(null, new UpdateWrapper<InterviewSchedule>()
                    .eq("id", schedule.getId())
                    .set("calendar_sequence", schedule.getCalendarSequence())
                    .set("updated_at", LocalDateTime.now(clock)));
        }
        List<InterviewParticipant> recipients = mailRecipients(schedule, request);
        if (recipients.isEmpty()) throw BusinessException.of(400, "error.interview.mailRecipientRequired");
        boolean showName = Boolean.TRUE.equals(request.showEngineerName());
        List<MailResultDto> results = new ArrayList<>();
        for (InterviewParticipant recipient : recipients) {
            String[] subjectBody = subjectBody(schedule, request, recipient);
            String subject = maskEngineerName(schedule, subjectBody[0], recipient, showName);
            String body = maskEngineerName(schedule, subjectBody[1], recipient, showName);
            String ics = buildIcs(schedule, recipient, kind, showName);
            String contentType = "text/calendar; charset=UTF-8; method="
                    + ("CANCEL".equals(kind) ? "CANCEL" : "REQUEST");
            MailDispatchResult dispatched = mailService.sendWithAttachment(
                    recipient.getEmail(), subject, body, null,
                    new MailAttachment("interview.ics", contentType, ics.getBytes(StandardCharsets.UTF_8)),
                    "INTERVIEW_" + kind);
            InterviewMail mail = new InterviewMail();
            mail.setTenantId(tenant());
            mail.setScheduleId(scheduleId);
            mail.setParticipantId(recipient.getId());
            mail.setMailDeliveryId(dispatched.getDeliveryId());
            mail.setMailKind(kind);
            mail.setRecipient(recipient.getEmail());
            mail.setStatus(dispatched.getStatus());
            mail.setSentAt(LocalDateTime.now(clock));
            interviewMailMapper.insert(mail);
            scheduleMapper.update(null, new UpdateWrapper<InterviewSchedule>()
                    .eq("id", scheduleId).set("last_mail_delivery_id", dispatched.getDeliveryId())
                    .set("updated_at", LocalDateTime.now(clock)));
            results.add(toMailDto(mail));
        }
        history(schedule, "MAIL_" + kind, null, results.size() + " recipients");
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public List<MailResultDto> mailHistory(Long scheduleId) {
        requireVisible(scheduleId);
        return interviewMailMapper.selectList(new LambdaQueryWrapper<InterviewMail>()
                        .eq(InterviewMail::getTenantId, tenant())
                        .eq(InterviewMail::getScheduleId, scheduleId)
                        .orderByDesc(InterviewMail::getId))
                .stream().map(this::toMailDto).toList();
    }

    private MailResultDto toMailDto(InterviewMail mail) {
        String status = mail.getStatus();
        if (mail.getMailDeliveryId() != null && mailDeliveryMapper != null) {
            com.ses.entity.MailDelivery delivery = mailDeliveryMapper.selectById(mail.getMailDeliveryId());
            if (delivery != null && delivery.getStatus() != null) status = delivery.getStatus();
        }
        return new MailResultDto(mail.getId(), mail.getParticipantId(), mail.getMailDeliveryId(),
                mail.getMailKind(), mail.getRecipient(), status, mail.getSentAt());
    }

    private String mailKind(MailRequest request) {
        String kind = request == null || request.mailKind() == null ? "INVITE" : request.mailKind();
        if (!Set.of("INVITE", "CHANGE", "CANCEL").contains(kind)) {
            throw BusinessException.of(400, "error.interview.invalidMailKind");
        }
        return kind;
    }

    private List<InterviewParticipant> mailRecipients(InterviewSchedule schedule, MailRequest request) {
        List<InterviewParticipant> participants = participantsOf(schedule.getId()).stream()
                .filter(p -> p.getEmail() != null && p.getEmail().contains("@"))
                .toList();
        if (request != null && request.participantIds() != null && !request.participantIds().isEmpty()) {
            Set<Long> wanted = new HashSet<>(request.participantIds());
            participants = participants.stream().filter(p -> wanted.contains(p.getId())).toList();
        }
        return participants;
    }

    private String[] subjectBody(InterviewSchedule schedule, MailRequest request,
                                 InterviewParticipant recipient) {
        String kind = mailKind(request);
        String subject = request == null ? null : request.subject();
        String body = request == null ? null : request.body();
        if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
            String templateType = switch (kind) {
                case "CHANGE" -> "面談変更";
                case "CANCEL" -> "面談取消";
                default -> "CANDIDATE".equals(schedule.getSubjectType()) ? "採用面接案内" : "面談案内";
            };
            EmailTemplate template = emailTemplateMapper == null ? null
                    : emailTemplateMapper.selectOne(new LambdaQueryWrapper<EmailTemplate>()
                            .eq(EmailTemplate::getTemplateType, templateType)
                            .orderByAsc(EmailTemplate::getId).last("LIMIT 1"));
            if (template != null) {
                if (subject == null || subject.isBlank()) subject = template.getSubjectTemplate();
                if (body == null || body.isBlank()) body = template.getBodyTemplate();
            } else {
                if (subject == null || subject.isBlank()) subject = "【面談のご案内】{interview_datetime}";
                if (body == null || body.isBlank()) {
                    body = "{participant_name}様\n\n日時: {interview_datetime}\n場所: {interview_location}\n"
                            + "参加者: {participant_names}\n対象: {engineer_initial}様";
                }
            }
        }
        Map<String, String> params = mailParams(schedule, recipient,
                Boolean.TRUE.equals(request == null ? null : request.showEngineerName()));
        return new String[]{TemplateRenderer.render(subject, params), TemplateRenderer.render(body, params)};
    }

    private Map<String, String> mailParams(InterviewSchedule schedule, InterviewParticipant recipient,
                                           boolean showEngineerName) {
        List<InterviewParticipant> participants = participantsOf(schedule.getId());
        String participantNames = participants.stream()
                .map(p -> displayNameForMail(p, showEngineerName))
                .collect(Collectors.joining("、"));
        InterviewParticipant engineer = participants.stream()
                .filter(p -> "ENGINEER".equals(p.getParticipantType())).findFirst().orElse(null);
        // イニシャル未登録でも氏名を代わりに出さない（高5）。決まった語にする。
        String engineerInitial = engineer == null ? "" : engineerLabel(engineer);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("interview_datetime", formatDateTime(schedule.getStartAt())
                + "〜" + schedule.getEndAt().format(DateTimeFormatter.ofPattern("HH:mm")));
        params.put("interview_date", formatDateTime(schedule.getStartAt()));
        params.put("interview_location", locationLabel(schedule));
        params.put("meeting_url", schedule.getMeetingUrl() == null ? "" : schedule.getMeetingUrl());
        params.put("participant_name", recipient == null ? "" : displayNameForMail(recipient, showEngineerName));
        params.put("participant_names", participantNames);
        params.put("engineer_initial", showEngineerName && engineer != null
                ? engineer.getDisplayName() : engineerInitial);
        params.put("engineer_name", showEngineerName && engineer != null ? engineer.getDisplayName() : engineerInitial);
        return params;
    }

    /** 社外向けの要員表示。イニシャルが無ければ氏名ではなく「要員」（高5）。 */
    private String engineerLabel(InterviewParticipant participant) {
        return participant.getInitialName() == null || participant.getInitialName().isBlank()
                ? "要員" : participant.getInitialName();
    }

    private String displayNameForMail(InterviewParticipant participant, boolean showEngineerName) {
        if ("ENGINEER".equals(participant.getParticipantType()) && !showEngineerName) {
            return engineerLabel(participant);
        }
        return participant.getDisplayName();
    }

    /** 社外宛てでは要員氏名を初期値で出さない（担当者が選んだときだけ）。社内メモは元々入れない。 */
    private String maskEngineerName(InterviewSchedule schedule, String text,
                                    InterviewParticipant recipient, boolean showEngineerName) {
        if (text == null || showEngineerName || !Integer.valueOf(1).equals(recipient.getExternalFlag())) {
            return text;
        }
        String result = text;
        for (InterviewParticipant p : participantsOf(schedule.getId())) {
            if ("ENGINEER".equals(p.getParticipantType()) && p.getDisplayName() != null
                    && !p.getDisplayName().isBlank()) {
                result = result.replace(p.getDisplayName(), engineerLabel(p));
            }
        }
        return result;
    }

    private String buildIcs(InterviewSchedule schedule, InterviewParticipant recipient,
                            String kind, boolean showEngineerName) {
        boolean cancel = "CANCEL".equals(kind);
        String summary = "ONE_ON_ONE".equals(schedule.getKind()) ? "1on1"
                : ("WORKPLACE_VISIT".equals(schedule.getKind()) ? "職場見学" : "面談");
        String description = "日時: " + formatDateTime(schedule.getStartAt())
                + (schedule.getMeetingUrl() == null ? "" : "\n" + schedule.getMeetingUrl());
        description = maskEngineerName(schedule, description, recipient, showEngineerName);
        summary = maskEngineerName(schedule, summary, recipient, showEngineerName);
        return icsGenerator.generate(cancel ? "CANCEL" : "REQUEST", List.of(new IcsGenerator.IcsEvent(
                schedule.getCalendarUid(), schedule.getCalendarSequence(),
                cancel ? "CANCEL" : "REQUEST", cancel ? "CANCELLED" : "CONFIRMED",
                summary, description, locationLabel(schedule),
                schedule.getStartAt(), schedule.getEndAt(),
                organizerEmail(schedule), recipient.getEmail(),
                displayNameForMail(recipient, showEngineerName))));
    }

    private String organizerEmail(InterviewSchedule schedule) {
        String from = mailFrom == null ? "" : mailFrom.trim();
        int lt = from.indexOf('<');
        int gt = from.indexOf('>');
        if (lt >= 0 && gt > lt) return from.substring(lt + 1, gt);
        return from.isBlank() ? "noreply@example.com" : from;
    }

    // ------------------------------------------------------------ 通知・1on1

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int dispatchReminders(LocalDateTime nowTokyo) {
        int dayBeforeHour = systemConfigService == null ? 17
                : systemConfigService.getInt("interview.reminder-day-before-hour", 17);
        int minutesBefore = systemConfigService == null ? 60
                : systemConfigService.getInt("interview.reminder-minutes-before", 60);
        List<InterviewSchedule> confirmed = scheduleMapper.selectList(new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getStatus, "CONFIRMED")
                .ge(InterviewSchedule::getStartAt, nowTokyo)
                .le(InterviewSchedule::getStartAt, nowTokyo.plusDays(2)));
        int sent = 0;
        for (InterviewSchedule schedule : confirmed) {
            LocalDateTime dayBeforeAt = schedule.getStartAt().toLocalDate().minusDays(1).atTime(dayBeforeHour, 0);
            if (!nowTokyo.isBefore(dayBeforeAt) && nowTokyo.isBefore(schedule.getStartAt())) {
                sent += remindOnce(schedule, "DAY_BEFORE");
            }
            LocalDateTime beforeAt = schedule.getStartAt().minusMinutes(minutesBefore);
            if (!nowTokyo.isBefore(beforeAt) && nowTokyo.isBefore(schedule.getStartAt())) {
                sent += remindOnce(schedule, "BEFORE_START");
            }
        }
        return sent;
    }

    private int remindOnce(InterviewSchedule schedule, String kind) {
        int sent = 0;
        java.util.Set<Long> engineerUserIds = engineerLinkedUserIds(schedule);
        for (Long userId : notificationUserIds(schedule)) {
            InterviewReminder reminder = new InterviewReminder();
            reminder.setTenantId(schedule.getTenantId());
            reminder.setScheduleId(schedule.getId());
            reminder.setUserId(userId);
            reminder.setReminderKind(kind);
            reminder.setScheduleStartAt(schedule.getStartAt());
            reminder.setNotifiedAt(LocalDateTime.now(clock));
            try {
                reminderMapper.insert(reminder);
            } catch (DuplicateKeyException e) {
                continue; // 2台同時でも1回だけ
            }
            // 要員本人は社内一覧（/interview/list）を開けないため本人画面へ寄せる。
            String linkUrl = engineerUserIds.contains(userId)
                    ? NotificationLinks.MY_INTERVIEWS : NotificationLinks.INTERVIEW_LIST;
            AccountingTenantContextHolder.runWithTenant(schedule.getTenantId(), () ->
                    notificationService.publishToUser(userId, "INTERVIEW_REMINDER",
                            "notification.title.INTERVIEW_REMINDER",
                            "面談が近づいています: " + formatDateTime(schedule.getStartAt()),
                            linkUrl,
                            "INTERVIEW_REMINDER:" + schedule.getId() + ":" + kind + ":"
                                    + schedule.getStartAt() + ":" + userId,
                            "interview"));
            sent++;
        }
        return sent;
    }

    private void notifyParticipants(InterviewSchedule schedule, String type) {
        java.util.Set<Long> engineerUserIds = engineerLinkedUserIds(schedule);
        for (Long userId : notificationUserIds(schedule)) {
            // 要員本人は社内一覧（/interview/list）を開けないため本人画面へ寄せる。
            notificationService.publishToUser(userId, type,
                    "notification.title." + type,
                    "面談: " + formatDateTime(schedule.getStartAt()),
                    engineerUserIds.contains(userId)
                            ? NotificationLinks.MY_INTERVIEWS : NotificationLinks.INTERVIEW_LIST,
                    type + ":" + schedule.getId() + ":" + schedule.getCalendarSequence() + ":" + userId,
                    "interview");
        }
    }

    /** 社内参加者＋ログインのある要員本人。相談の中身・機密メモは入れない。 */
    private Set<Long> notificationUserIds(InterviewSchedule schedule) {
        Set<Long> userIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        for (InterviewParticipant p : participantsOf(schedule.getId())) {
            if ("USER".equals(p.getParticipantType()) && p.getParticipantId() != null) {
                userIds.add(p.getParticipantId());
            }
        }
        userIds.addAll(engineerLinkedUserIds(schedule));
        return userIds;
    }

    /**
     * ENGINEER 参加者に紐づくログイン利用者（要員本人）。通知リンクを受信者ごとに
     * 本人画面（{@link NotificationLinks#MY_INTERVIEWS}）へ寄せる判定に使う。
     * 同じ利用者が社内参加者でもある場合は本人画面を優先する（要員ロールでも開けるため）。
     */
    private Set<Long> engineerLinkedUserIds(InterviewSchedule schedule) {
        Set<Long> userIds = new HashSet<>();
        if (accountLinkService == null) return userIds;
        for (InterviewParticipant p : participantsOf(schedule.getId())) {
            if ("ENGINEER".equals(p.getParticipantType()) && p.getParticipantId() != null) {
                var link = accountLinkService.findByEngineerId(p.getParticipantId());
                if (link != null && link.getSysUserId() != null) userIds.add(link.getSysUserId());
            }
        }
        return userIds;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void linkOneOnOneSchedule(Long oneOnOneId, LocalDateTime startAt, LocalDateTime endAt,
                                     String locationType, String locationText, String meetingUrl) {
        OneOnOneRequest request = oneOnOneMapper.selectById(oneOnOneId);
        if (request == null) return;
        InterviewSchedule existing = oneOnOneSchedule(oneOnOneId);
        List<ParticipantInput> participants = new ArrayList<>();
        Engineer engineer = engineerMapper.selectById(request.getEngineerId());
        if (engineer != null) {
            participants.add(new ParticipantInput("ENGINEER", engineer.getId(), engineer.getFullName(), null));
        }
        SysUser counterpart = sysUserMapper.selectById(request.getCounterpartUserId());
        if (counterpart != null) {
            participants.add(new ParticipantInput("USER", counterpart.getId(),
                    counterpart.getRealName(), counterpart.getEmail()));
        }
        if (existing == null) {
            InterviewSchedule schedule = new InterviewSchedule();
            schedule.setTenantId(tenant());
            schedule.setSubjectType("ONE_ON_ONE");
            schedule.setSubjectId(oneOnOneId);
            schedule.setKind("ONE_ON_ONE");
            schedule.setRoundNo(1);
            schedule.setStartAt(startAt);
            schedule.setEndAt(endAt == null ? startAt.plusMinutes(60) : endAt);
            schedule.setLocationType(locationType == null ? "ONSITE" : locationType);
            schedule.setLocationText(blankToNull(locationText));
            schedule.setMeetingUrl(blankToNull(meetingUrl));
            schedule.setStatus("CONFIRMED");
            schedule.setOrganizerUserId(request.getCounterpartUserId());
            schedule.setCalendarUid("interview-" + UUID.randomUUID() + "@ses-manager-pro");
            schedule.setCalendarSequence(0);
            schedule.setVersion(0);
            validate(schedule);
            scheduleMapper.insert(schedule);
            replaceParticipants(schedule, participants);
            history(schedule, "ONE_ON_ONE_LINKED", null, summary(schedule));
            notifyParticipants(schedule, "INTERVIEW_CONFIRMED");
            enqueueSync(schedule, false);
        } else {
            String before = summary(existing);
            existing.setStartAt(startAt);
            existing.setEndAt(endAt == null ? startAt.plusMinutes(60) : endAt);
            if (locationType != null) existing.setLocationType(locationType);
            existing.setLocationText(blankToNull(locationText));
            existing.setMeetingUrl(blankToNull(meetingUrl));
            existing.setStatus("CONFIRMED");
            existing.setCalendarSequence(existing.getCalendarSequence() + 1);
            validate(existing);
            scheduleMapper.updateById(existing);
            replaceParticipants(existing, participants);
            history(existing, "ONE_ON_ONE_RESCHEDULED", before, summary(existing));
            notifyParticipants(existing, "INTERVIEW_CHANGED");
            enqueueSync(existing, false);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelOneOnOneSchedule(Long oneOnOneId) {
        InterviewSchedule existing = oneOnOneSchedule(oneOnOneId);
        if (existing == null || Set.of("CANCELLED", "DONE").contains(existing.getStatus())) return;
        existing.setCalendarSequence(existing.getCalendarSequence() + 1);
        transition(existing, "CANCELLED", null, true);
        notifyParticipants(existing, "INTERVIEW_CANCELLED");
        enqueueSync(existing, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void completeOneOnOneSchedule(Long oneOnOneId) {
        InterviewSchedule existing = oneOnOneSchedule(oneOnOneId);
        if (existing == null || !"CONFIRMED".equals(existing.getStatus())) return;
        transition(existing, "DONE", null, true);
    }

    private InterviewSchedule oneOnOneSchedule(Long oneOnOneId) {
        return scheduleMapper.selectOne(new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getTenantId, tenant())
                .eq(InterviewSchedule::getSubjectType, "ONE_ON_ONE")
                .eq(InterviewSchedule::getSubjectId, oneOnOneId)
                .orderByDesc(InterviewSchedule::getId).last("LIMIT 1"));
    }

    private void enqueueSync(InterviewSchedule schedule, boolean cancelled) {
        if (calendarConnectionService == null) return;
        CalendarConnectionService service = calendarConnectionService.getIfAvailable();
        if (service != null) service.enqueueSync(schedule.getId(), cancelled);
    }

    // ------------------------------------------------------------ 範囲

    private record Scope(boolean allProposals, Set<Long> proposalIds, boolean candidates,
                         boolean allOneOnOnes, Set<Long> oneOnOneIds) {
    }

    private Scope scope() {
        String role = SecurityUtils.currentRole();
        switch (role == null ? "" : role) {
            case "管理者", "HR" -> {
                return new Scope(true, null, true, true, null);
            }
            case "営業" -> {
                Set<Long> proposalIds = null;
                boolean allProposals = true;
                if (dataScopeService != null && dataScopeService.isScoped()) {
                    allProposals = false;
                    proposalIds = dataScopeService.allowedProposalIds();
                }
                return new Scope(allProposals, proposalIds, true, false,
                        oneOnOneIdsForEngineers(assignedEngineerIds()));
            }
            case "マネージャー" -> {
                Set<Long> proposalIds = null;
                boolean allProposals = true;
                if (dataScopeService != null && dataScopeService.isScoped()) {
                    allProposals = false;
                    proposalIds = dataScopeService.allowedProposalIds();
                }
                boolean allOneOnOnes = organizationScopeService != null
                        && organizationScopeService.hasFullAccess();
                Set<Long> oneOnOneIds = allOneOnOnes ? null : oneOnOneIdsForEngineers(
                        organizationScopeService == null ? Set.of()
                                : organizationScopeService.allowedEngineerIds(LocalDate.now(clock)));
                // 候補者の面接はマネージャーへ返さない。
                return new Scope(allProposals, proposalIds, false, allOneOnOnes, oneOnOneIds);
            }
            default -> throw BusinessException.of(403, "error.accessDenied");
        }
    }

    private Set<Long> assignedEngineerIds() {
        return engineerSalesMapper.selectList(new LambdaQueryWrapper<EngineerSales>()
                        .eq(EngineerSales::getSalesUserId, SecurityUtils.currentUserId())
                        .isNull(EngineerSales::getReleasedAt))
                .stream().map(EngineerSales::getEngineerId).collect(Collectors.toSet());
    }

    private Set<Long> oneOnOneIdsForEngineers(Set<Long> engineerIds) {
        if (engineerIds == null || engineerIds.isEmpty()) return Set.of();
        return oneOnOneMapper.selectList(new LambdaQueryWrapper<OneOnOneRequest>()
                        .in(OneOnOneRequest::getEngineerId, engineerIds))
                .stream().map(OneOnOneRequest::getId).collect(Collectors.toSet());
    }

    private InterviewSchedule requireVisible(Long id) {
        InterviewSchedule schedule = id == null ? null : scheduleMapper.selectById(id);
        if (schedule == null || !tenant().equals(schedule.getTenantId())) {
            throw BusinessException.of(404, "error.interview.notFound");
        }
        assertSubjectVisible(schedule.getSubjectType(), schedule.getSubjectId());
        return schedule;
    }

    private void assertSubjectVisible(String subjectType, Long subjectId) {
        if (!SUBJECT_TYPES.contains(subjectType) || subjectId == null) {
            throw BusinessException.of(400, "error.interview.invalid");
        }
        Scope scope = scope();
        switch (subjectType) {
            case "PROPOSAL" -> {
                Proposal proposal = proposalMapper.selectById(subjectId);
                if (proposal == null) throw BusinessException.of(404, "error.interview.subjectNotFound");
                assertEngineerTenant(proposal.getEngineerId());
                if (!scope.allProposals() && !scope.proposalIds().contains(subjectId)) {
                    throw BusinessException.of(404, "error.interview.notFound");
                }
            }
            case "CANDIDATE" -> {
                if (!scope.candidates()) throw BusinessException.of(404, "error.interview.notFound");
                Candidate candidate = candidateMapper.selectById(subjectId);
                if (candidate == null || (candidate.getTenantId() != null
                        && !tenant().equals(candidate.getTenantId()))) {
                    throw BusinessException.of(404, "error.interview.subjectNotFound");
                }
            }
            case "ONE_ON_ONE" -> {
                OneOnOneRequest request = oneOnOneMapper.selectById(subjectId);
                if (request == null) throw BusinessException.of(404, "error.interview.subjectNotFound");
                assertEngineerTenant(request.getEngineerId());
                if (!scope.allOneOnOnes() && !scope.oneOnOneIds().contains(subjectId)) {
                    throw BusinessException.of(404, "error.interview.notFound");
                }
            }
            default -> throw BusinessException.of(400, "error.interview.invalid");
        }
    }

    private void assertEngineerTenant(Long engineerId) {
        if (engineerId == null) return;
        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer != null && engineer.getTenantId() != null && !tenant().equals(engineer.getTenantId())) {
            throw BusinessException.of(404, "error.interview.subjectNotFound");
        }
    }

    // ------------------------------------------------------------ 参加者・履歴・変換

    private List<InterviewParticipant> participantsOf(Long scheduleId) {
        return participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                .eq(InterviewParticipant::getScheduleId, scheduleId)
                .orderByAsc(InterviewParticipant::getId));
    }

    private void replaceParticipants(InterviewSchedule schedule, List<ParticipantInput> inputs) {
        participantMapper.delete(new LambdaQueryWrapper<InterviewParticipant>()
                .eq(InterviewParticipant::getScheduleId, schedule.getId()));
        if (inputs == null) return;
        for (ParticipantInput input : inputs) {
            InterviewParticipant participant = resolveParticipant(schedule, input);
            participantMapper.insert(participant);
        }
    }

    /** 名前とメールは登録時点の値を写して持つ。 */
    private InterviewParticipant resolveParticipant(InterviewSchedule schedule, ParticipantInput input) {
        if (input == null || input.participantType() == null) {
            throw BusinessException.of(400, "error.interview.invalidParticipant");
        }
        InterviewParticipant p = new InterviewParticipant();
        p.setTenantId(schedule.getTenantId());
        p.setScheduleId(schedule.getId());
        p.setParticipantType(input.participantType());
        p.setParticipantId(input.participantId());
        p.setDisplayName(input.displayName());
        p.setEmail(blankToNull(input.email()));
        p.setExternalFlag(0);
        switch (input.participantType()) {
            case "USER" -> {
                SysUser user = input.participantId() == null ? null : sysUserMapper.selectById(input.participantId());
                if (user == null || (user.getTenantId() != null && !tenant().equals(user.getTenantId()))) {
                    throw BusinessException.of(400, "error.interview.invalidParticipant");
                }
                if (p.getDisplayName() == null) p.setDisplayName(user.getRealName());
                if (p.getEmail() == null) p.setEmail(user.getEmail());
            }
            case "ENGINEER" -> {
                Engineer engineer = input.participantId() == null ? null
                        : engineerMapper.selectById(input.participantId());
                if (engineer == null) throw BusinessException.of(400, "error.interview.invalidParticipant");
                assertEngineerTenant(engineer.getId());
                if (p.getDisplayName() == null) p.setDisplayName(engineer.getFullName());
                p.setInitialName(engineer.getInitialName());
            }
            case "CANDIDATE" -> {
                Candidate candidate = input.participantId() == null ? null
                        : candidateMapper.selectById(input.participantId());
                if (candidate == null) throw BusinessException.of(400, "error.interview.invalidParticipant");
                if (p.getDisplayName() == null) p.setDisplayName(candidate.getName());
                if (p.getEmail() == null) p.setEmail(candidate.getContactEmail());
                p.setExternalFlag(1);
            }
            case "CUSTOMER_CONTACT" -> {
                CustomerContact contact = input.participantId() == null ? null
                        : customerContactMapper.selectById(input.participantId());
                if (contact == null) throw BusinessException.of(400, "error.interview.invalidParticipant");
                if (p.getDisplayName() == null) p.setDisplayName(contact.getName());
                if (p.getEmail() == null) p.setEmail(contact.getEmail());
                p.setExternalFlag(1);
            }
            case "OTHER" -> p.setExternalFlag(1);
            default -> throw BusinessException.of(400, "error.interview.invalidParticipant");
        }
        if (p.getDisplayName() == null || p.getDisplayName().isBlank()) {
            throw BusinessException.of(400, "error.interview.invalidParticipant");
        }
        return p;
    }

    private void history(InterviewSchedule schedule, String action, String before, String after) {
        InterviewHistory history = new InterviewHistory();
        history.setTenantId(schedule.getTenantId());
        history.setScheduleId(schedule.getId());
        history.setActorUserId(SecurityUtils.currentUserId());
        history.setAction(action);
        history.setBeforeSummary(before);
        history.setAfterSummary(after);
        historyMapper.insert(history);
    }

    private InterviewDto toDto(InterviewSchedule s, List<String> warnings) {
        String lastMailStatus = null;
        if (s.getLastMailDeliveryId() != null && mailDeliveryMapper != null) {
            com.ses.entity.MailDelivery delivery = mailDeliveryMapper.selectById(s.getLastMailDeliveryId());
            if (delivery != null) lastMailStatus = delivery.getStatus();
        }
        return toDto(s, warnings, participantsOf(s.getId()), lastMailStatus,
                subjectNames(List.of(s)).get(subjectKey(s.getSubjectType(), s.getSubjectId())));
    }

    /** 一覧は参加者・送信状態・対象の名前をまとめて読む（件数が増えてもSQLを増やさない）。 */
    private List<InterviewDto> toListDtos(List<InterviewSchedule> schedules) {
        if (schedules.isEmpty()) return List.of();
        Map<Long, List<InterviewParticipant>> participants = participantMapper.selectList(
                        new LambdaQueryWrapper<InterviewParticipant>()
                                .in(InterviewParticipant::getScheduleId,
                                        schedules.stream().map(InterviewSchedule::getId).toList())
                                .orderByAsc(InterviewParticipant::getId))
                .stream().collect(Collectors.groupingBy(InterviewParticipant::getScheduleId));
        List<Long> deliveryIds = schedules.stream().map(InterviewSchedule::getLastMailDeliveryId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> deliveryStatus = new java.util.HashMap<>();
        if (!deliveryIds.isEmpty() && mailDeliveryMapper != null) {
            mailDeliveryMapper.selectBatchIds(deliveryIds)
                    .forEach(d -> deliveryStatus.put(d.getId(), d.getStatus()));
        }
        Map<String, String> names = subjectNames(schedules);
        return schedules.stream().map(s -> toDto(s, List.of(),
                participants.getOrDefault(s.getId(), List.of()),
                s.getLastMailDeliveryId() == null ? null : deliveryStatus.get(s.getLastMailDeliveryId()),
                names.get(subjectKey(s.getSubjectType(), s.getSubjectId())))).toList();
    }

    private static String subjectKey(String subjectType, Long subjectId) {
        return subjectType + ":" + subjectId;
    }

    private Map<String, String> subjectNames(List<InterviewSchedule> schedules) {
        Map<String, List<Long>> ids = schedules.stream().collect(Collectors.groupingBy(
                InterviewSchedule::getSubjectType,
                Collectors.mapping(InterviewSchedule::getSubjectId, Collectors.toList())));
        Map<String, String> names = new java.util.HashMap<>();
        if (ids.containsKey("PROPOSAL")) {
            proposalOptions(proposalMapper.selectBatchIds(ids.get("PROPOSAL")))
                    .forEach(o -> names.put(subjectKey("PROPOSAL", o.id()), o.name()));
        }
        if (ids.containsKey("CANDIDATE")) {
            candidateMapper.selectBatchIds(ids.get("CANDIDATE"))
                    .forEach(c -> names.put(subjectKey("CANDIDATE", c.getId()), c.getName()));
        }
        if (ids.containsKey("ONE_ON_ONE")) {
            oneOnOneOptions(oneOnOneMapper.selectBatchIds(ids.get("ONE_ON_ONE")))
                    .forEach(o -> names.put(subjectKey("ONE_ON_ONE", o.id()), o.name()));
        }
        return names;
    }

    private Map<Long, Engineer> engineersById(List<Long> ids) {
        List<Long> targets = ids.stream().filter(Objects::nonNull).distinct().toList();
        return targets.isEmpty() ? Map.of() : engineerMapper.selectBatchIds(targets).stream()
                .filter(e -> e.getTenantId() == null || tenant().equals(e.getTenantId()))
                .collect(Collectors.toMap(Engineer::getId, e -> e));
    }

    private List<SubjectOption> proposalOptions(List<Proposal> proposals) {
        Map<Long, Engineer> engineers = engineersById(proposals.stream().map(Proposal::getEngineerId).toList());
        List<Long> projectIds = proposals.stream().map(Proposal::getProjectId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> projects = new java.util.HashMap<>();
        if (!projectIds.isEmpty()) {
            projectMapper.selectBatchIds(projectIds)
                    .forEach(p -> projects.put(p.getId(), p.getProjectName()));
        }
        return proposals.stream()
                .filter(p -> p.getEngineerId() == null || engineers.containsKey(p.getEngineerId()))
                .map(p -> {
                    Engineer engineer = engineers.get(p.getEngineerId());
                    return new SubjectOption(p.getId(),
                            (engineer == null ? "" : engineer.getFullName()) + " / "
                                    + Objects.toString(projects.get(p.getProjectId()), ""));
                }).toList();
    }

    private List<SubjectOption> oneOnOneOptions(List<OneOnOneRequest> requests) {
        Map<Long, Engineer> engineers = engineersById(requests.stream().map(OneOnOneRequest::getEngineerId).toList());
        return requests.stream()
                .filter(r -> engineers.containsKey(r.getEngineerId()))
                .map(r -> new SubjectOption(r.getId(), engineers.get(r.getEngineerId()).getFullName()
                        + (r.getScheduledAt() == null ? "" : "（" + r.getScheduledAt() + "）")))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubjectOption> subjectOptions(String subjectType) {
        if (!SUBJECT_TYPES.contains(subjectType)) throw BusinessException.of(400, "error.interview.invalid");
        Scope scope = scope();
        switch (subjectType) {
            case "PROPOSAL" -> {
                if (!scope.allProposals() && scope.proposalIds().isEmpty()) return List.of();
                return proposalOptions(proposalMapper.selectList(new LambdaQueryWrapper<Proposal>()
                        .in(!scope.allProposals(), Proposal::getId, scope.proposalIds())
                        .orderByDesc(Proposal::getId).last("LIMIT 500")));
            }
            case "CANDIDATE" -> {
                if (!scope.candidates()) return List.of();
                return candidateMapper.selectList(new LambdaQueryWrapper<Candidate>()
                                .and(w -> w.eq(Candidate::getTenantId, tenant()).or().isNull(Candidate::getTenantId))
                                .orderByDesc(Candidate::getId).last("LIMIT 500"))
                        .stream().map(c -> new SubjectOption(c.getId(), c.getName())).toList();
            }
            default -> {
                if (!scope.allOneOnOnes() && scope.oneOnOneIds().isEmpty()) return List.of();
                return oneOnOneOptions(oneOnOneMapper.selectList(new LambdaQueryWrapper<OneOnOneRequest>()
                        .in(!scope.allOneOnOnes(), OneOnOneRequest::getId, scope.oneOnOneIds())
                        .orderByDesc(OneOnOneRequest::getId).last("LIMIT 500")));
            }
        }
    }

    private InterviewDto toDto(InterviewSchedule s, List<String> warnings,
                               List<InterviewParticipant> participants, String lastMailStatus,
                               String subjectName) {
        return new InterviewDto(s.getId(), s.getSubjectType(), s.getSubjectId(), s.getKind(), s.getRoundNo(),
                s.getExpectedContractForm(), Integer.valueOf(1).equals(s.getWorkerRequestedFlag()),
                s.getWorkerRequestedDate(), s.getStartAt(), s.getEndAt(), s.getLocationType(),
                s.getLocationText(), s.getMeetingUrl(), s.getStatus(), s.getOrganizerUserId(),
                s.getInternalMemo(), s.getResultMemo(), s.getCalendarUid(), s.getCalendarSequence(),
                s.getVersion(),
                participants.stream()
                        .map(p -> new ParticipantDto(p.getId(), p.getParticipantType(), p.getParticipantId(),
                                p.getDisplayName(), p.getEmail(), Integer.valueOf(1).equals(p.getExternalFlag())))
                        .toList(),
                warnings, s.getLastMailDeliveryId(), lastMailStatus, subjectName);
    }

    private String summary(InterviewSchedule s) {
        return s.getStatus() + " " + s.getStartAt() + "〜" + s.getEndAt()
                + " " + s.getLocationType() + " " + Objects.toString(s.getLocationText(), "")
                + " seq=" + s.getCalendarSequence();
    }

    private String locationLabel(InterviewSchedule s) {
        StringBuilder sb = new StringBuilder();
        if (s.getLocationText() != null) sb.append(s.getLocationText());
        if (s.getMeetingUrl() != null) {
            if (!sb.isEmpty()) sb.append(" ");
            sb.append(s.getMeetingUrl());
        }
        return sb.toString();
    }

    private void requireVersion(InterviewSchedule schedule, Integer version) {
        if (version == null) throw BusinessException.of(400, "error.common.expectedVersionRequired");
        if (!version.equals(schedule.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    private BusinessException invalidTransition(InterviewSchedule schedule, String target) {
        return BusinessException.of(400, "error.interview.invalidTransition", schedule.getStatus(), target);
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static String formatDateTime(LocalDateTime value) {
        return value.getMonthValue() + "月" + value.getDayOfMonth() + "日（"
                + dayOfWeekJa(value.getDayOfWeek()) + "）"
                + value.format(DateTimeFormatter.ofPattern("HH:mm"));
    }

    static String dayOfWeekJa(DayOfWeek day) {
        return switch (day) {
            case MONDAY -> "月";
            case TUESDAY -> "火";
            case WEDNESDAY -> "水";
            case THURSDAY -> "木";
            case FRIDAY -> "金";
            case SATURDAY -> "土";
            case SUNDAY -> "日";
        };
    }
}
