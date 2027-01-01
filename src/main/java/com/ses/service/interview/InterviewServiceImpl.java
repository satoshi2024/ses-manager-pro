package com.ses.service.interview;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.common.util.EmailTemplateVariables;
import com.ses.common.util.TemplateRenderer;
import com.ses.dto.mail.MailAttachment;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Candidate;
import com.ses.entity.Customer;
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
import com.ses.mapper.CustomerMapper;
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
import com.ses.service.notification.NotificationMessageText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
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
    private final CustomerMapper customerMapper;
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
    /** 通知dispatchを予定ごとに分けるため（手動構築の試験では未配線でもよい）。 */
    @Autowired(required = false)
    private ObjectProvider<org.springframework.transaction.PlatformTransactionManager>
            transactionManagerProvider;

    @Value("${app.mail.from:noreply@example.com}")
    private String mailFrom;

    // ------------------------------------------------------------ 一覧・詳細

    @Override
    @Transactional(readOnly = true)
    public Page<InterviewDto> list(String subjectType, String status, Long organizerUserId, String kind,
                                   LocalDateTime from, LocalDateTime to, long current, long size) {
        return list(subjectType, status, organizerUserId, kind, from, to, null, current, size);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<InterviewDto> list(String subjectType, String status, Long organizerUserId, String kind,
                                   LocalDateTime from, LocalDateTime to, String subjectName,
                                   long current, long size) {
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
        if (subjectName != null && !subjectName.isBlank()) {
            applySubjectNameFilter(query, subjectName.trim());
        }
        if (from != null) query.ge(InterviewSchedule::getStartAt, from);
        if (to != null) query.lt(InterviewSchedule::getStartAt, to);
        Page<InterviewSchedule> page = scheduleMapper.selectPage(PageUtils.safePage(current, size), query);
        Page<InterviewDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(toListDtos(page.getRecords()));
        return result;
    }

    /**
     * 対象の名前（要員・候補者・案件）での絞り込み（#1345）。
     * 名前に合う対象の番号を種類ごとに集め、範囲の条件と AND で重ねるので、
     * 見えない対象の面談が名前検索で出てくることはない。
     */
    private void applySubjectNameFilter(LambdaQueryWrapper<InterviewSchedule> query, String keyword) {
        // LIKE のワイルドカードで範囲を広げさせない。
        String word = keyword.replace("\\", "").replace("%", "").replace("_", "");
        if (word.isBlank()) {
            query.eq(InterviewSchedule::getId, -1L);
            return;
        }
        Set<Long> engineerIds = engineerMapper.selectList(new LambdaQueryWrapper<Engineer>()
                        .like(Engineer::getFullName, word))
                .stream().filter(e -> e.getTenantId() == null || tenant().equals(e.getTenantId()))
                .map(Engineer::getId).collect(Collectors.toSet());
        Set<Long> projectIds = projectMapper.selectList(new LambdaQueryWrapper<com.ses.entity.Project>()
                        .like(com.ses.entity.Project::getProjectName, word))
                .stream().map(com.ses.entity.Project::getId).collect(Collectors.toSet());
        Set<Long> proposalIds = new HashSet<>();
        if (!engineerIds.isEmpty() || !projectIds.isEmpty()) {
            proposalMapper.selectList(new LambdaQueryWrapper<Proposal>()
                            .and(w -> {
                                if (!engineerIds.isEmpty()) w.in(Proposal::getEngineerId, engineerIds);
                                if (!projectIds.isEmpty()) {
                                    if (!engineerIds.isEmpty()) w.or();
                                    w.in(Proposal::getProjectId, projectIds);
                                }
                            }))
                    .forEach(pr -> proposalIds.add(pr.getId()));
        }
        Set<Long> candidateIds = candidateMapper.selectList(new LambdaQueryWrapper<Candidate>()
                        .like(Candidate::getName, word)
                        .and(w -> w.eq(Candidate::getTenantId, tenant()).or().isNull(Candidate::getTenantId)))
                .stream().map(Candidate::getId).collect(Collectors.toSet());
        Set<Long> oneOnOneIds = engineerIds.isEmpty() ? Set.of()
                : oneOnOneMapper.selectList(new LambdaQueryWrapper<OneOnOneRequest>()
                                .in(OneOnOneRequest::getEngineerId, engineerIds))
                        .stream().map(OneOnOneRequest::getId).collect(Collectors.toSet());
        query.and(w -> {
            boolean any = false;
            if (!proposalIds.isEmpty()) {
                any = true;
                w.or(s -> s.eq(InterviewSchedule::getSubjectType, "PROPOSAL")
                        .in(InterviewSchedule::getSubjectId, proposalIds));
            }
            if (!candidateIds.isEmpty()) {
                any = true;
                w.or(s -> s.eq(InterviewSchedule::getSubjectType, "CANDIDATE")
                        .in(InterviewSchedule::getSubjectId, candidateIds));
            }
            if (!oneOnOneIds.isEmpty()) {
                any = true;
                w.or(s -> s.eq(InterviewSchedule::getSubjectType, "ONE_ON_ONE")
                        .in(InterviewSchedule::getSubjectId, oneOnOneIds));
            }
            if (!any) w.eq(InterviewSchedule::getId, -1L);
        });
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
                syncOneOnOne(s, "取消");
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
        if (request == null) throw BusinessException.of(400, "error.interview.invalid");
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, request.version());
        // 登録した後は対象を変えられない（黙って無視せず断る。#1348）。
        if ((request.subjectType() != null && !request.subjectType().equals(schedule.getSubjectType()))
                || (request.subjectId() != null && !request.subjectId().equals(schedule.getSubjectId()))) {
            throw BusinessException.of(400, "error.interview.subjectImmutable");
        }
        // 実施済・取消・不参加は履歴なので、日時・場所などを「保存」で書き換えさせない（#1318）。
        // 結果メモ・社内メモだけは後から書ける。
        if (Set.of("DONE", "CANCELLED", "NO_SHOW").contains(schedule.getStatus())
                && terminalFieldsChanged(schedule, request)) {
            throw BusinessException.of(400, "error.interview.terminalNotEditable");
        }
        String before = summary(schedule);
        boolean timeOrPlaceChanged = !Objects.equals(schedule.getStartAt(), request.startAt())
                || !Objects.equals(schedule.getLocationText(), request.locationText())
                || !Objects.equals(schedule.getMeetingUrl(), request.meetingUrl())
                || !Objects.equals(schedule.getLocationType(), request.locationType());
        boolean participantsChanged = request.participants() != null
                && !participantKeys(participantsOf(schedule.getId()))
                        .equals(participantInputKeys(request.participants()));
        boolean organizerChanged = request.organizerUserId() != null
                && !Objects.equals(schedule.getOrganizerUserId(), request.organizerUserId());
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
        // #1383: 面談の予定で日時を変えたら1on1側の日付もそろえる。
        if (timeOrPlaceChanged) syncOneOnOne(schedule, null);
        // #1387: 社内メモだけの保存で「日時が変更されました」を出さない。
        // 参加者の顔ぶれが変わったときは、新しい参加者へ知らせる必要があるので出す。
        if ("CONFIRMED".equals(schedule.getStatus())
                && (timeOrPlaceChanged || participantsChanged)) {
            notifyParticipants(schedule, "INTERVIEW_CHANGED");
        }
        // 担当者だけを替えた保存でも外部カレンダーをそろえる（#1425）。
        // 前の担当者の予定を取り消し、新しい担当者へ積むのは enqueueSync 側。
        if ("CONFIRMED".equals(schedule.getStatus())
                && (timeOrPlaceChanged || participantsChanged || organizerChanged)) {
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
        syncOneOnOne(schedule, "日程確定");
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
        syncOneOnOne(schedule, null);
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
        requireStarted(schedule);
        if (resultMemo != null && resultMemo.length() > 2000) {
            throw BusinessException.of(400, "error.interview.resultMemoTooLong");
        }
        if (resultMemo != null) schedule.setResultMemo(resultMemo);
        transition(schedule, "DONE", version, false);
        syncOneOnOne(schedule, "実施済");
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
        syncOneOnOne(schedule, "取消");
        if (wasConfirmed) {
            notifyParticipants(schedule, "INTERVIEW_CANCELLED");
            enqueueSync(schedule, true);
        }
        return toDto(requireVisible(id), List.of());
    }

    /**
     * 取消済みの面談を削除する（#1753）。論理削除で、変更の履歴は残す。
     * 外部カレンダーの取消をまだ送っていない間に消すと、相手の予定が残り続けるため断る。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!"CANCELLED".equals(schedule.getStatus())) {
            throw BusinessException.of(400, "error.interview.deleteNotCancelled");
        }
        CalendarConnectionService calendar = calendarConnectionService == null
                ? null : calendarConnectionService.getIfAvailable();
        if (calendar != null && calendar.hasPendingSync(id)) {
            throw BusinessException.of(409, "error.interview.deleteSyncPending");
        }
        int deleted = scheduleMapper.delete(new LambdaQueryWrapper<InterviewSchedule>()
                .eq(InterviewSchedule::getId, id)
                .eq(InterviewSchedule::getTenantId, schedule.getTenantId())
                .eq(InterviewSchedule::getStatus, "CANCELLED")
                .eq(InterviewSchedule::getVersion, schedule.getVersion()));
        if (deleted != 1) throw BusinessException.of(409, "error.common.optimisticLock");
        history(schedule, "DELETED", summary(schedule), null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InterviewDto noShow(Long id, Integer version) {
        InterviewSchedule schedule = requireVisible(id);
        requireVersion(schedule, version);
        if (!"CONFIRMED".equals(schedule.getStatus())) throw invalidTransition(schedule, "NO_SHOW");
        requireStarted(schedule);
        transition(schedule, "NO_SHOW", version, false);
        return toDto(requireVisible(id), List.of());
    }

    /**
     * 開始前の面談を実施済・不参加にしない（#1557）。どちらも終わりの状態で戻せないため、
     * 押し間違いでこれからの予定を失わないようサーバで断る。
     * 予定より早く行った場合は、先に日時を実際の開始へ変更してから実施済にする。
     */
    private void requireStarted(InterviewSchedule schedule) {
        if (schedule.getStartAt() != null
                && schedule.getStartAt().isAfter(LocalDateTime.now(clock))) {
            throw BusinessException.of(400, "error.interview.notStartedYet");
        }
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

    /** 終結した面談で、メモ以外に変わっている欄があるか（#1318）。 */
    private boolean terminalFieldsChanged(InterviewSchedule s, SaveRequest r) {
        LocalDateTime endAt = r.endAt() == null && r.startAt() != null
                ? r.startAt().plusMinutes(60) : r.endAt();
        if (!Objects.equals(s.getKind(), r.kind())
                || !Objects.equals(s.getRoundNo(), r.roundNo() == null ? 1 : r.roundNo())
                || !Objects.equals(s.getExpectedContractForm(), r.expectedContractForm())
                || !Objects.equals(s.getWorkerRequestedFlag(),
                        Boolean.TRUE.equals(r.workerRequested()) ? 1 : 0)
                || !Objects.equals(s.getWorkerRequestedDate(), r.workerRequestedDate())
                || !Objects.equals(s.getStartAt(), r.startAt())
                || !Objects.equals(s.getEndAt(), endAt)
                || !Objects.equals(s.getLocationType(), r.locationType() == null ? "ONSITE" : r.locationType())
                || !Objects.equals(s.getLocationText(), blankToNull(r.locationText()))
                || !Objects.equals(s.getMeetingUrl(), blankToNull(r.meetingUrl()))
                || (r.organizerUserId() != null
                        && !Objects.equals(s.getOrganizerUserId(), r.organizerUserId()))) {
            return true;
        }
        if (r.participants() == null) return false;
        Set<String> before = participantsOf(s.getId()).stream()
                .map(p -> participantKey(p.getParticipantType(), p.getParticipantId(),
                        p.getDisplayName(), p.getEmail()))
                .collect(Collectors.toSet());
        Set<String> after = r.participants().stream()
                .map(p -> participantKey(p.participantType(), p.participantId(),
                        p.displayName(), p.email()))
                .collect(Collectors.toSet());
        return !before.equals(after);
    }

    private static String participantKey(String type, Long id, String name, String email) {
        // 番号で選ぶ種別は番号で比べる（画面は氏名を送らない）。その他は氏名とメール。
        return "OTHER".equals(type)
                ? type + ":" + Objects.toString(name, "").trim() + ":"
                        + Objects.toString(blankToNull(email), "")
                : type + ":" + id;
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
        // どの欄が足りないか分かる文で断る（#1328）。
        // Set.of は contains(null) で落ちるため、空の本文は先にnullで断る（#1437）。
        if (s.getSubjectType() == null || !SUBJECT_TYPES.contains(s.getSubjectType())
                || s.getSubjectId() == null) {
            throw BusinessException.of(400, "error.interview.subjectRequired");
        }
        if (s.getKind() == null || !KINDS.contains(s.getKind())) {
            throw BusinessException.of(400, "error.interview.kindRequired");
        }
        // DB の列幅を超える入力は 500 でなく項目別の文で断る（#1331）。
        if (s.getLocationText() != null && s.getLocationText().length() > 500) {
            throw BusinessException.of(400, "error.interview.locationTooLong");
        }
        if (s.getMeetingUrl() != null && s.getMeetingUrl().length() > 1000) {
            throw BusinessException.of(400, "error.interview.meetingUrlTooLong");
        }
        // メモ（notes alias含む）は2000文字まで。長文を保存・履歴summary超過の500にしない（#1445）。
        if (s.getInternalMemo() != null && s.getInternalMemo().length() > 2000) {
            throw BusinessException.of(400, "error.interview.internalMemoTooLong");
        }
        if (s.getResultMemo() != null && s.getResultMemo().length() > 2000) {
            throw BusinessException.of(400, "error.interview.resultMemoTooLong");
        }
        if (s.getStartAt() == null) throw BusinessException.of(400, "error.interview.startRequired");
        if (s.getEndAt() == null || !s.getEndAt().isAfter(s.getStartAt())) {
            throw BusinessException.of(400, "error.interview.invalidTimeRange");
        }
        if (s.getLocationType() == null || !LOCATION_TYPES.contains(s.getLocationType())) {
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
        return hasOverlap(schedule, participantsOf(schedule.getId()));
    }

    private boolean hasOverlap(InterviewSchedule schedule, List<InterviewParticipant> participants) {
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

    // 外部カレンダーの応答待ちでDB接続（transaction）を握らない（#1410）。
    // 読み取りは各mapperの単発queryで足り、候補日一覧に原子性は要らない。
    @Override
    public List<SlotDto> slots(Long scheduleId) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        List<InterviewSlot> slots = slotMapper.selectList(new LambdaQueryWrapper<InterviewSlot>()
                .eq(InterviewSlot::getTenantId, tenant())
                .eq(InterviewSlot::getScheduleId, scheduleId)
                .orderByAsc(InterviewSlot::getStartAt));
        return toSlotDtos(schedule, slots, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<SlotDto> addSlots(Long scheduleId, List<SlotInput> inputs) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        // 確定済み・取消済みに候補を足せない（#1354）。
        if (!"ADJUSTING".equals(schedule.getStatus())) {
            throw BusinessException.of(400, "error.interview.slotsAdjustingOnly");
        }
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
        // 書込みtransactionの中で外部カレンダーを待たない（#1410）。
        // 外部の空き判定は画面が続けて呼ぶGET slotsで付く。
        List<InterviewSlot> all = slotMapper.selectList(new LambdaQueryWrapper<InterviewSlot>()
                .eq(InterviewSlot::getTenantId, tenant())
                .eq(InterviewSlot::getScheduleId, scheduleId)
                .orderByAsc(InterviewSlot::getStartAt));
        return toSlotDtos(schedule, all, false);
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
        // 確定済みの日時を候補確定で動かさない。調整中だけ確定できる（#1354）。
        if (!"ADJUSTING".equals(schedule.getStatus())) {
            throw BusinessException.of(400, "error.interview.slotsAdjustingOnly");
        }
        String before = summary(schedule);
        schedule.setStartAt(slot.getStartAt());
        schedule.setEndAt(slot.getEndAt());
        validate(schedule);
        schedule.setCalendarSequence(schedule.getCalendarSequence() + 1);
        casUpdate(schedule, version);
        slotMapper.update(null, new UpdateWrapper<InterviewSlot>()
                .eq("schedule_id", scheduleId).eq("status", "CANDIDATE").ne("id", slotId)
                .set("status", "DECLINED").set("updated_at", LocalDateTime.now(clock)));
        slotMapper.update(null, new UpdateWrapper<InterviewSlot>()
                .eq("id", slotId).set("status", "CONFIRMED").set("updated_at", LocalDateTime.now(clock)));
        {
            InterviewSchedule fresh = requireVisible(scheduleId);
            transition(fresh, "CONFIRMED", null, false);
            schedule = fresh;
        }
        history(schedule, "SLOT_CONFIRMED", before, summary(schedule));
        syncOneOnOne(schedule, "日程確定");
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

    /**
     * 候補日の空き判定（#1410）。外部カレンダーは候補日ごとではなく
     * 全候補を覆う区間で1回だけ聞き、休暇も区間で1回だけ引く。
     * 候補4件×応答10秒で40秒待たせる形にしない。
     */
    private List<SlotDto> toSlotDtos(InterviewSchedule schedule, List<InterviewSlot> slots,
                                     boolean includeExternal) {
        if (slots.isEmpty()) return List.of();
        List<InterviewParticipant> participants = participantsOf(schedule.getId());
        Set<Long> userIds = new HashSet<>();
        Set<Long> engineerIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        participants.forEach(p -> {
            if ("USER".equals(p.getParticipantType()) && p.getParticipantId() != null) userIds.add(p.getParticipantId());
            if ("ENGINEER".equals(p.getParticipantType()) && p.getParticipantId() != null) engineerIds.add(p.getParticipantId());
        });
        LocalDateTime rangeStart = slots.stream().map(InterviewSlot::getStartAt)
                .min(LocalDateTime::compareTo).orElseThrow();
        LocalDateTime rangeEnd = slots.stream().map(InterviewSlot::getEndAt)
                .max(LocalDateTime::compareTo).orElseThrow();
        // 要員の承認済み休暇（理由は出さない）。
        List<LeaveRequest> leaves = engineerIds.isEmpty() ? List.of()
                : leaveRequestMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                        .in(LeaveRequest::getEngineerId, engineerIds)
                        .eq(LeaveRequest::getStatus, "承認済")
                        .le(LeaveRequest::getStartDate, rangeEnd.toLocalDate())
                        .ge(LeaveRequest::getEndDate, rangeStart.toLocalDate()));
        // 外部カレンダーの空き時間は全候補の区間で1回だけ。
        CalendarConnectionService.FreeBusyResult external = null;
        if (includeExternal && calendarConnectionService != null && !userIds.isEmpty()) {
            CalendarConnectionService service = calendarConnectionService.getIfAvailable();
            if (service != null) {
                external = service.freeBusy(List.copyOf(userIds), rangeStart, rangeEnd);
            }
        }
        List<SlotDto> result = new ArrayList<>();
        for (InterviewSlot slot : slots) {
            boolean busy = false;
            String reason = null;
            InterviewSchedule probe = new InterviewSchedule();
            probe.setId(schedule.getId());
            probe.setTenantId(schedule.getTenantId());
            probe.setStartAt(slot.getStartAt());
            probe.setEndAt(slot.getEndAt());
            probe.setOrganizerUserId(schedule.getOrganizerUserId());
            if (hasOverlap(probe, participants)) {
                busy = true;
                reason = "BUSY";
            }
            if (!busy && leaves.stream().anyMatch(l ->
                    !l.getStartDate().isAfter(slot.getEndAt().toLocalDate())
                            && !l.getEndDate().isBefore(slot.getStartAt().toLocalDate()))) {
                busy = true;
                reason = "BUSY";
            }
            if (!busy && external != null) {
                if (external.unknown()) {
                    reason = "UNKNOWN";
                } else if (external.busy().stream().anyMatch(b ->
                        b.startAt().isBefore(slot.getEndAt()) && b.endAt().isAfter(slot.getStartAt()))) {
                    busy = true;
                    reason = "BUSY";
                }
            }
            result.add(new SlotDto(slot.getId(), slot.getStartAt(), slot.getEndAt(),
                    slot.getStatus(), busy, reason));
        }
        return result;
    }

    // ------------------------------------------------------------ 案内メール

    @Override
    @Transactional(readOnly = true)
    public MailPreview mailPreview(Long scheduleId, MailRequest request) {
        InterviewSchedule schedule = requireVisible(scheduleId);
        assertMailKindMatchesStatus(schedule, mailKind(request));
        List<InterviewParticipant> recipients = mailRecipients(schedule, request);
        // 送信先が無くても下書きは参加者の名前で描く（未解決変数で止めないため）。
        InterviewParticipant firstRecipient = recipients.isEmpty()
                ? participantsOf(schedule.getId()).stream().findFirst().orElse(null)
                : recipients.get(0);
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
        assertMailKindMatchesStatus(schedule, kind);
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
        Map<Long, String> names = participantsOf(scheduleId).stream()
                .collect(Collectors.toMap(InterviewParticipant::getId,
                        p -> p.getDisplayName() == null ? "" : p.getDisplayName(), (a, b) -> a));
        return interviewMailMapper.selectList(new LambdaQueryWrapper<InterviewMail>()
                        .eq(InterviewMail::getTenantId, tenant())
                        .eq(InterviewMail::getScheduleId, scheduleId)
                        .orderByDesc(InterviewMail::getId))
                .stream().map(mail -> toMailDto(mail, names)).toList();
    }

    private MailResultDto toMailDto(InterviewMail mail) {
        return toMailDto(mail, null);
    }

    private MailResultDto toMailDto(InterviewMail mail, Map<Long, String> participantNames) {
        String status = mail.getStatus();
        if (mail.getMailDeliveryId() != null && mailDeliveryMapper != null) {
            com.ses.entity.MailDelivery delivery = mailDeliveryMapper.selectById(mail.getMailDeliveryId());
            if (delivery != null && delivery.getStatus() != null) status = delivery.getStatus();
        }
        // 宛先の名前は履歴の応答自体に載せる（画面が今の参加者番号で引く形にしない。#1389）。
        String participantName = participantNames == null ? null
                : participantNames.get(mail.getParticipantId());
        if (participantName == null && mail.getParticipantId() != null) {
            InterviewParticipant participant = participantMapper.selectById(mail.getParticipantId());
            if (participant != null) participantName = participant.getDisplayName();
        }
        return new MailResultDto(mail.getId(), mail.getParticipantId(), mail.getMailDeliveryId(),
                mail.getMailKind(), mail.getRecipient(), status, mail.getSentAt(), participantName);
    }

    /**
     * メールの種類と予定の状態を突き合わせる（#1388）。
     * 取消メールは取消済みの予定だけ、案内・変更は調整中・確定済みだけ。
     * 状態と食い違うメールで相手の予定表だけ取消・確定にしない。
     */
    private void assertMailKindMatchesStatus(InterviewSchedule schedule, String kind) {
        boolean ok = switch (kind) {
            case "CANCEL" -> "CANCELLED".equals(schedule.getStatus());
            default -> Set.of("ADJUSTING", "CONFIRMED").contains(schedule.getStatus());
        };
        if (!ok) {
            throw BusinessException.of(400, "error.interview.mailKindStatusMismatch",
                    schedule.getStatus(), kind);
        }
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
        // 要員の参加者がいない面談（採用面接など）では「対象: 様」の行を出さない（#1372）。
        if (params.getOrDefault("engineer_initial", "").isBlank()) {
            subject = dropEngineerLines(subject);
            body = dropEngineerLines(body);
        }
        applyMailDefaults(schedule, params);
        // 置き換えられない変数が残る文は社外へ出さない。下書きの時点で止める（#1371）。
        // 画面には内部の変数名を出さず、確かめる所を伝える（#1592）。変数名は調査用にログへ残す。
        List<String> unresolved = EmailTemplateVariables.unresolvedKeys(subject, body, params);
        if (!unresolved.isEmpty() || TemplateRenderer.hasMalformedBraces(subject)
                || TemplateRenderer.hasMalformedBraces(body)) {
            log.warn("面談の案内メールに置き換えられない項目があります: scheduleId={}, kind={}, variables={}",
                    schedule.getId(), kind, unresolved);
            throw BusinessException.of(400, "error.interview.mailItemsMissing");
        }
        return new String[]{TemplateRenderer.render(subject, params), TemplateRenderer.render(body, params)};
    }

    /**
     * 未入力でも案内を送れる項目に、決まった語を入れる（#1592）。
     * 場所や参加者は後から決まることがあり、空のまま送信を止めると案内そのものを出せない。
     */
    private static void applyMailDefaults(InterviewSchedule schedule, Map<String, String> params) {
        Map<String, String> defaults = Map.of(
                "interview_location", "未定",
                "meeting_url", "ONSITE".equals(schedule.getLocationType()) ? "なし" : "未定",
                "participant_name", "ご担当者",
                "participant_names", "未定",
                "contact_person", "ご担当者");
        defaults.forEach((key, value) -> {
            String current = params.get(key);
            if (current == null || current.isBlank()) {
                params.put(key, value);
            }
        });
    }

    /** 要員変数だけの行（「対象: {engineer_initial}様」等）を落とす（#1372）。 */
    private static String dropEngineerLines(String text) {
        if (text == null) return null;
        return java.util.Arrays.stream(text.split("\n", -1))
                .filter(line -> !line.contains("{engineer_initial}")
                        && !line.contains("{engineer_name}")
                        && !line.contains("{{engineer_initial}}")
                        && !line.contains("{{engineer_name}}"))
                .collect(Collectors.joining("\n"));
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
        // 画面が案内する変数を面談でも解決する（#1371）。解決できないものは空のままにし、
        // subjectBody の未解決確認で止める（原文のまま送らない）。
        InterviewParticipant contact = recipient != null
                && "CUSTOMER_CONTACT".equals(recipient.getParticipantType()) ? recipient
                : participants.stream()
                        .filter(p -> "CUSTOMER_CONTACT".equals(p.getParticipantType()))
                        .findFirst().orElse(null);
        params.put("contact_person", contact == null ? "" : Objects.toString(contact.getDisplayName(), ""));
        String projectName = "";
        String customerName = "";
        if ("PROPOSAL".equals(schedule.getSubjectType())) {
            Proposal proposal = proposalMapper.selectById(schedule.getSubjectId());
            if (proposal != null && proposal.getProjectId() != null) {
                com.ses.entity.Project project = projectMapper.selectById(proposal.getProjectId());
                if (project != null) {
                    projectName = Objects.toString(project.getProjectName(), "");
                    if (project.getCustomerId() != null && customerMapper != null) {
                        Customer customer = customerMapper.selectById(project.getCustomerId());
                        if (customer != null) {
                            customerName = Objects.toString(customer.getCompanyName(), "");
                            if (params.get("contact_person").isBlank()) {
                                params.put("contact_person",
                                        Objects.toString(customer.getContactPerson(), ""));
                            }
                        }
                    }
                }
            }
        }
        if (customerName.isBlank() && contact != null && contact.getParticipantId() != null
                && customerMapper != null) {
            CustomerContact cc = customerContactMapper.selectById(contact.getParticipantId());
            if (cc != null && cc.getCustomerId() != null) {
                Customer customer = customerMapper.selectById(cc.getCustomerId());
                if (customer != null) customerName = Objects.toString(customer.getCompanyName(), "");
            }
        }
        params.put("project_name", projectName);
        params.put("customer_name", customerName);
        SysUser sender = schedule.getOrganizerUserId() == null ? null
                : sysUserMapper.selectById(schedule.getOrganizerUserId());
        if (sender == null && SecurityUtils.currentUserId() != null) {
            sender = sysUserMapper.selectById(SecurityUtils.currentUserId());
        }
        params.put("sender_name", sender == null ? ""
                : Objects.toString(sender.getRealName() == null
                        ? sender.getUsername() : sender.getRealName(), ""));
        params.put("sender_email", sender == null ? "" : Objects.toString(sender.getEmail(), ""));
        params.put("company_name", configValue("company.name"));
        params.put("sender_phone", configValue("company.phone"));
        if (params.get("sender_email").isBlank()) {
            params.put("sender_email", configValue("company.email"));
        }
        return params;
    }

    private String configValue(String key) {
        if (systemConfigService == null) return "";
        String value = systemConfigService.getString(key, "");
        return value == null ? "" : value.trim();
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
                // 空白の有無・全角半角の違い（「架空 太郎」と「架空太郎」）でも伏せる（#1364）。
                result = maskNameVariants(result, p.getDisplayName(), engineerLabel(p));
            }
        }
        return result;
    }

    /** 氏名の各文字の間に空白（半角・全角）が入っても入らなくても一致させて置き換える。 */
    static String maskNameVariants(String text, String name, String label) {
        String compact = name.replaceAll("[\\s\u3000]+", "");
        if (compact.isEmpty()) return text;
        StringBuilder pattern = new StringBuilder();
        compact.codePoints().forEach(cp -> {
            if (pattern.length() > 0) pattern.append("[\\s\u3000]*");
            pattern.append(java.util.regex.Pattern.quote(new String(Character.toChars(cp))));
        });
        return java.util.regex.Pattern.compile(pattern.toString())
                .matcher(text)
                .replaceAll(java.util.regex.Matcher.quoteReplacement(label));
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
        // .ics の場所・宛先名にも本文と同じ伏せ方を掛ける（#1364）。
        String location = maskEngineerName(schedule, locationLabel(schedule), recipient, showEngineerName);
        String attendeeName = maskEngineerName(schedule,
                displayNameForMail(recipient, showEngineerName), recipient, showEngineerName);
        return icsGenerator.generate(cancel ? "CANCEL" : "REQUEST", List.of(new IcsGenerator.IcsEvent(
                schedule.getCalendarUid(), schedule.getCalendarSequence(),
                cancel ? "CANCEL" : "REQUEST", cancel ? "CANCELLED" : "CONFIRMED",
                summary, description, location,
                schedule.getStartAt(), schedule.getEndAt(),
                organizerEmail(schedule), recipient.getEmail(),
                attendeeName)));
    }

    private String organizerEmail(InterviewSchedule schedule) {
        String from = mailFrom == null ? "" : mailFrom.trim();
        int lt = from.indexOf('<');
        int gt = from.indexOf('>');
        if (lt >= 0 && gt > lt) return from.substring(lt + 1, gt);
        return from.isBlank() ? "noreply@example.com" : from;
    }

    // ------------------------------------------------------------ 通知・1on1

    /**
     * 前日・直前の通知（#1385/#1386）。
     * 定期実行はtenant文脈なしで呼ばれるため、予定ごとにその予定のtenantで処理する
     * （要員参加者の紐付け解決がtenantを要求する）。1件の失敗で他の予定の通知まで
     * 巻き戻さないよう、transactionも予定ごとに分け、失敗は記録して次へ進む。
     * 「前日」の通知は前日中だけ（当日になってから確定した予定へ前日分を
     * 直前分と重ねて出さない）。
     */
    @Override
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
            try {
                sent += dispatchRemindersFor(schedule, nowTokyo, dayBeforeHour, minutesBefore);
            } catch (RuntimeException e) {
                // 1件の失敗（紐付け・通知基盤等）で全員の通知を止めない。
                log.warn("[面談通知] 予定の通知に失敗しました: scheduleId={} exceptionType={}",
                        schedule.getId(), e.getClass().getSimpleName());
            }
        }
        return sent;
    }

    private int dispatchRemindersFor(InterviewSchedule schedule, LocalDateTime nowTokyo,
                                     int dayBeforeHour, int minutesBefore) {
        int[] sent = {0};
        Runnable work = () -> AccountingTenantContextHolder.runWithTenant(
                schedule.getTenantId(), () -> {
                    LocalDateTime dayBeforeAt = schedule.getStartAt().toLocalDate()
                            .minusDays(1).atTime(dayBeforeHour, 0);
                    // 前日分は前日のうちだけ。当日確定の予定は直前分だけで足りる（#1386）。
                    if (!nowTokyo.isBefore(dayBeforeAt)
                            && nowTokyo.toLocalDate().isBefore(schedule.getStartAt().toLocalDate())) {
                        sent[0] += remindOnce(schedule, "DAY_BEFORE");
                    }
                    LocalDateTime beforeAt = schedule.getStartAt().minusMinutes(minutesBefore);
                    if (!nowTokyo.isBefore(beforeAt) && nowTokyo.isBefore(schedule.getStartAt())) {
                        sent[0] += remindOnce(schedule, "BEFORE_START");
                    }
                });
        org.springframework.transaction.PlatformTransactionManager txManager =
                transactionManagerProvider == null ? null
                        : transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            work.run();
        } else {
            new org.springframework.transaction.support.TransactionTemplate(txManager)
                    .executeWithoutResult(status -> work.run());
        }
        return sent[0];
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
            // 本文は文言key＋日時の形で保存し、表示時に閲覧者の言語で解決する（#1391）。
            notificationService.publishToUser(userId, "INTERVIEW_REMINDER",
                    "notification.title.INTERVIEW_REMINDER",
                    NotificationMessageText.keyForm("notification.msg.INTERVIEW_REMINDER",
                            schedule.getStartAt().toString()),
                    linkUrl,
                    "INTERVIEW_REMINDER:" + schedule.getId() + ":" + kind + ":"
                            + schedule.getStartAt() + ":" + userId,
                    "interview");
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
                    NotificationMessageText.keyForm("notification.msg.INTERVIEW",
                            schedule.getStartAt().toString()),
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

    /**
     * 「面談の予定」側の変更を1on1側へ写す（#1383）。
     * targetStatusがnullなら日付だけそろえる（状態は日程確定のまま）。
     * 既に実施済・取消の1on1は履歴なので書き換えない。
     * 不参加（NO_SHOW）は1on1側に対応する状態が無いため写さない。
     */
    private void syncOneOnOne(InterviewSchedule schedule, String targetStatus) {
        if (!"ONE_ON_ONE".equals(schedule.getSubjectType()) || schedule.getSubjectId() == null) {
            return;
        }
        UpdateWrapper<OneOnOneRequest> update = new UpdateWrapper<OneOnOneRequest>()
                .eq("id", schedule.getSubjectId())
                .in("status", "申請", "日程確定")
                .set("scheduled_at", schedule.getStartAt().toLocalDate())
                .set("updated_at", LocalDateTime.now(clock));
        if (targetStatus != null) {
            update.set("status", targetStatus);
        }
        oneOnOneMapper.update(null, update);
    }

    private Set<String> participantKeys(List<InterviewParticipant> participants) {
        return participants.stream()
                .map(p -> participantKey(p.getParticipantType(), p.getParticipantId(),
                        p.getDisplayName(), p.getEmail()))
                .collect(Collectors.toSet());
    }

    private Set<String> participantInputKeys(List<ParticipantInput> inputs) {
        return inputs.stream()
                .map(p -> participantKey(p.participantType(), p.participantId(),
                        p.displayName(), p.email()))
                .collect(Collectors.toSet());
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
        // 1on1側は日付でしか判定しないため、当日の開始時刻前でも実施済にできて
        // しまう（レビュー低1）。つながった面談の開始日時で断り、呼び出し側の
        // 1on1更新も同一トランザクションで戻す。
        requireStarted(existing);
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
                        visibleOneOnOneIds(assignedEngineerIds()));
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
                Set<Long> oneOnOneIds = allOneOnOnes ? null : visibleOneOnOneIds(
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

    /**
     * 組織・担当範囲内の要員に紐づく1on1に加え、相手が異動した後でも
     * 自分が相手（counterpart）または予定の主催者（organizer）である1on1を見られるようにする（#1502）。
     */
    private Set<Long> visibleOneOnOneIds(Set<Long> engineerIds) {
        Set<Long> ids = new HashSet<>(oneOnOneIdsForEngineers(engineerIds));
        Long userId = SecurityUtils.currentUserId();
        if (userId != null) {
            oneOnOneMapper.selectList(new LambdaQueryWrapper<OneOnOneRequest>()
                            .eq(OneOnOneRequest::getCounterpartUserId, userId))
                    .stream().map(OneOnOneRequest::getId).forEach(ids::add);
            scheduleMapper.selectList(new LambdaQueryWrapper<InterviewSchedule>()
                            .eq(InterviewSchedule::getTenantId, tenant())
                            .eq(InterviewSchedule::getSubjectType, "ONE_ON_ONE")
                            .eq(InterviewSchedule::getOrganizerUserId, userId))
                    .stream().map(InterviewSchedule::getSubjectId).forEach(ids::add);
        }
        return ids;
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
        // 空・全部nullの本文はNullPointerExceptionでなく400で断る（#1437）。
        if (subjectType == null || !SUBJECT_TYPES.contains(subjectType) || subjectId == null) {
            throw BusinessException.of(400, "error.interview.subjectRequired");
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

    /**
     * 参加者の差し替え（#1389）。変わっていない参加者は行（番号）を残す。
     * 全消し・作り直しだと送信履歴の participant_id が宙に浮き、
     * 履歴の宛先名と「もう一度送る」が消える。
     */
    private void replaceParticipants(InterviewSchedule schedule, List<ParticipantInput> inputs) {
        List<InterviewParticipant> existing = participantsOf(schedule.getId());
        if (inputs == null) {
            existing.forEach(p -> participantMapper.deleteById(p.getId()));
            return;
        }
        // 解決（検証）は先に全部行い、不正な参加者があれば何も書き換えない。
        List<InterviewParticipant> resolved = inputs.stream()
                .map(input -> resolveParticipant(schedule, input)).toList();
        Map<String, java.util.Deque<InterviewParticipant>> reusable = new LinkedHashMap<>();
        existing.forEach(p -> reusable
                .computeIfAbsent(participantKey(p.getParticipantType(), p.getParticipantId(),
                        p.getDisplayName(), p.getEmail()), k -> new java.util.ArrayDeque<>())
                .add(p));
        Set<Long> keptIds = new HashSet<>();
        for (InterviewParticipant participant : resolved) {
            java.util.Deque<InterviewParticipant> candidates = reusable.get(
                    participantKey(participant.getParticipantType(), participant.getParticipantId(),
                            participant.getDisplayName(), participant.getEmail()));
            InterviewParticipant kept = candidates == null ? null : candidates.pollFirst();
            if (kept == null) {
                participantMapper.insert(participant);
            } else {
                keptIds.add(kept.getId());
                // 表示名・メール・外部区分の最新値を同じ行へ写す（番号は変えない）。
                participantMapper.update(null, new UpdateWrapper<InterviewParticipant>()
                        .eq("id", kept.getId())
                        .set("display_name", participant.getDisplayName())
                        .set("email", participant.getEmail())
                        .set("initial_name", participant.getInitialName())
                        .set("external_flag", participant.getExternalFlag())
                        .set("updated_at", LocalDateTime.now(clock)));
            }
        }
        existing.stream().filter(p -> !keptIds.contains(p.getId()))
                .forEach(p -> participantMapper.deleteById(p.getId()));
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
        // 人を選んでいない行・氏名の無いその他を黙って捨てず、項目別の文で断る（#1329）。
        if ("OTHER".equals(input.participantType())
                && (input.displayName() == null || input.displayName().isBlank())) {
            throw BusinessException.of(400, "error.interview.participantNameRequired");
        }
        if (!"OTHER".equals(input.participantType()) && input.participantId() == null
                && Set.of("USER", "ENGINEER", "CANDIDATE", "CUSTOMER_CONTACT")
                        .contains(input.participantType())) {
            throw BusinessException.of(400, "error.interview.participantPersonRequired");
        }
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
                // 候補者を見られない人（マネージャー等）が番号の直指定で候補者の
                // 氏名・メールを参加者へ写せないようにする（#1435の同型）。
                // 対象候補・一覧と同じ範囲（scope.candidates）で断る。
                if (!scope().candidates()) {
                    // 既にこの面談の参加者に入っている候補者をそのまま残す保存は
                    // 止めない（新規の追加だけを断る。残すだけでは新たな露出はない）。
                    boolean alreadyParticipant = input.participantId() != null
                            && participantMapper.selectCount(
                                    new LambdaQueryWrapper<InterviewParticipant>()
                                            .eq(InterviewParticipant::getScheduleId, schedule.getId())
                                            .eq(InterviewParticipant::getParticipantType, "CANDIDATE")
                                            .eq(InterviewParticipant::getParticipantId,
                                                    input.participantId())) > 0;
                    if (!alreadyParticipant) {
                        throw BusinessException.of(403, "error.accessDenied");
                    }
                }
                Candidate candidate = input.participantId() == null ? null
                        : candidateMapper.selectById(input.participantId());
                if (candidate == null || (candidate.getTenantId() != null
                        && !tenant().equals(candidate.getTenantId()))) {
                    throw BusinessException.of(400, "error.interview.invalidParticipant");
                }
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
            throw BusinessException.of(400, "error.interview.participantNameRequired");
        }
        // DB の列幅（氏名200・メール320）を超える入力は500でなく項目別の文で断る（#1331）。
        if (p.getDisplayName().length() > 200) {
            throw BusinessException.of(400, "error.interview.participantNameTooLong");
        }
        if (p.getEmail() != null && p.getEmail().length() > 320) {
            throw BusinessException.of(400, "error.interview.participantEmailTooLong");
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
        List<InterviewParticipant> participants = participantsOf(s.getId());
        Subjects subjects = subjects(List.of(s));
        return toDto(s, warnings, participants, lastMailStatus, subjects,
                organizerName(s.getOrganizerUserId()),
                resignedDates(subjects, participants));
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
        Subjects subjects = subjects(schedules);
        Map<Long, LocalDate> resignedDates = resignedDates(subjects,
                participants.values().stream().flatMap(List::stream).toList());
        List<Long> organizerIds = schedules.stream().map(InterviewSchedule::getOrganizerUserId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> organizerNames = organizerIds.isEmpty() ? Map.of()
                : sysUserMapper.selectBatchIds(organizerIds).stream()
                        .collect(Collectors.toMap(SysUser::getId,
                                u -> u.getRealName() == null ? u.getUsername() : u.getRealName(),
                                (a, b) -> a));
        return schedules.stream().map(s -> toDto(s, List.of(),
                participants.getOrDefault(s.getId(), List.of()),
                s.getLastMailDeliveryId() == null ? null : deliveryStatus.get(s.getLastMailDeliveryId()),
                subjects,
                organizerNames.get(s.getOrganizerUserId()), resignedDates)).toList();
    }

    /** 対象の表示名と、対象の要員の番号（候補者は要員でないため入らない）。キーは {@link #subjectKey}。 */
    private record Subjects(Map<String, String> names, Map<String, Long> engineerIds) {
    }

    /**
     * 対象・参加者の要員のうち退社済みの人の退職日（#1510）。保存せず表示のたびに求めるので、
     * 復職で resigned_at が空に戻れば印も消える。件数が増えても1回で読む。
     */
    private Map<Long, LocalDate> resignedDates(Subjects subjects, List<InterviewParticipant> participants) {
        List<Long> engineerIds = new ArrayList<>(subjects.engineerIds().values());
        participants.stream().filter(p -> "ENGINEER".equals(p.getParticipantType()))
                .map(InterviewParticipant::getParticipantId).forEach(engineerIds::add);
        Map<Long, LocalDate> result = new java.util.HashMap<>();
        engineersById(engineerIds).values().stream().filter(e -> e.getResignedAt() != null)
                .forEach(e -> result.put(e.getId(), e.getResignedAt()));
        return result;
    }

    /** 面談の日が退職日より後のときだけ退職日を返す。 */
    private static LocalDate resignedBefore(InterviewSchedule s, Long engineerId, Map<Long, LocalDate> resignedDates) {
        LocalDate resignedAt = engineerId == null ? null : resignedDates.get(engineerId);
        return resignedAt != null && s.getStartAt() != null
                && s.getStartAt().toLocalDate().isAfter(resignedAt) ? resignedAt : null;
    }

    private static String subjectKey(String subjectType, Long subjectId) {
        return subjectType + ":" + subjectId;
    }

    private Subjects subjects(List<InterviewSchedule> schedules) {
        Map<String, List<Long>> ids = schedules.stream().collect(Collectors.groupingBy(
                InterviewSchedule::getSubjectType,
                Collectors.mapping(InterviewSchedule::getSubjectId, Collectors.toList())));
        Map<String, String> names = new java.util.HashMap<>();
        Map<String, Long> engineerIds = new java.util.HashMap<>();
        if (ids.containsKey("PROPOSAL")) {
            List<Proposal> proposals = proposalMapper.selectBatchIds(ids.get("PROPOSAL"));
            proposals.stream().filter(p -> p.getEngineerId() != null)
                    .forEach(p -> engineerIds.put(subjectKey("PROPOSAL", p.getId()), p.getEngineerId()));
            proposalOptions(proposals)
                    .forEach(o -> names.put(subjectKey("PROPOSAL", o.id()), o.name()));
        }
        if (ids.containsKey("CANDIDATE")) {
            candidateMapper.selectBatchIds(ids.get("CANDIDATE"))
                    .forEach(c -> names.put(subjectKey("CANDIDATE", c.getId()), c.getName()));
        }
        if (ids.containsKey("ONE_ON_ONE")) {
            List<OneOnOneRequest> requests = oneOnOneMapper.selectBatchIds(ids.get("ONE_ON_ONE"));
            requests.stream().filter(r -> r.getEngineerId() != null)
                    .forEach(r -> engineerIds.put(subjectKey("ONE_ON_ONE", r.getId()), r.getEngineerId()));
            oneOnOneOptions(requests)
                    .forEach(o -> names.put(subjectKey("ONE_ON_ONE", o.id()), o.name()));
        }
        return new Subjects(names, engineerIds);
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

    private String organizerName(Long organizerUserId) {
        if (organizerUserId == null) return null;
        SysUser user = sysUserMapper.selectById(organizerUserId);
        return user == null ? null
                : (user.getRealName() == null ? user.getUsername() : user.getRealName());
    }

    private InterviewDto toDto(InterviewSchedule s, List<String> warnings,
                               List<InterviewParticipant> participants, String lastMailStatus,
                               Subjects subjects, String organizerName,
                               Map<Long, LocalDate> resignedDates) {
        String subjectKey = subjectKey(s.getSubjectType(), s.getSubjectId());
        return new InterviewDto(s.getId(), s.getSubjectType(), s.getSubjectId(), s.getKind(), s.getRoundNo(),
                s.getExpectedContractForm(), Integer.valueOf(1).equals(s.getWorkerRequestedFlag()),
                s.getWorkerRequestedDate(), s.getStartAt(), s.getEndAt(), s.getLocationType(),
                s.getLocationText(), s.getMeetingUrl(), s.getStatus(), s.getOrganizerUserId(),
                s.getInternalMemo(), s.getResultMemo(), s.getCalendarUid(), s.getCalendarSequence(),
                s.getVersion(),
                participants.stream()
                        .map(p -> new ParticipantDto(p.getId(), p.getParticipantType(), p.getParticipantId(),
                                p.getDisplayName(), p.getEmail(), Integer.valueOf(1).equals(p.getExternalFlag()),
                                "ENGINEER".equals(p.getParticipantType())
                                        ? resignedBefore(s, p.getParticipantId(), resignedDates) : null))
                        .toList(),
                warnings, s.getLastMailDeliveryId(), lastMailStatus,
                subjects.names().get(subjectKey), organizerName,
                resignedBefore(s, subjects.engineerIds().get(subjectKey), resignedDates));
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
