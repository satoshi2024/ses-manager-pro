package com.ses.service.attendance;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDayDto;
import com.ses.dto.attendance.calendar.WorkCalendarDayInput;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDetailDto;
import com.ses.dto.attendance.calendar.WorkCalendarDto;
import com.ses.dto.attendance.calendar.WorkCalendarGenerateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarHolidayRequest;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.attendance.calendar.WorkCalendarStatusRequest;
import com.ses.dto.attendance.calendar.WorkCalendarUpdateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarWeekRule;
import com.ses.mapper.WorkCalendarMapper;
import com.ses.test.TenantTestSecurity;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-UI-A 2: 休日の設定。曜日の規則と祝日から日を作り、読む側（勤怠・お問い合わせの期限・機能の開放の条件）が同じ暦を読めること、
 * 同じ範囲の期間の重なりと古い版を拒むこと、計算済みの勤怠と当日の全社の暦に影響する変更は確認が無ければ何も書かないこと、
 * 確定した勤怠の値が変わらないことを確かめる。暦の表は試験の transaction の中で空にしてから入れる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WorkCalendarAdminServiceH2Test {

    /** 2027-04-01（木）〜 2028-03-31。試験の clock（今日）に関係なく使える期間。 */
    private static final LocalDate FROM = LocalDate.of(2027, 4, 1);
    private static final LocalDate TO = LocalDate.of(2028, 3, 31);
    private static final LocalDate MONDAY = LocalDate.of(2027, 4, 5);
    private static final LocalDate SATURDAY = LocalDate.of(2027, 4, 3);
    private static final LocalDate SUNDAY = LocalDate.of(2027, 4, 4);

    @Autowired
    private WorkCalendarAdminService service;
    @Autowired
    private WorkCalendarMapper workCalendarMapper;
    @Autowired
    private AttendanceCalculator attendanceCalculator;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Clock clock;

    private long organizationId;
    private long engineerId;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        jdbc.update("DELETE FROM m_work_calendar_day");
        jdbc.update("DELETE FROM m_work_calendar");
        String code = "ENTUI-" + System.nanoTime();
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status, "
                + "deleted_flag) VALUES (1, 1, ?, '休日の試験の組織', '部', '2020-01-01', '有効', 0)", code);
        organizationId = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', 1, ?, '正社員', 'Bench', ?)", code, organizationId);
        engineerId = jdbc.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, code);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 全社の暦は曜日の規則と祝日から日を作り全社の暦として読める() {
        WorkCalendarSaveResult result = service.create(company("2027年度", FROM, TO,
                "2027-04-29,昭和の日\n2027-05-02,日曜に重なる祝日\n2028-04-29,期間の外"));

        assertThat(result.isSaved()).isTrue();
        assertThat(result.getChangedDays()).isEqualTo(366);
        assertThat(result.getSkippedHolidays()).isEqualTo(1);
        assertThat(result.getInvalidHolidayLines()).isEmpty();
        Map<LocalDate, WorkCalendarDayDto> days = days(result.getId());
        assertThat(days.get(MONDAY).getDayType()).isEqualTo("通常");
        assertThat(days.get(MONDAY).getScheduledMinutes()).isEqualTo(480);
        assertThat(days.get(SATURDAY).getDayType()).isEqualTo("所定休日");
        assertThat(days.get(SATURDAY).getScheduledMinutes()).as("休日は所定時間を持たない（0 と NULL は意味が違う）").isNull();
        assertThat(days.get(SUNDAY).getDayType()).isEqualTo("法定休日");
        assertThat(days.get(LocalDate.of(2027, 4, 29)).getDayType()).isEqualTo("所定休日");
        assertThat(days.get(LocalDate.of(2027, 4, 29)).getDayName()).isEqualTo("昭和の日");
        assertThat(days.get(LocalDate.of(2027, 5, 2)).getDayType()).as("法定休日の日曜は弱めない").isEqualTo("法定休日");

        // 読む側: 全社の暦を見つける
        assertThat(workCalendarMapper.selectCompanyWideNotEndedBefore(MONDAY)).hasSize(1);
        // 勤怠は全社の暦を使わない（画面の案内と同じ）
        assertThatThrownBy(() -> attendanceCalculator.calculate(MONDAY, engineerId, 1L, organizationId,
                LocalTime.of(9, 0), LocalTime.of(18, 0), List.of(), 0)).isInstanceOf(BusinessException.class);
        assertThat(audits(result.getId())).containsExactly("WORK_CALENDAR_CREATED");
    }

    @Test
    void 祝日の一覧に誤りや重なりがあると表を作らず行番号で断る() {
        // #1073: 誤りの無い行だけで有効な表を作らない
        assertError(() -> service.create(company("誤り", FROM, TO,
                        "2027-04-29,昭和の日\n2027-13-40,誤り\n\n2027-05-03,憲法記念日\n2027-05-03,憲法記念日その2\nabc")),
                400, "error.workCalendar.holidayInvalidLines");
        assertError(() -> service.create(company("重なり", FROM, TO,
                        "2027-04-29,昭和の日\n2027-04-29,昭和の日その2")),
                400, "error.workCalendar.holidayDuplicateLines");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar", Integer.class)).isZero();

        // 既存の表への祝日の適用でも同じく断り、既存の日を変えない
        Long id = service.create(company("2027年度", FROM, TO, null)).getId();
        assertError(() -> service.applyHolidays(id,
                        new WorkCalendarHolidayRequest("2027-04-29,昭和の日\n2027-04-29,重なり", "所定休日", 0, true)),
                400, "error.workCalendar.holidayDuplicateLines");
        assertThat(days(id).get(LocalDate.of(2027, 4, 29)).getDayName()).isNull();
    }

    @Test
    void 全社の暦を法人へ複製すると祝日と個別の変更が写り勤怠の計算に使われる() {
        Long source = service.create(company("2027年度", FROM, TO, "2027-04-29,昭和の日")).getId();

        WorkCalendarSaveResult copy = service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 1L, null, null,
                "2027年度 法人", FROM, TO, weekRules(), null, null, source, null));

        assertThat(days(copy.getId()).get(LocalDate.of(2027, 4, 29)).getDayName()).isEqualTo("昭和の日");
        assertThat(attendanceCalculator.calculate(LocalDate.of(2027, 4, 29), engineerId, 1L, organizationId,
                LocalTime.of(9, 0), LocalTime.of(18, 0), List.of(), 0).workType()).isEqualTo("所定休日");
        assertThat(attendanceCalculator.calculate(MONDAY, engineerId, 1L, organizationId,
                LocalTime.of(9, 0), LocalTime.of(18, 0), List.of(), 0).workCalendarId()).isEqualTo(copy.getId());
    }

    @Test
    void 複製の元に読めない区分の日があれば拒み所定日は通常に読み替える() {
        Long source = service.create(company("元", FROM, TO, null)).getId();
        jdbc.update("UPDATE m_work_calendar_day SET day_type = '所定日' WHERE calendar_id = ? AND calendar_date = ?",
                source, MONDAY);
        Long copied = service.create(new WorkCalendarCreateRequest("ORGANIZATION", null, organizationId, null, "写し",
                FROM, TO, weekRules(), null, null, source, null)).getId();
        assertThat(days(copied).get(MONDAY).getDayType()).isEqualTo("通常");

        jdbc.update("UPDATE m_work_calendar_day SET day_type = '平日' WHERE calendar_id = ? AND calendar_date = ?",
                source, MONDAY);
        assertError(() -> service.create(new WorkCalendarCreateRequest("ENGINEER", null, null, engineerId, "写し",
                FROM, TO, weekRules(), null, null, source, null)), 400, "error.workCalendar.copyTypeUnsupported");
    }

    @Test
    void 同じ範囲で期間の重なる有効な暦を拒み別の範囲と無効の暦と続きの期間は許す() {
        Long first = service.create(company("2027年度", FROM, TO, null)).getId();

        assertError(() -> service.create(company("重なり", TO, TO.plusDays(10), null)), 409,
                "error.workCalendar.periodOverlap");
        service.create(company("2028年度", TO.plusDays(1), TO.plusDays(30), null));
        service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 1L, null, null, "法人", FROM, TO, weekRules(),
                null, null, null, null));
        service.create(new WorkCalendarCreateRequest("ORGANIZATION", null, organizationId, null, "組織", FROM, TO,
                weekRules(), null, null, null, null));
        service.create(new WorkCalendarCreateRequest("ENGINEER", null, null, engineerId, "個人", FROM, TO, weekRules(),
                null, null, null, null));

        // 無効にすると同じ期間で作れ、戻す時にまた重なりを確かめる
        service.changeStatus(first, new WorkCalendarStatusRequest("無効", 0, true));
        Long replacement = service.create(company("作り直し", FROM, TO, null)).getId();
        assertError(() -> service.changeStatus(first, new WorkCalendarStatusRequest("有効", 1, true)), 409,
                "error.workCalendar.periodOverlap");
        assertError(() -> service.update(replacement, new WorkCalendarUpdateRequest("延長", FROM, TO.plusDays(1), 0, true)),
                409, "error.workCalendar.periodOverlap");
    }

    @Test
    void 組織の範囲は法人の付いた既存の暦とも重なりを確かめる() {
        // 読む側は organization_id だけで探すため、以前に法人つきで登録された組織の暦とも重なる
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, name, valid_from, valid_to, status) "
                + "VALUES (1, ?, '以前の暦', '2027-01-01', NULL, '有効')", organizationId);

        assertError(() -> service.create(new WorkCalendarCreateRequest("ORGANIZATION", null, organizationId, null,
                "組織", FROM, TO, weekRules(), null, null, null, null)), 409, "error.workCalendar.periodOverlap");
    }

    @Test
    void 入力の誤りを拒む() {
        assertError(() -> service.create(company(" ", FROM, TO, null)), 400, "error.workCalendar.nameInvalid");
        assertError(() -> service.create(company("x".repeat(201), FROM, TO, null)), 400, "error.workCalendar.nameInvalid");
        assertError(() -> service.create(company("x", null, TO, null)), 400, "error.workCalendar.periodInvalid");
        assertError(() -> service.create(company("x", FROM, null, null)), 400, "error.workCalendar.periodInvalid");
        assertError(() -> service.create(company("x", TO, FROM, null)), 400, "error.workCalendar.periodInvalid");
        assertError(() -> service.create(company("x", FROM, FROM.plusDays(1096), null)), 400,
                "error.workCalendar.periodTooLong");
        assertError(() -> service.create(new WorkCalendarCreateRequest("COMPANY", 1L, null, null, "x", FROM, TO,
                weekRules(), null, null, null, null)), 400, "error.workCalendar.scopeInvalid");
        assertError(() -> service.create(new WorkCalendarCreateRequest("DEPARTMENT", null, null, null, "x", FROM, TO,
                weekRules(), null, null, null, null)), 400, "error.workCalendar.scopeInvalid");
        assertError(() -> service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 987654321L, null, null, "x", FROM,
                TO, weekRules(), null, null, null, null)), 400, "error.workCalendar.legalEntityUnknown");
        assertError(() -> service.create(new WorkCalendarCreateRequest("ORGANIZATION", null, -1L, null, "x", FROM, TO,
                weekRules(), null, null, null, null)), 400, "error.workCalendar.organizationUnknown");
        assertError(() -> service.create(new WorkCalendarCreateRequest("ENGINEER", null, null, -1L, "x", FROM, TO,
                weekRules(), null, null, null, null)), 400, "error.workCalendar.engineerUnknown");
        List<WorkCalendarWeekRule> sixDays = new ArrayList<>(weekRules());
        sixDays.remove(0);
        List<WorkCalendarWeekRule> unsupported = new ArrayList<>(weekRules());
        unsupported.set(0, new WorkCalendarWeekRule(1, "所定日", 480));
        List<WorkCalendarWeekRule> noMinutes = new ArrayList<>(weekRules());
        noMinutes.set(0, new WorkCalendarWeekRule(1, "通常", null));
        List<WorkCalendarWeekRule> allHolidays = new ArrayList<>();
        for (int day = 1; day <= 7; day++) {
            allHolidays.add(new WorkCalendarWeekRule(day, "所定休日", null));
        }
        for (List<WorkCalendarWeekRule> rules : List.of(sixDays, unsupported, noMinutes, allHolidays,
                List.<WorkCalendarWeekRule>of())) {
            assertError(() -> service.create(new WorkCalendarCreateRequest("COMPANY", null, null, null, "x", FROM, TO,
                    rules, null, null, null, null)), 400, "error.workCalendar.weekRuleInvalid");
        }
        assertError(() -> service.create(new WorkCalendarCreateRequest("COMPANY", null, null, null, "x", FROM, TO,
                weekRules(), "2027-04-29,昭和の日", "通常", null, null)), 400, "error.workCalendar.holidayTypeInvalid");
        assertError(() -> service.create(company("x", FROM, TO, "見出しだけ")), 400, "error.workCalendar.holidayEmpty");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar", Integer.class)).isZero();
    }

    @Test
    void 個別の日を直し古い版と期間の外と重複と多すぎる日を拒む() {
        Long id = service.create(company("2027年度", FROM, TO, null)).getId();

        WorkCalendarSaveResult saved = service.saveDays(id, new WorkCalendarDaysRequest(
                List.of(new WorkCalendarDayInput(MONDAY, "所定休日", 480, " 創立記念日 ")), 0, null));

        assertThat(saved.isSaved()).isTrue();
        assertThat(saved.getVersion()).isEqualTo(1);
        WorkCalendarDayDto day = days(id).get(MONDAY);
        assertThat(day.getDayType()).isEqualTo("所定休日");
        assertThat(day.getScheduledMinutes()).isNull();
        assertThat(day.getDayName()).isEqualTo("創立記念日");
        assertError(() -> service.saveDays(id, new WorkCalendarDaysRequest(
                List.of(new WorkCalendarDayInput(MONDAY, "通常", 480, null)), 0, true)), 409,
                "error.workCalendar.versionConflict");
        assertError(() -> service.saveDays(id, new WorkCalendarDaysRequest(
                List.of(new WorkCalendarDayInput(TO.plusDays(1), "通常", 480, null)), 1, null)), 400,
                "error.workCalendar.dayOutsidePeriod");
        WorkCalendarDayInput input = new WorkCalendarDayInput(MONDAY, "通常", 480, null);
        assertError(() -> service.saveDays(id, new WorkCalendarDaysRequest(List.of(input, input), 1, null)), 400,
                "error.workCalendar.dayDuplicated");
        for (WorkCalendarDayInput invalid : List.of(new WorkCalendarDayInput(MONDAY, "通常", 0, null),
                new WorkCalendarDayInput(MONDAY, "通常", 1441, null), new WorkCalendarDayInput(MONDAY, "休日", null, null),
                new WorkCalendarDayInput(null, "通常", 480, null),
                new WorkCalendarDayInput(MONDAY, "通常", 480, "あ".repeat(101)))) {
            assertError(() -> service.saveDays(id, new WorkCalendarDaysRequest(List.of(invalid), 1, null)), 400,
                    "error.workCalendar.dayInvalid");
        }
        List<WorkCalendarDayInput> tooMany = new ArrayList<>();
        for (int i = 0; i < 401; i++) {
            tooMany.add(new WorkCalendarDayInput(FROM.plusDays(i), "通常", 480, null));
        }
        assertError(() -> service.saveDays(id, new WorkCalendarDaysRequest(tooMany, 1, null)), 400,
                "error.workCalendar.tooManyDays");
    }

    @Test
    void 規則での作り直しは既定では無い日だけを作り指定した時だけ置き換える() {
        Long id = service.create(company("2027年度", FROM, TO, "2027-04-29,昭和の日")).getId();
        jdbc.update("DELETE FROM m_work_calendar_day WHERE calendar_id = ? AND calendar_date = ?", id, MONDAY);

        WorkCalendarSaveResult missing = service.generate(id, new WorkCalendarGenerateRequest(FROM, TO, weekRules(),
                false, 0, null));
        assertThat(missing.getChangedDays()).isEqualTo(1);
        assertThat(days(id).get(LocalDate.of(2027, 4, 29)).getDayName()).isEqualTo("昭和の日");

        WorkCalendarSaveResult replaced = service.generate(id, new WorkCalendarGenerateRequest(FROM, TO, weekRules(),
                true, 1, null));
        assertThat(replaced.getChangedDays()).isEqualTo(1);
        assertThat(days(id).get(LocalDate.of(2027, 4, 29)).getDayType()).isEqualTo("通常");

        WorkCalendarSaveResult holidays = service.applyHolidays(id, new WorkCalendarHolidayRequest(
                "2027-04-29,昭和の日\n2026-04-29,期間の外", "所定休日", 2, null));
        assertThat(holidays.getChangedDays()).isEqualTo(1);
        assertThat(holidays.getSkippedHolidays()).isEqualTo(1);
        assertThat(days(id).get(LocalDate.of(2027, 4, 29)).getDayType()).isEqualTo("所定休日");
    }

    @Test
    void 計算済みの勤怠がある日の変更は確認が無ければ何も書かず確認しても計算済みの値は変わらない() {
        Long id = service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 1L, null, null, "法人", FROM, TO,
                weekRules(), null, null, null, null)).getId();
        attendance(id, MONDAY, "締め済");
        attendance(id, MONDAY.plusDays(1), null);
        WorkCalendarDaysRequest change = new WorkCalendarDaysRequest(List.of(
                new WorkCalendarDayInput(MONDAY, "所定休日", null, null),
                new WorkCalendarDayInput(MONDAY.plusDays(1), "所定休日", null, null),
                new WorkCalendarDayInput(MONDAY.plusDays(2), "所定休日", null, null)), 0, null);

        WorkCalendarSaveResult asked = service.saveDays(id, change);

        assertThat(asked.isSaved()).isFalse();
        assertThat(asked.getAttendanceDays()).isEqualTo(2);
        assertThat(asked.getConfirmedAttendanceDays()).as("締め済みの月（同じ月の2日分）").isEqualTo(2);
        assertThat(days(id).get(MONDAY).getDayType()).isEqualTo("通常");

        WorkCalendarSaveResult confirmed = service.saveDays(id, new WorkCalendarDaysRequest(change.days(), 0, true));

        assertThat(confirmed.isSaved()).isTrue();
        assertThat(days(id).get(MONDAY).getDayType()).isEqualTo("所定休日");
        assertThat(jdbc.queryForMap("SELECT regular_minutes, overtime_minutes FROM t_employee_attendance "
                + "WHERE work_calendar_id = ? AND work_date = ?", id, MONDAY))
                .containsEntry("regular_minutes", 480).containsEntry("overtime_minutes", 0);
        // 名称だけの変更は計算に影響しないため確認を求めない
        assertThat(service.saveDays(id, new WorkCalendarDaysRequest(List.of(
                new WorkCalendarDayInput(MONDAY, "所定休日", null, "名称")), 1, null)).isSaved()).isTrue();
    }

    @Test
    void 期間を縮めて計算済みの勤怠が外に出る時と無効にする時も確認を求める() {
        Long id = service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 1L, null, null, "法人", FROM, TO,
                weekRules(), null, null, null, null)).getId();
        attendance(id, MONDAY, "入力中");

        WorkCalendarUpdateRequest shrink = new WorkCalendarUpdateRequest("法人", MONDAY.plusDays(1), TO, 0, null);
        assertThat(service.update(id, shrink).isSaved()).isFalse();
        assertThat(service.update(id, shrink).getAttendanceDays()).isEqualTo(1);
        assertThat(service.update(id, new WorkCalendarUpdateRequest("法人（改称）", FROM, TO, 0, null)).isSaved()).isTrue();
        assertThat(service.changeStatus(id, new WorkCalendarStatusRequest("無効", 1, null)).isSaved()).isFalse();
        assertThat(service.changeStatus(id, new WorkCalendarStatusRequest("無効", 1, true)).isSaved()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM m_work_calendar WHERE id = ?", String.class, id))
                .isEqualTo("無効");
        assertThat(audits(id)).containsExactly("WORK_CALENDAR_CREATED", "WORK_CALENDAR_UPDATED",
                "WORK_CALENDAR_STATUS_CHANGED");
    }

    /** ENT-UI-C P3-10: 日の足りない表を有効に戻した時も、足りない日の件数を返す（無効の間に期間を延ばした表など）。 */
    @Test
    void 日の足りない表を有効に戻すと足りない日の件数を返す() {
        Long id = service.create(company("2027年度", FROM, TO, null)).getId();
        service.changeStatus(id, new WorkCalendarStatusRequest("無効", 0, true));
        service.update(id, new WorkCalendarUpdateRequest("延ばす", FROM, TO.plusDays(3), 1, true));

        WorkCalendarSaveResult activated = service.changeStatus(id, new WorkCalendarStatusRequest("有効", 2, true));

        assertThat(activated.isSaved()).isTrue();
        assertThat(activated.getMissingDays()).isEqualTo(3);
        assertThat(service.changeStatus(id, new WorkCalendarStatusRequest("無効", 3, true)).getMissingDays()).isZero();
    }

    /** ENT-UI-B P3-7: 法人の番号が付け替えられた後に、前の番号の表を有効に戻せない。 */
    @Test
    void 使われていない番号の法人の表は有効に戻せない() {
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, name, valid_from, valid_to, status) "
                + "VALUES (987654, '前の番号の表', ?, ?, '無効')", FROM, TO);
        Long id = jdbc.queryForObject("SELECT id FROM m_work_calendar WHERE legal_entity_id = 987654", Long.class);

        assertError(() -> service.changeStatus(id, new WorkCalendarStatusRequest("有効", 0, true)), 400,
                "error.workCalendar.legalEntityUnknown");
    }

    @Test
    void 今日を含む全社の暦が無くなる変更は確認を求める() {
        LocalDate today = LocalDate.now(clock);
        Long id = service.create(company("今日を含む", today.minusDays(10), today.plusDays(10), null)).getId();

        WorkCalendarSaveResult asked = service.changeStatus(id, new WorkCalendarStatusRequest("無効", 0, null));
        assertThat(asked.isSaved()).isFalse();
        assertThat(asked.isCompanyWideUncovered()).isTrue();
        assertThat(service.update(id, new WorkCalendarUpdateRequest("縮める", today.plusDays(1), today.plusDays(10), 0,
                null)).isCompanyWideUncovered()).isTrue();
        assertThat(service.update(id, new WorkCalendarUpdateRequest("今日は含む", today, today.plusDays(10), 0, null))
                .isSaved()).isTrue();
        // 法人の暦は勤怠と休暇の計算の最後のよりどころなので、今日を含む暦が無くなる時は確認を求める（ENT-UI-B P2-1）
        Long legal = service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 1L, null, null, "法人",
                today.minusDays(1), today.plusDays(1), weekRules(), null, null, null, null)).getId();
        WorkCalendarSaveResult legalAsked = service.changeStatus(legal, new WorkCalendarStatusRequest("無効", 0, null));
        assertThat(legalAsked.isSaved()).isFalse();
        assertThat(legalAsked.isCompanyWideUncovered()).as("全社の暦ではない").isFalse();
        assertThat(service.changeStatus(legal, new WorkCalendarStatusRequest("無効", 0, true)).isSaved()).isTrue();
    }

    @Test
    void 一覧は全社の暦を先に出し範囲と状態と名称で絞り件数の上限を守る() {
        service.create(new WorkCalendarCreateRequest("ENGINEER", null, null, engineerId, "個人の表", FROM, TO, weekRules(),
                null, null, null, null));
        service.create(new WorkCalendarCreateRequest("ORGANIZATION", null, organizationId, null, "組織の表", FROM, TO,
                weekRules(), null, null, null, null));
        Long company = service.create(company("全社の表", FROM, TO, null)).getId();

        IPage<WorkCalendarDto> all = service.page(1, 20, null, null, null);
        assertThat(all.getTotal()).isEqualTo(3);
        WorkCalendarDto first = all.getRecords().get(0);
        assertThat(first.getId()).isEqualTo(company);
        assertThat(first.getScopeType()).isEqualTo("COMPANY");
        assertThat(first.getDayCount()).isEqualTo(366);
        assertThat(first.getHolidayCount()).isEqualTo(104);
        assertThat(service.page(1, 20, "ORGANIZATION", null, null).getRecords())
                .singleElement().satisfies(row -> assertThat(row.getOrganizationName()).isEqualTo("休日の試験の組織"));
        assertThat(service.page(1, 20, "ENGINEER", "有効", "個人").getRecords())
                .singleElement().satisfies(row -> assertThat(row.getEngineerName()).startsWith("ENTUI-"));
        assertThat(service.page(1, 20, null, "無効", null).getTotal()).isZero();
        assertThat(service.page(0, 100000, null, null, null).getSize()).isEqualTo(100);
        assertError(() -> service.page(1, 20, "OTHER", null, null), 400, "error.workCalendar.scopeInvalid");
        assertError(() -> service.detail(-1L, null, null), 404, "error.workCalendar.notFound");
        WorkCalendarDetailDto month = service.detail(company, FROM, LocalDate.of(2027, 4, 30));
        assertThat(month.getDays()).hasSize(30);
        assertError(() -> service.detail(company, FROM, FROM.plusYears(4)), 400, "error.workCalendar.periodTooLong");
    }

    /** #303: 範囲が法人の表は一覧で法人の名前（代表組織の名前）を返す。番号だけではどの法人か分からない。 */
    @Test
    void 法人の表の一覧は法人の名前を返す() {
        String suffix = String.valueOf(System.nanoTime());
        // 子組織を先に入れても、ルート組織の名前を法人の代表名にする（対象の候補と同じ規則）。
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, parent_id, "
                + "valid_from, status, deleted_flag) VALUES (1, 777001, ?, '技術第一部', '部', ?, '2020-01-01', '有効', 0)",
                "ENTUI-CHILD-" + suffix, organizationId);
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, "
                + "valid_from, status, deleted_flag) VALUES (1, 777001, ?, '本社', '事業部', '2020-01-01', '有効', 0)",
                "ENTUI-ROOT-" + suffix);
        service.create(new WorkCalendarCreateRequest("LEGAL_ENTITY", 777001L, null, null,
                "2026年度 標準会社カレンダー", FROM, TO, weekRules(), null, null, null, null));

        IPage<WorkCalendarDto> page = service.page(1, 20, "LEGAL_ENTITY", null, null);
        assertThat(page.getRecords()).hasSize(1);
        assertThat(page.getRecords().get(0).getLegalEntityId()).isEqualTo(777001L);
        assertThat(page.getRecords().get(0).getLegalEntityName()).isEqualTo("本社");
        // 詳細でも同じ名前を返す。
        assertThat(service.detail(page.getRecords().get(0).getId(), null, null).getCalendar().getLegalEntityName())
                .isEqualTo("本社");
    }

    private Map<LocalDate, WorkCalendarDayDto> days(Long id) {
        return service.detail(id, null, null).getDays().stream()
                .collect(java.util.stream.Collectors.toMap(WorkCalendarDayDto::getDate, day -> day));
    }

    private List<String> audits(Long id) {
        return jdbc.queryForList("SELECT application_code FROM t_audit_log WHERE reference_type = 'WORK_CALENDAR' "
                + "AND reference_id = ? AND method = 'WORK_CAL' ORDER BY id", String.class, id);
    }

    private void attendance(Long calendarId, LocalDate date, String monthStatus) {
        jdbc.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_calendar_id, "
                + "work_date, regular_minutes, overtime_minutes, status) VALUES (?, 1, ?, ?, ?, 480, 0, '入力中')",
                engineerId, organizationId, calendarId, date);
        if (monthStatus != null) {
            jdbc.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, work_month, status) "
                    + "VALUES (?, 1, ?, ?, ?)", engineerId, organizationId, date.withDayOfMonth(1), monthStatus);
        }
    }

    private static WorkCalendarCreateRequest company(String name, LocalDate from, LocalDate to, String holidays) {
        return new WorkCalendarCreateRequest("COMPANY", null, null, null, name, from, to, weekRules(), holidays,
                "所定休日", null, null);
    }

    static List<WorkCalendarWeekRule> weekRules() {
        List<WorkCalendarWeekRule> rules = new ArrayList<>();
        for (int day = 1; day <= 5; day++) {
            rules.add(new WorkCalendarWeekRule(day, "通常", 480));
        }
        rules.add(new WorkCalendarWeekRule(6, "所定休日", null));
        rules.add(new WorkCalendarWeekRule(7, "法定休日", 0));
        return rules;
    }

    private static void assertError(ThrowingCallable call, int code, String key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getMessageKey()).isEqualTo(key);
        });
    }
}
