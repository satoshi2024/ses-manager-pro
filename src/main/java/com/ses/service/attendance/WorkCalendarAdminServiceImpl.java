package com.ses.service.attendance;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.audit.ActorType;
import com.ses.common.audit.ConfirmationSource;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDayCount;
import com.ses.dto.attendance.calendar.WorkCalendarDayDto;
import com.ses.dto.attendance.calendar.WorkCalendarDayInput;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDetailDto;
import com.ses.dto.attendance.calendar.WorkCalendarDto;
import com.ses.dto.attendance.calendar.WorkCalendarGenerateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarHolidayRequest;
import com.ses.dto.attendance.calendar.WorkCalendarLeaveRow;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.attendance.calendar.WorkCalendarStatusRequest;
import com.ses.dto.attendance.calendar.WorkCalendarUpdateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarWeekRule;
import com.ses.entity.AuditLog;
import com.ses.entity.Engineer;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.WorkCalendar;
import com.ses.entity.WorkCalendarDay;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.WorkCalendarAdminMapper;
import com.ses.mapper.WorkCalendarDayMapper;
import com.ses.mapper.WorkCalendarMapper;
import com.ses.service.AuditLogService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 休日の設定（勤務の暦）の登録・編集。
 *
 * <ul>
 *   <li>同じ範囲（全社・法人・組織・個人）で有効期間の重なる有効な暦を拒む。検査と登録は、範囲の行の排他 lock で直列にする。</li>
 *   <li>計算済みの勤怠（{@code t_employee_attendance} の分）は、暦を後から変えても書き換わらない（計算の結果を行に保存している）。
 *       入力中・差戻しの月は、日を保存し直した時に新しい内容で計算する（その月の所定時間の合計も変わる）。</li>
 *   <li>休暇の分は、申請・承認の時にその時の暦で計算する。申請中の休暇は、変わった後の暦で計算した分が申請した分と違うと承認できない
 *       （却下し、新しく申請してもらう）。承認済みの休暇の月の分は変わらない（取消は承認した時の分を戻す。どちらも
 *       {@code LeaveApprovalAdapter}）。暦が無くなった範囲では、勤怠の入力も休暇の申請・承認もできない。</li>
 *   <li>変わる日・覆う期間に、計算済みの勤怠か休暇（申請中・差戻し・承認済み）があれば、件数を返して確認（{@code confirmed}）を求め、
 *       確認が無ければ何も書かない。登録・有効化・無効化・期間の変更・日の変更の全てで行う。</li>
 *   <li>今日を含む有効な暦がその範囲から無くなる変更も、確認を求める（全社は機能「お問い合わせ管理と顧客満足度」の開放の条件、法人は
 *       勤怠と休暇の計算の最後のよりどころ）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class WorkCalendarAdminServiceImpl implements WorkCalendarAdminService {

    static final String ACTIVE = "有効";
    static final String INACTIVE = "無効";
    static final String COMPANY = "COMPANY";
    static final String LEGAL_ENTITY = "LEGAL_ENTITY";
    static final String ORGANIZATION = "ORGANIZATION";
    static final String ENGINEER = "ENGINEER";

    /** 1つの暦の有効期間の上限（3年。日を一括で作る量の上限でもある）。 */
    static final int MAX_PERIOD_DAYS = 1096;
    /** 個別の日の変更の1回の上限。 */
    static final int MAX_DAYS_PER_REQUEST = 400;
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DAY_NAME_LENGTH = 100;
    private static final int MAX_MINUTES = 24 * 60;
    private static final int INSERT_CHUNK = 200;
    private static final long MAX_PAGE_SIZE = 100L;
    private static final String LEAVE_APPROVED = "承認済";
    private static final String AUDIT_METHOD = "WORK_CAL";
    private static final int AUDIT_STATE_MAX_LENGTH = 255;
    private static final int AUDIT_DAY_NAME_MAX_LENGTH = 30;

    private final WorkCalendarMapper workCalendarMapper;
    private final WorkCalendarDayMapper workCalendarDayMapper;
    private final WorkCalendarAdminMapper adminMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final EngineerMapper engineerMapper;
    private final AttendanceScopeMapper attendanceScopeMapper;
    private final AuditLogService auditLogService;
    private final Clock clock;

    // ---------------------------------------------------------------- 参照

    @Override
    public IPage<WorkCalendarDto> page(long current, long size, String scopeType, String status, String keyword) {
        LambdaQueryWrapper<WorkCalendar> query = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(scopeType)) {
            switch (scopeType) {
                case COMPANY -> query.isNull(WorkCalendar::getLegalEntityId).isNull(WorkCalendar::getOrganizationId)
                        .isNull(WorkCalendar::getEngineerId);
                case LEGAL_ENTITY -> query.isNotNull(WorkCalendar::getLegalEntityId)
                        .isNull(WorkCalendar::getOrganizationId).isNull(WorkCalendar::getEngineerId);
                case ORGANIZATION -> query.isNotNull(WorkCalendar::getOrganizationId).isNull(WorkCalendar::getEngineerId);
                case ENGINEER -> query.isNotNull(WorkCalendar::getEngineerId);
                default -> throw BusinessException.of(400, "error.workCalendar.scopeInvalid");
            }
        }
        if (StringUtils.hasText(status)) {
            query.eq(WorkCalendar::getStatus, status);
        }
        if (StringUtils.hasText(keyword)) {
            query.like(WorkCalendar::getName, LikeEscape.escape(keyword.trim()));
        }
        // 全社の暦を先に出し、新しい期間から並べる。
        query.orderByAsc(WorkCalendar::getEngineerId).orderByAsc(WorkCalendar::getOrganizationId)
                .orderByAsc(WorkCalendar::getLegalEntityId).orderByDesc(WorkCalendar::getValidFrom)
                .orderByDesc(WorkCalendar::getId);
        Page<WorkCalendar> page = workCalendarMapper.selectPage(
                PageUtils.safePage(current, size, 20L, MAX_PAGE_SIZE), query);
        Page<WorkCalendarDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(toDtos(page.getRecords()));
        return result;
    }

    @Override
    public WorkCalendarDetailDto detail(Long id, LocalDate from, LocalDate to) {
        WorkCalendar calendar = requireCalendar(id);
        LocalDate start = from == null ? calendar.getValidFrom() : from;
        LocalDate end = to != null ? to
                : calendar.getValidTo() != null ? calendar.getValidTo() : start.plusDays(MAX_PERIOD_DAYS - 1L);
        if (end.isBefore(start) || ChronoUnit.DAYS.between(start, end) >= MAX_PERIOD_DAYS) {
            throw BusinessException.of(400, "error.workCalendar.periodTooLong");
        }
        WorkCalendarDetailDto dto = new WorkCalendarDetailDto();
        dto.setCalendar(toDtos(List.of(calendar)).get(0));
        dto.setDays(days(id, start, end).values().stream().map(WorkCalendarAdminServiceImpl::toDayDto).toList());
        dto.setAttendanceDays(adminMapper.countAttendance(id));
        dto.setLegalEntityCalendars(dto.getCalendar().getLegalEntityCalendars());
        return dto;
    }

    // ---------------------------------------------------------------- 登録・変更

    /** 分離 level を REPEATABLE READ に固定する（行の無い範囲の gap lock で二重の登録を防ぐ。{@code selectScopeForUpdate}）。 */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult create(WorkCalendarCreateRequest request) {
        if (request == null) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        WorkCalendar calendar = scopeOf(request);
        calendar.setName(requireName(request.name()));
        requirePeriod(request.validFrom(), request.validTo());
        calendar.setValidFrom(request.validFrom());
        calendar.setValidTo(request.validTo());
        calendar.setStatus(ACTIVE);
        calendar.setVersion(0);
        Map<DayOfWeek, WorkCalendarWeekRule> rules = requireRules(request.weekRules());
        WorkCalendarHolidayCsv.Parsed holidays = parseHolidays(request.holidayCsv(), request.holidayDayType(), false);

        List<WorkCalendar> sameScope = lockScope(calendar);
        requireNoOverlap(sameScope, null, calendar.getValidFrom(), calendar.getValidTo());

        Map<LocalDate, WorkCalendarDay> days = generated(calendar.getValidFrom(), calendar.getValidTo(), rules);
        if (request.copyFromId() != null) {
            days.putAll(copied(request.copyFromId(), calendar.getValidFrom(), calendar.getValidTo()));
        }
        int skipped = overlay(days, holidays, request.holidayDayType());
        WorkCalendarSaveResult impact = result(calendar);
        addCovered(impact, calendar, calendar.getValidFrom(), calendar.getValidTo());
        if (needsConfirmation(impact) && !Boolean.TRUE.equals(request.confirmed())) {
            return impact;
        }
        if (workCalendarMapper.insert(calendar) != 1) {
            throw BusinessException.of(409, "error.workCalendar.versionConflict");
        }
        writeDays(calendar.getId(), new ArrayList<>(days.values()));
        audit("WORK_CALENDAR_CREATED", calendar, null, state(calendar) + ";days=" + days.size() + impactState(impact));
        impact.setId(calendar.getId());
        WorkCalendarSaveResult result = saved(impact, calendar.getVersion(), days.size());
        result.setSkippedHolidays(skipped);
        result.setInvalidHolidayLines(holidays.invalidLines());
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult update(Long id, WorkCalendarUpdateRequest request) {
        if (request == null) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        String name = requireName(request.name());
        requirePeriod(request.validFrom(), request.validTo());
        Locked locked = lock(id, request.version());
        WorkCalendar current = locked.calendar();
        if (isActive(current)) {
            requireNoOverlap(locked.scope(), id, request.validFrom(), request.validTo());
        }
        WorkCalendarSaveResult impact = result(current);
        if (isActive(current)) {
            addChanged(impact, current,
                    adminMapper.selectAttendanceDatesOutside(id, request.validFrom(), request.validTo()));
            // 期間から外れる日と、新しく入る日（日が未登録なら勤怠は入力できず、休暇は0分になる）の休暇
            addLeaves(impact, current, outside(current, request.validFrom(), request.validTo()));
            addNewlyCoveredAttendance(impact, current, request.validFrom(), request.validTo());
            uncovered(impact, current, uncoversToday(locked.scope(), current, request.validFrom(), request.validTo()));
        }
        if (needsConfirmation(impact) && !Boolean.TRUE.equals(request.confirmed())) {
            return impact;
        }
        String before = state(current);
        WorkCalendar patch = new WorkCalendar();
        patch.setId(id);
        patch.setName(name);
        patch.setValidFrom(request.validFrom());
        patch.setValidTo(request.validTo());
        patch.setVersion(current.getVersion());
        requireUpdated(workCalendarMapper.updateById(patch));
        current.setName(name);
        current.setValidFrom(request.validFrom());
        current.setValidTo(request.validTo());
        audit("WORK_CALENDAR_UPDATED", current, before, state(current) + impactState(impact));
        impact.setMissingDays(missingDays(current));
        return saved(impact, patch.getVersion(), 0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult changeStatus(Long id, WorkCalendarStatusRequest request) {
        if (request == null || (!ACTIVE.equals(request.status()) && !INACTIVE.equals(request.status()))) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        Locked locked = lock(id, request.version());
        WorkCalendar current = locked.calendar();
        boolean activate = ACTIVE.equals(request.status());
        if (activate == isActive(current)) {
            throw BusinessException.of(409, "error.workCalendar.versionConflict");
        }
        if (activate) {
            requirePeriod(current.getValidFrom(), current.getValidTo());
            requireNoOverlap(locked.scope(), id, current.getValidFrom(), current.getValidTo());
            requireKnownLegalEntity(current);
        }
        WorkCalendarSaveResult impact = result(current);
        if (activate) {
            addCovered(impact, current, current.getValidFrom(), current.getValidTo());
        } else {
            impact.setAttendanceDays(adminMapper.countAttendance(id));
            addLeaves(impact, current, List.of(new Period(current.getValidFrom(), end(current))));
            uncovered(impact, current, uncoversToday(locked.scope(), current, null, null));
        }
        if (needsConfirmation(impact) && !Boolean.TRUE.equals(request.confirmed())) {
            return impact;
        }
        String before = state(current);
        WorkCalendar patch = new WorkCalendar();
        patch.setId(id);
        patch.setStatus(request.status());
        patch.setVersion(current.getVersion());
        requireUpdated(workCalendarMapper.updateById(patch));
        current.setStatus(request.status());
        audit("WORK_CALENDAR_STATUS_CHANGED", current, before, state(current) + impactState(impact));
        if (activate) {
            impact.setMissingDays(missingDays(current));
        }
        return saved(impact, patch.getVersion(), 0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult generate(Long id, WorkCalendarGenerateRequest request) {
        if (request == null) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        Map<DayOfWeek, WorkCalendarWeekRule> rules = requireRules(request.weekRules());
        requirePeriod(request.from(), request.to());
        Locked locked = lock(id, request.version());
        requireInsidePeriod(locked.calendar(), request.from(), request.to());
        Map<LocalDate, WorkCalendarDay> existing = days(id, request.from(), request.to());
        Map<LocalDate, WorkCalendarDay> wanted = new TreeMap<>();
        generated(request.from(), request.to(), rules).forEach((date, day) -> {
            WorkCalendarDay before = existing.get(date);
            if (before == null || (Boolean.TRUE.equals(request.overwrite()) && differs(before, day))) {
                wanted.put(date, day);
            }
        });
        return applyDays(locked.calendar(), existing, wanted, request.confirmed(), "WORK_CALENDAR_DAYS_GENERATED");
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult saveDays(Long id, WorkCalendarDaysRequest request) {
        if (request == null || request.days() == null || request.days().isEmpty()) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        if (request.days().size() > MAX_DAYS_PER_REQUEST) {
            throw BusinessException.of(400, "error.workCalendar.tooManyDays", MAX_DAYS_PER_REQUEST);
        }
        Locked locked = lock(id, request.version());
        Map<LocalDate, WorkCalendarDay> wanted = new TreeMap<>();
        for (WorkCalendarDayInput input : request.days()) {
            WorkCalendarDay day = dayOf(input);
            requireInsidePeriod(locked.calendar(), day.getCalendarDate(), day.getCalendarDate());
            if (wanted.put(day.getCalendarDate(), day) != null) {
                throw BusinessException.of(400, "error.workCalendar.dayDuplicated");
            }
        }
        Map<LocalDate, WorkCalendarDay> existing = existingOn(id, wanted);
        wanted.entrySet().removeIf(entry -> !differs(existing.get(entry.getKey()), entry.getValue()));
        return applyDays(locked.calendar(), existing, wanted, request.confirmed(), "WORK_CALENDAR_DAYS_CHANGED");
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = Isolation.REPEATABLE_READ)
    public WorkCalendarSaveResult applyHolidays(Long id, WorkCalendarHolidayRequest request) {
        if (request == null) {
            throw BusinessException.of(400, "error.workCalendar.invalid");
        }
        WorkCalendarHolidayCsv.Parsed holidays = parseHolidays(request.csv(), request.dayType(), true);
        Locked locked = lock(id, request.version());
        WorkCalendar calendar = locked.calendar();
        Map<LocalDate, WorkCalendarDay> wanted = new TreeMap<>();
        int skipped = 0;
        for (Map.Entry<LocalDate, String> holiday : holidays.holidays().entrySet()) {
            if (!inside(calendar, holiday.getKey())) {
                skipped++;
                continue;
            }
            wanted.put(holiday.getKey(), holidayOf(holiday.getKey(), holiday.getValue(), request.dayType(), null));
        }
        if (wanted.size() > MAX_DAYS_PER_REQUEST) {
            throw BusinessException.of(400, "error.workCalendar.tooManyDays", MAX_DAYS_PER_REQUEST);
        }
        Map<LocalDate, WorkCalendarDay> existing = existingOn(id, wanted);
        // 既に休日の日は区分を変えず、名称だけを付ける（法定休日の日曜に重なった祝日を所定休日へ弱めない）。
        wanted.replaceAll((date, day) -> holidayOf(date, day.getDayName(), request.dayType(), existing.get(date)));
        wanted.entrySet().removeIf(entry -> !differs(existing.get(entry.getKey()), entry.getValue()));
        WorkCalendarSaveResult result = applyDays(calendar, existing, wanted, request.confirmed(),
                "WORK_CALENDAR_HOLIDAYS_APPLIED");
        result.setSkippedHolidays(skipped);
        result.setInvalidHolidayLines(holidays.invalidLines());
        return result;
    }

    /** 有効期間の中の、日が未登録の日数（未登録の日は、勤怠を入力できず、休暇は0分になる）。 */
    private long missingDays(WorkCalendar calendar) {
        return ChronoUnit.DAYS.between(calendar.getValidFrom(), calendar.getValidTo()) + 1
                - adminMapper.countDaysBetween(calendar.getId(), calendar.getValidFrom(), calendar.getValidTo());
    }

    // ---------------------------------------------------------------- 日の書込み

    /** 変わる日を書く。計算済みの勤怠がある日を変えるなら確認を求め、確認が無ければ何も書かない。 */
    private WorkCalendarSaveResult applyDays(WorkCalendar calendar, Map<LocalDate, WorkCalendarDay> existing,
                                             Map<LocalDate, WorkCalendarDay> wanted, Boolean confirmed, String auditCode) {
        // 名称だけの変更は計算に影響しない。
        List<LocalDate> affected = wanted.entrySet().stream()
                .filter(entry -> calculationDiffers(existing.get(entry.getKey()), entry.getValue()))
                .map(Map.Entry::getKey).toList();
        WorkCalendarSaveResult impact = result(calendar);
        addChanged(impact, calendar, affected);
        if (isActive(calendar)) {
            addLeaves(impact, calendar, affected.stream().map(date -> new Period(date, date)).toList());
        }
        impact.setChangedDays(wanted.size());
        if (needsConfirmation(impact) && !Boolean.TRUE.equals(confirmed)) {
            return impact;
        }
        if (wanted.isEmpty()) {
            impact.setSaved(true);
            impact.setVersion(calendar.getVersion());
            return impact;
        }
        writeDays(calendar.getId(), new ArrayList<>(wanted.values()));
        WorkCalendar patch = new WorkCalendar();
        patch.setId(calendar.getId());
        patch.setVersion(calendar.getVersion());
        patch.setName(calendar.getName());
        requireUpdated(workCalendarMapper.updateById(patch));
        auditDays(auditCode, calendar, existing, wanted, impactState(impact));
        return saved(impact, patch.getVersion(), wanted.size());
    }

    private void writeDays(Long calendarId, List<WorkCalendarDay> days) {
        for (int start = 0; start < days.size(); start += INSERT_CHUNK) {
            adminMapper.upsertDays(calendarId, days.subList(start, Math.min(days.size(), start + INSERT_CHUNK)));
        }
    }

    private Map<LocalDate, WorkCalendarDay> days(Long calendarId, LocalDate from, LocalDate to) {
        Map<LocalDate, WorkCalendarDay> result = new TreeMap<>();
        workCalendarDayMapper.selectList(new LambdaQueryWrapper<WorkCalendarDay>()
                        .eq(WorkCalendarDay::getCalendarId, calendarId)
                        .ge(WorkCalendarDay::getCalendarDate, from)
                        .le(WorkCalendarDay::getCalendarDate, to)
                        .orderByAsc(WorkCalendarDay::getCalendarDate))
                .forEach(day -> result.put(day.getCalendarDate(), day));
        return result;
    }

    private Map<LocalDate, WorkCalendarDay> existingOn(Long calendarId, Map<LocalDate, WorkCalendarDay> wanted) {
        if (wanted.isEmpty()) {
            return Map.of();
        }
        Map<LocalDate, WorkCalendarDay> result = new HashMap<>();
        workCalendarDayMapper.selectList(new LambdaQueryWrapper<WorkCalendarDay>()
                        .eq(WorkCalendarDay::getCalendarId, calendarId)
                        .in(WorkCalendarDay::getCalendarDate, wanted.keySet()))
                .forEach(day -> result.put(day.getCalendarDate(), day));
        return result;
    }

    private static Map<LocalDate, WorkCalendarDay> generated(LocalDate from, LocalDate to,
                                                             Map<DayOfWeek, WorkCalendarWeekRule> rules) {
        Map<LocalDate, WorkCalendarDay> days = new TreeMap<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            WorkCalendarWeekRule rule = rules.get(date.getDayOfWeek());
            days.put(date, WorkCalendarDay.builder().calendarDate(date).dayType(rule.dayType())
                    .scheduledMinutes(minutesOf(rule.dayType(), rule.scheduledMinutes())).build());
        }
        return days;
    }

    /** 複製の元の日のうち、新しい期間の中のもの。登録できない区分の日があれば、黙って読み替えずに拒む。 */
    private Map<LocalDate, WorkCalendarDay> copied(Long sourceId, LocalDate from, LocalDate to) {
        requireCalendar(sourceId);
        Map<LocalDate, WorkCalendarDay> result = new TreeMap<>();
        days(sourceId, from, to).forEach((date, day) -> {
            String type = WorkCalendarDayTypes.normalizeForCopy(day.getDayType());
            if (type == null) {
                throw BusinessException.of(400, "error.workCalendar.copyTypeUnsupported");
            }
            result.put(date, WorkCalendarDay.builder().calendarDate(date).dayType(type)
                    .scheduledMinutes(WorkCalendarDayTypes.isHoliday(type) ? null : day.getScheduledMinutes())
                    .dayName(day.getDayName()).build());
        });
        return result;
    }

    /** 祝日を日へ重ねる。期間の外の祝日は使わず、件数を返す。 */
    private static int overlay(Map<LocalDate, WorkCalendarDay> days, WorkCalendarHolidayCsv.Parsed holidays,
                               String dayType) {
        int skipped = 0;
        for (Map.Entry<LocalDate, String> holiday : holidays.holidays().entrySet()) {
            WorkCalendarDay before = days.get(holiday.getKey());
            if (before == null) {
                skipped++;
            } else {
                days.put(holiday.getKey(), holidayOf(holiday.getKey(), holiday.getValue(), dayType, before));
            }
        }
        return skipped;
    }

    private static WorkCalendarDay holidayOf(LocalDate date, String name, String dayType, WorkCalendarDay before) {
        String type = before != null && WorkCalendarDayTypes.isHoliday(before.getDayType())
                ? before.getDayType() : dayType;
        String dayName = StringUtils.hasText(name) ? name : before == null ? null : before.getDayName();
        return WorkCalendarDay.builder().calendarDate(date).dayType(type).dayName(dayName).build();
    }

    // ---------------------------------------------------------------- 検査

    private WorkCalendar scopeOf(WorkCalendarCreateRequest request) {
        String type = request.scopeType() == null ? "" : request.scopeType();
        Long legalEntityId = request.legalEntityId();
        Long organizationId = request.organizationId();
        Long engineerId = request.engineerId();
        WorkCalendar calendar = new WorkCalendar();
        switch (type) {
            case COMPANY -> {
                if (legalEntityId != null || organizationId != null || engineerId != null) {
                    throw BusinessException.of(400, "error.workCalendar.scopeInvalid");
                }
            }
            case LEGAL_ENTITY -> {
                List<Long> known = attendanceScopeMapper.selectAllLegalEntityIds();
                if (legalEntityId == null || organizationId != null || engineerId != null
                        || known == null || !known.contains(legalEntityId)) {
                    throw BusinessException.of(400, "error.workCalendar.legalEntityUnknown");
                }
                calendar.setLegalEntityId(legalEntityId);
            }
            case ORGANIZATION -> {
                if (organizationId == null || legalEntityId != null || engineerId != null
                        || organizationUnitMapper.selectById(organizationId) == null) {
                    throw BusinessException.of(400, "error.workCalendar.organizationUnknown");
                }
                calendar.setOrganizationId(organizationId);
            }
            case ENGINEER -> {
                if (engineerId == null || legalEntityId != null || organizationId != null
                        || engineerMapper.selectByIdForTenant(engineerId,
                        AccountingTenantContextHolder.requireTenantContext()) == null) {
                    throw BusinessException.of(400, "error.workCalendar.engineerUnknown");
                }
                calendar.setEngineerId(engineerId);
            }
            default -> throw BusinessException.of(400, "error.workCalendar.scopeInvalid");
        }
        return calendar;
    }

    private static String requireName(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty() || value.length() > MAX_NAME_LENGTH) {
            throw BusinessException.of(400, "error.workCalendar.nameInvalid");
        }
        return value;
    }

    private static void requirePeriod(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw BusinessException.of(400, "error.workCalendar.periodInvalid");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_PERIOD_DAYS) {
            throw BusinessException.of(400, "error.workCalendar.periodTooLong");
        }
    }

    private static Map<DayOfWeek, WorkCalendarWeekRule> requireRules(List<WorkCalendarWeekRule> rules) {
        Map<DayOfWeek, WorkCalendarWeekRule> result = new HashMap<>();
        boolean working = false;
        for (WorkCalendarWeekRule rule : rules == null ? List.<WorkCalendarWeekRule>of() : rules) {
            if (rule == null || rule.dayOfWeek() == null || rule.dayOfWeek() < 1 || rule.dayOfWeek() > 7
                    || !WorkCalendarDayTypes.isRegistrable(rule.dayType())
                    || !validMinutes(rule.dayType(), rule.scheduledMinutes())
                    || result.put(DayOfWeek.of(rule.dayOfWeek()), rule) != null) {
                throw BusinessException.of(400, "error.workCalendar.weekRuleInvalid");
            }
            working |= WorkCalendarDayTypes.WORKING.equals(rule.dayType());
        }
        // 稼働日が1つも無い規則では、サービスデスクの期限が計算できない（次の稼働日が見つからない）。
        if (result.size() != 7 || !working) {
            throw BusinessException.of(400, "error.workCalendar.weekRuleInvalid");
        }
        return result;
    }

    private static boolean validMinutes(String dayType, Integer minutes) {
        return WorkCalendarDayTypes.isHoliday(dayType) || (minutes != null && minutes >= 1 && minutes <= MAX_MINUTES);
    }

    /** 休日は所定時間を持たない（読む側は NULL を「所定なし＝休日」と読む。0 とは意味が違う）。 */
    private static Integer minutesOf(String dayType, Integer minutes) {
        return WorkCalendarDayTypes.isHoliday(dayType) ? null : minutes;
    }

    private static WorkCalendarDay dayOf(WorkCalendarDayInput input) {
        if (input == null || input.date() == null || !WorkCalendarDayTypes.isRegistrable(input.dayType())
                || !validMinutes(input.dayType(), input.scheduledMinutes())) {
            throw BusinessException.of(400, "error.workCalendar.dayInvalid");
        }
        String name = input.dayName() == null || input.dayName().isBlank() ? null : input.dayName().trim();
        if (name != null && name.length() > MAX_DAY_NAME_LENGTH) {
            throw BusinessException.of(400, "error.workCalendar.dayInvalid");
        }
        return WorkCalendarDay.builder().calendarDate(input.date()).dayType(input.dayType())
                .scheduledMinutes(minutesOf(input.dayType(), input.scheduledMinutes())).dayName(name).build();
    }

    /** 誤りの行番号を、文言へ入れる形（先頭20件まで）にする。 */
    private static String joinLineNumbers(List<Integer> lines) {
        return lines.stream().limit(20).map(String::valueOf).collect(Collectors.joining(", "));
    }

    private static WorkCalendarHolidayCsv.Parsed parseHolidays(String csv, String dayType, boolean required) {
        if (!StringUtils.hasText(csv)) {
            if (required) {
                throw BusinessException.of(400, "error.workCalendar.holidayEmpty");
            }
            return WorkCalendarHolidayCsv.parse(null);
        }
        if (csv.length() > WorkCalendarHolidayCsv.MAX_LENGTH) {
            throw BusinessException.of(400, "error.workCalendar.holidayTooLong");
        }
        if (!WorkCalendarDayTypes.isHoliday(dayType)) {
            throw BusinessException.of(400, "error.workCalendar.holidayTypeInvalid");
        }
        WorkCalendarHolidayCsv.Parsed parsed = WorkCalendarHolidayCsv.parse(csv);
        // 読めない行・同じ日の重なりがある一覧では表を作らない（#1073）。誤りの無い行だけで
        // 有効な表を作ると、見落とした祝日が稼働日のまま計算に使われるため、直してから登録させる。
        if (!parsed.invalidLines().isEmpty()) {
            throw BusinessException.of(400, "error.workCalendar.holidayInvalidLines",
                    joinLineNumbers(parsed.invalidLines()));
        }
        if (!parsed.duplicateLines().isEmpty()) {
            throw BusinessException.of(400, "error.workCalendar.holidayDuplicateLines",
                    joinLineNumbers(parsed.duplicateLines()));
        }
        if (parsed.holidays().isEmpty()) {
            throw BusinessException.of(400, "error.workCalendar.holidayEmpty");
        }
        return parsed;
    }

    /** 範囲の行を lock し、編集の元の版と同じ暦を返す。 */
    private Locked lock(Long id, Integer expectedVersion) {
        WorkCalendar discovered = requireCalendar(id);
        List<WorkCalendar> scope = lockScope(discovered);
        WorkCalendar current = scope.stream().filter(row -> Objects.equals(row.getId(), id)).findFirst()
                .orElseThrow(() -> BusinessException.of(404, "error.workCalendar.notFound"));
        if (expectedVersion == null || !expectedVersion.equals(current.getVersion())) {
            throw BusinessException.of(409, "error.workCalendar.versionConflict");
        }
        return new Locked(current, scope);
    }

    private List<WorkCalendar> lockScope(WorkCalendar calendar) {
        return adminMapper.selectScopeForUpdate(calendar.getLegalEntityId(), calendar.getOrganizationId(),
                calendar.getEngineerId());
    }

    private record Locked(WorkCalendar calendar, List<WorkCalendar> scope) {
    }

    private WorkCalendar requireCalendar(Long id) {
        WorkCalendar calendar = id == null ? null : workCalendarMapper.selectById(id);
        if (calendar == null) {
            throw BusinessException.of(404, "error.workCalendar.notFound");
        }
        return calendar;
    }

    private static void requireUpdated(int updated) {
        if (updated != 1) {
            throw BusinessException.of(409, "error.workCalendar.versionConflict");
        }
    }

    private static void requireNoOverlap(List<WorkCalendar> scope, Long excludedId, LocalDate from, LocalDate to) {
        for (WorkCalendar other : scope) {
            if (Objects.equals(other.getId(), excludedId) || !isActive(other)) {
                continue;
            }
            boolean before = other.getValidTo() != null && other.getValidTo().isBefore(from);
            if (!before && !other.getValidFrom().isAfter(to)) {
                throw BusinessException.of(409, "error.workCalendar.periodOverlap");
            }
        }
    }

    private static boolean inside(WorkCalendar calendar, LocalDate date) {
        return !date.isBefore(calendar.getValidFrom())
                && (calendar.getValidTo() == null || !date.isAfter(calendar.getValidTo()));
    }

    private static void requireInsidePeriod(WorkCalendar calendar, LocalDate from, LocalDate to) {
        if (!inside(calendar, from) || !inside(calendar, to)) {
            throw BusinessException.of(400, "error.workCalendar.dayOutsidePeriod");
        }
    }

    /** 法人の番号が付け替えられた後に、前の番号の表を有効に戻さない（登録の時と同じ検査）。 */
    private void requireKnownLegalEntity(WorkCalendar calendar) {
        if (LEGAL_ENTITY.equals(scopeTypeOf(calendar))) {
            List<Long> known = attendanceScopeMapper.selectAllLegalEntityIds();
            if (known == null || !known.contains(calendar.getLegalEntityId())) {
                throw BusinessException.of(400, "error.workCalendar.legalEntityUnknown");
            }
        }
    }

    /** 読む側は「有効」のほか、サービスデスクの期限では「ACTIVE」も有効に数える。 */
    private static boolean isActive(WorkCalendar calendar) {
        return ACTIVE.equals(calendar.getStatus()) || "ACTIVE".equals(calendar.getStatus());
    }

    // ---------------------------------------------------------------- 影響

    /** 期間（両端を含む）。 */
    private record Period(LocalDate from, LocalDate to) {
        private boolean overlaps(LocalDate start, LocalDate end) {
            return !start.isAfter(to) && !end.isBefore(from);
        }
    }

    private static final LocalDate OPEN_END = LocalDate.of(9999, 12, 31);

    private static LocalDate end(WorkCalendar calendar) {
        return calendar.getValidTo() == null ? OPEN_END : calendar.getValidTo();
    }

    private static WorkCalendarSaveResult result(WorkCalendar calendar) {
        WorkCalendarSaveResult result = new WorkCalendarSaveResult();
        result.setId(calendar.getId());
        result.setVersion(calendar.getVersion());
        return result;
    }

    /** この暦で計算済みの勤怠のうち、変わる日のもの。 */
    private void addChanged(WorkCalendarSaveResult result, WorkCalendar calendar, List<LocalDate> affectedDates) {
        if (!affectedDates.isEmpty()) {
            result.setAttendanceDays(adminMapper.countAttendanceOn(calendar.getId(), affectedDates));
            result.setConfirmedAttendanceDays(adminMapper.countConfirmedAttendanceOn(calendar.getId(), affectedDates));
        }
    }

    /** 登録・有効化: 覆う期間の、この範囲の計算済みの勤怠と休暇（全社の暦は勤怠・休暇の計算に使わない）。 */
    private void addCovered(WorkCalendarSaveResult result, WorkCalendar calendar, LocalDate from, LocalDate to) {
        LocalDate end = to == null ? OPEN_END : to;
        addScopeAttendance(result, calendar, from, end);
        addLeaves(result, calendar, List.of(new Period(from, end)));
    }

    /** 期間の変更で新しく覆う日の、この範囲の計算済みの勤怠。 */
    private void addNewlyCoveredAttendance(WorkCalendarSaveResult result, WorkCalendar calendar, LocalDate from, LocalDate to) {
        if (from.isBefore(calendar.getValidFrom())) {
            addScopeAttendance(result, calendar, from, earlier(to, calendar.getValidFrom().minusDays(1)));
        }
        if (to.isAfter(end(calendar))) {
            addScopeAttendance(result, calendar, later(from, end(calendar).plusDays(1)), to);
        }
    }

    private void addScopeAttendance(WorkCalendarSaveResult result, WorkCalendar calendar, LocalDate from, LocalDate to) {
        if (COMPANY.equals(scopeTypeOf(calendar))) {
            return;
        }
        result.setAttendanceDays(result.getAttendanceDays() + adminMapper.countScopeAttendance(calendar.getLegalEntityId(),
                calendar.getOrganizationId(), calendar.getEngineerId(), from, to, false));
        result.setConfirmedAttendanceDays(result.getConfirmedAttendanceDays() + adminMapper.countScopeAttendance(
                calendar.getLegalEntityId(), calendar.getOrganizationId(), calendar.getEngineerId(), from, to, true));
    }

    /** 期間の変更で、今の期間と新しい期間の片方だけに入る日。 */
    private static List<Period> outside(WorkCalendar calendar, LocalDate from, LocalDate to) {
        List<Period> periods = new ArrayList<>();
        addPeriod(periods, earlier(from, calendar.getValidFrom()), later(from, calendar.getValidFrom()).minusDays(1));
        addPeriod(periods, earlier(to, end(calendar)).plusDays(1), later(to, end(calendar)));
        return periods;
    }

    private static void addPeriod(List<Period> periods, LocalDate from, LocalDate to) {
        if (!from.isAfter(to)) {
            periods.add(new Period(from, to));
        }
    }

    private static LocalDate earlier(LocalDate left, LocalDate right) {
        return left.isBefore(right) ? left : right;
    }

    private static LocalDate later(LocalDate left, LocalDate right) {
        return left.isAfter(right) ? left : right;
    }

    /** 期間のどれかに掛かる、この範囲の申請中・差戻し・承認済みの休暇。 */
    private void addLeaves(WorkCalendarSaveResult result, WorkCalendar calendar, List<Period> periods) {
        if (periods.isEmpty() || COMPANY.equals(scopeTypeOf(calendar))) {
            return;
        }
        LocalDate from = periods.stream().map(Period::from).min(LocalDate::compareTo).orElseThrow();
        LocalDate to = periods.stream().map(Period::to).max(LocalDate::compareTo).orElseThrow();
        for (WorkCalendarLeaveRow leave : adminMapper.selectLeaves(calendar.getLegalEntityId(), calendar.getOrganizationId(),
                calendar.getEngineerId(), from, to)) {
            if (periods.stream().noneMatch(period -> period.overlaps(leave.getStartDate(), leave.getEndDate()))) {
                continue;
            }
            if (LEAVE_APPROVED.equals(leave.getStatus())) {
                result.setApprovedLeaves(result.getApprovedLeaves() + 1);
            } else {
                result.setPendingLeaves(result.getPendingLeaves() + 1);
            }
        }
    }

    private static void uncovered(WorkCalendarSaveResult result, WorkCalendar calendar, boolean uncovered) {
        if (COMPANY.equals(scopeTypeOf(calendar))) {
            result.setCompanyWideUncovered(uncovered);
        } else {
            result.setScopeUncovered(uncovered);
        }
    }

    private static boolean needsConfirmation(WorkCalendarSaveResult impact) {
        return impact.getAttendanceDays() > 0 || impact.getPendingLeaves() > 0 || impact.getApprovedLeaves() > 0
                || impact.isCompanyWideUncovered() || impact.isScopeUncovered();
    }

    /** 監査に残す影響（確認して続けた時だけ）。 */
    private static String impactState(WorkCalendarSaveResult impact) {
        return needsConfirmation(impact) ? ";attendanceDays=" + impact.getAttendanceDays() + ";confirmedAttendanceDays="
                + impact.getConfirmedAttendanceDays() + ";pendingLeaves=" + impact.getPendingLeaves() + ";approvedLeaves="
                + impact.getApprovedLeaves() : "";
    }

    /**
     * この暦の変更の後、同じ範囲の今日を含む有効な暦が無くなるか（今は有る場合だけ）。{@code from}・{@code to} は変更の後の期間
     * （無効にする時は null）。
     */
    private boolean uncoversToday(List<WorkCalendar> scope, WorkCalendar calendar, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        if (!inside(calendar, today)) {
            return false;
        }
        boolean stillCovers = from != null && !today.isBefore(from) && !today.isAfter(to);
        return !stillCovers && scope.stream().noneMatch(other -> !Objects.equals(other.getId(), calendar.getId())
                && isActive(other) && inside(other, today));
    }

    private static boolean differs(WorkCalendarDay before, WorkCalendarDay after) {
        return calculationDiffers(before, after) || !Objects.equals(before.getDayName(), after.getDayName());
    }

    private static boolean calculationDiffers(WorkCalendarDay before, WorkCalendarDay after) {
        return before == null || !Objects.equals(before.getDayType(), after.getDayType())
                || !Objects.equals(before.getScheduledMinutes(), after.getScheduledMinutes());
    }

    private static WorkCalendarSaveResult saved(WorkCalendarSaveResult impact, Integer version, int changedDays) {
        impact.setSaved(true);
        impact.setVersion(version);
        impact.setChangedDays(changedDays);
        return impact;
    }

    // ---------------------------------------------------------------- 表示

    private static String scopeTypeOf(WorkCalendar calendar) {
        if (calendar.getEngineerId() != null) {
            return ENGINEER;
        }
        if (calendar.getOrganizationId() != null) {
            return ORGANIZATION;
        }
        return calendar.getLegalEntityId() != null ? LEGAL_ENTITY : COMPANY;
    }

    private List<WorkCalendarDto> toDtos(List<WorkCalendar> calendars) {
        if (calendars.isEmpty()) {
            return List.of();
        }
        Map<Long, WorkCalendarDayCount> counts = adminMapper.countDays(calendars.stream().map(WorkCalendar::getId).toList())
                .stream().collect(Collectors.toMap(WorkCalendarDayCount::getCalendarId, count -> count));
        Map<Long, String> organizations = new HashMap<>();
        List<Long> organizationIds = calendars.stream().map(WorkCalendar::getOrganizationId).filter(Objects::nonNull)
                .distinct().toList();
        if (!organizationIds.isEmpty()) {
            for (OrganizationUnit unit : organizationUnitMapper.selectBatchIds(organizationIds)) {
                organizations.put(unit.getId(), unit.getName());
            }
        }
        // 法人の名前は代表組織の名前（対象の候補と同じ規則: ルート組織を優先。#303）。
        // 無効化された後も一覧でどの法人か分かるよう、状態では絞らない。
        Map<Long, String> legalEntities = new HashMap<>();
        List<Long> legalEntityIds = calendars.stream().map(WorkCalendar::getLegalEntityId)
                .filter(Objects::nonNull).distinct().toList();
        if (!legalEntityIds.isEmpty()) {
            Map<Long, OrganizationUnit> representative = new HashMap<>();
            for (OrganizationUnit unit : organizationUnitMapper.selectList(
                    new LambdaQueryWrapper<OrganizationUnit>()
                            .in(OrganizationUnit::getLegalEntityId, legalEntityIds)
                            .orderByAsc(OrganizationUnit::getParentId)
                            .orderByAsc(OrganizationUnit::getCode)
                            .orderByAsc(OrganizationUnit::getId))) {
                OrganizationUnit current = representative.get(unit.getLegalEntityId());
                if (current == null || (current.getParentId() != null && unit.getParentId() == null)) {
                    representative.put(unit.getLegalEntityId(), unit);
                }
            }
            representative.forEach((id, unit) -> legalEntities.put(id, unit.getName()));
        }
        Map<Long, String> engineers = new HashMap<>();
        for (Long engineerId : calendars.stream().map(WorkCalendar::getEngineerId).filter(Objects::nonNull)
                .distinct().toList()) {
            Engineer engineer = engineerMapper.selectByIdForTenant(engineerId,
                    AccountingTenantContextHolder.requireTenantContext());
            if (engineer != null) {
                engineers.put(engineerId, engineer.getFullName());
            }
        }
        List<WorkCalendar> legalEntityCalendars = calendars.stream().anyMatch(calendar ->
                COMPANY.equals(scopeTypeOf(calendar))) ? activeLegalEntityCalendars() : List.of();
        LocalDate today = LocalDate.now(clock);
        List<WorkCalendarDto> result = new ArrayList<>();
        for (WorkCalendar calendar : calendars) {
            WorkCalendarDto dto = new WorkCalendarDto();
            dto.setId(calendar.getId());
            dto.setScopeType(scopeTypeOf(calendar));
            dto.setLegalEntityId(calendar.getLegalEntityId());
            dto.setLegalEntityName(legalEntities.get(calendar.getLegalEntityId()));
            dto.setOrganizationId(calendar.getOrganizationId());
            dto.setOrganizationName(organizations.get(calendar.getOrganizationId()));
            dto.setEngineerId(calendar.getEngineerId());
            dto.setEngineerName(engineers.get(calendar.getEngineerId()));
            dto.setName(calendar.getName());
            dto.setValidFrom(calendar.getValidFrom());
            dto.setValidTo(calendar.getValidTo());
            dto.setStatus(isActive(calendar) ? ACTIVE : INACTIVE);
            dto.setVersion(calendar.getVersion());
            WorkCalendarDayCount count = counts.get(calendar.getId());
            dto.setDayCount(count == null || count.getDayCount() == null ? 0 : count.getDayCount());
            dto.setHolidayCount(count == null || count.getHolidayCount() == null ? 0 : count.getHolidayCount());
            dto.setCurrent(isActive(calendar) && inside(calendar, today));
            if (COMPANY.equals(dto.getScopeType())) {
                Period period = new Period(calendar.getValidFrom(), end(calendar));
                dto.setLegalEntityCalendars(legalEntityCalendars.stream()
                        .filter(other -> period.overlaps(other.getValidFrom(), end(other))).count());
            }
            result.add(dto);
        }
        return result;
    }

    /** お問い合わせの期限は、法人の暦、全社の暦の順に使う（法人の暦がある期間は、全社の暦だけを変えても期限は変わらない）。 */
    private List<WorkCalendar> activeLegalEntityCalendars() {
        return workCalendarMapper.selectList(new LambdaQueryWrapper<WorkCalendar>()
                        .isNotNull(WorkCalendar::getLegalEntityId).isNull(WorkCalendar::getOrganizationId)
                        .isNull(WorkCalendar::getEngineerId))
                .stream().filter(WorkCalendarAdminServiceImpl::isActive).toList();
    }

    private static WorkCalendarDayDto toDayDto(WorkCalendarDay day) {
        WorkCalendarDayDto dto = new WorkCalendarDayDto();
        dto.setDate(day.getCalendarDate());
        dto.setDayType(day.getDayType());
        dto.setScheduledMinutes(day.getScheduledMinutes());
        dto.setDayName(day.getDayName());
        return dto;
    }

    // ---------------------------------------------------------------- 監査

    private static String state(WorkCalendar calendar) {
        return "scope=" + scopeTypeOf(calendar) + ";from=" + calendar.getValidFrom() + ";to=" + calendar.getValidTo()
                + ";status=" + calendar.getStatus();
    }

    /**
     * 変えた日の前後を全て残す（列は 255 文字なので、入りきらない分は同じ相関ID の次の行へ続ける。日が無かった時は「未登録」）。
     * 影響を確認して続けた時は、その件数を最初の行の前に付ける。
     */
    private void auditDays(String code, WorkCalendar calendar, Map<LocalDate, WorkCalendarDay> existing,
                           Map<LocalDate, WorkCalendarDay> wanted, String impactState) {
        String correlationId = UUID.randomUUID().toString();
        StringBuilder before = new StringBuilder(impactState.isEmpty() ? "" : impactState.substring(1));
        StringBuilder after = new StringBuilder();
        for (Map.Entry<LocalDate, WorkCalendarDay> day : wanted.entrySet()) {
            String from = day.getKey() + "=" + dayState(existing.get(day.getKey()));
            String to = day.getKey() + "=" + dayState(day.getValue());
            if (after.length() > 0 && (before.length() + from.length() + 1 > AUDIT_STATE_MAX_LENGTH
                    || after.length() + to.length() + 1 > AUDIT_STATE_MAX_LENGTH)) {
                audit(code, calendar, before.toString(), after.toString(), correlationId);
                before.setLength(0);
                after.setLength(0);
            }
            before.append(before.length() == 0 ? "" : ";").append(from);
            after.append(after.length() == 0 ? "" : ";").append(to);
        }
        audit(code, calendar, before.toString(), after.toString(), correlationId);
    }

    /** 監査に残す日の状態（区分/所定時間[名称]）。名称は一部だけにして、1日分が列の半分を超えないようにする。 */
    private static String dayState(WorkCalendarDay day) {
        if (day == null) {
            return "未登録";
        }
        String name = day.getDayName() == null ? "" : "[" + (day.getDayName().length() <= AUDIT_DAY_NAME_MAX_LENGTH
                ? day.getDayName() : day.getDayName().substring(0, AUDIT_DAY_NAME_MAX_LENGTH)) + "]";
        return day.getDayType() + (day.getScheduledMinutes() == null ? "" : "/" + day.getScheduledMinutes()) + name;
    }

    private void audit(String code, WorkCalendar calendar, String before, String after) {
        audit(code, calendar, before, after, UUID.randomUUID().toString());
    }

    /** 登録・変更と同じ transaction の必須の監査（書けなければ rollback する）。 */
    private void audit(String code, WorkCalendar calendar, String before, String after, String correlationId) {
        AuditLog entry = new AuditLog();
        entry.setUsername(SecurityUtils.currentUsername());
        entry.setMethod(AUDIT_METHOD);
        entry.setUri("/api/work-calendars/" + calendar.getId());
        entry.setStatus(200);
        entry.setApplicationCode(code);
        entry.setSuccessFlag(true);
        entry.setReferenceType("WORK_CALENDAR");
        entry.setReferenceId(calendar.getId());
        entry.setActorType(ActorType.HUMAN.name());
        entry.setConfirmationSource(ConfirmationSource.MANUAL_API.name());
        entry.setHumanUserId(SecurityUtils.currentUserId());
        entry.setCorrelationId(correlationId);
        entry.setBeforeState(limit(before));
        entry.setAfterState(limit(after));
        auditLogService.recordDomainEventRequired(entry);
    }

    private static String limit(String value) {
        return value == null || value.length() <= AUDIT_STATE_MAX_LENGTH ? value
                : value.substring(0, AUDIT_STATE_MAX_LENGTH);
    }
}
