package com.ses.service.attendance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarStatusRequest;
import com.ses.dto.attendance.calendar.WorkCalendarUpdateRequest;
import com.ses.test.TenantTestSecurity;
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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-UI-B P2-1・P2-2・P3-9・P3-10: 休日の設定の変更が休暇に及ぼす影響。休暇の分数は承認・取消の時に休日の表から計算するため、変わる日に
 * 申請中・承認済みの休暇があれば、登録・有効化・無効化・期間の変更を含めて確認を求め、確認が無ければ何も書かない。全社の表には、
 * 同じ期間の法人の表（お問い合わせの期限はそちらを使う）を示す。期間を延ばした時は足りない日の件数を返し、監査には変えた日の前後を残す。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class WorkCalendarLeaveImpactH2Test {

    private static final LocalDate MONDAY = LocalDate.of(2027, 4, 5);

    @Autowired
    private WorkCalendarAdminService service;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private Clock clock;

    private long organizationId;
    private long engineerId;
    private long legalCalendar;

    @BeforeEach
    void setUp() throws Exception {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        jdbc.update("DELETE FROM m_work_calendar_day");
        jdbc.update("DELETE FROM m_work_calendar");
        jdbc.update("UPDATE t_leave_request SET deleted_flag = 1");
        String code = "ENTUIB-" + System.nanoTime();
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status, "
                + "deleted_flag) VALUES (1, 1, ?, '休暇の試験の組織', '部', '2020-01-01', '有効', 0)", code);
        organizationId = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', 1, ?, '正社員', 'Bench', ?)", code, organizationId);
        engineerId = jdbc.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, code);
        JsonNode created = create("LEGAL_ENTITY", "\"legalEntityId\":1", "2027-04-01", "2028-03-31", true);
        assertThat(created.path("saved").asBoolean()).isTrue();
        legalCalendar = created.path("id").asLong();
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 変わる日に休暇があれば確認が無い限り書かず申請中と承認済みを分けて数える() throws Exception {
        leave(1L, MONDAY.minusDays(3), MONDAY, "承認済");
        leave(1L, MONDAY, MONDAY.plusDays(2), "申請中");
        leave(1L, MONDAY, MONDAY, "差戻し");
        leave(1L, MONDAY, MONDAY, "取消済");
        leave(1L, MONDAY.plusDays(10), MONDAY.plusDays(12), "承認済");
        leave(2L, MONDAY, MONDAY, "承認済");

        JsonNode asked = days(0, null, MONDAY);

        assertThat(asked.path("saved").asBoolean()).isFalse();
        assertThat(asked.path("pendingLeaves").asLong()).as("申請中と差戻し").isEqualTo(2);
        assertThat(asked.path("approvedLeaves").asLong()).isEqualTo(1);
        assertThat(dayType(MONDAY)).isEqualTo("通常");

        assertThat(days(0, true, MONDAY).path("saved").asBoolean()).isTrue();
        assertThat(dayType(MONDAY)).isEqualTo("所定休日");
        assertThat(days(1, null, MONDAY.plusDays(20)).path("saved").asBoolean()).as("休暇の無い日は確認を求めない").isTrue();
    }

    @Test
    void 上の範囲を覆う表の登録は休暇か計算済みの勤怠があれば確認を求める() throws Exception {
        leave(1L, MONDAY, MONDAY, "承認済");

        JsonNode asked = create("ORGANIZATION", "\"organizationId\":" + organizationId, "2027-04-01", "2027-04-30", null);
        assertThat(asked.path("saved").asBoolean()).isFalse();
        assertThat(asked.path("approvedLeaves").asLong()).isEqualTo(1);
        assertThat(calendars("organization_id = " + organizationId)).isZero();

        JsonNode outside = create("ENGINEER", "\"engineerId\":" + engineerId, "2027-05-01", "2027-05-31", null);
        assertThat(outside.path("saved").asBoolean()).as("休暇も勤怠も無い期間").isTrue();

        assertThat(create("ORGANIZATION", "\"organizationId\":" + organizationId, "2027-04-01", "2027-04-30", true)
                .path("saved").asBoolean()).isTrue();

        jdbc.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_calendar_id, "
                + "work_date, regular_minutes, status) VALUES (?, 1, ?, ?, '2027-06-07', 480, '入力中')", engineerId,
                organizationId, legalCalendar);
        JsonNode attendance = create("ENGINEER", "\"engineerId\":" + engineerId, "2027-06-01", "2027-06-30", null);
        assertThat(attendance.path("saved").asBoolean()).isFalse();
        assertThat(attendance.path("attendanceDays").asLong()).isEqualTo(1);
    }

    @Test
    void 無効化と有効化と期間の変更も休暇があれば確認を求める() throws Exception {
        leave(1L, MONDAY, MONDAY, "承認済");

        JsonNode deactivate = status("無効", 0, null);
        assertThat(deactivate.path("saved").asBoolean()).isFalse();
        assertThat(deactivate.path("approvedLeaves").asLong()).isEqualTo(1);
        JsonNode shrink = update("2027-05-01", "2028-03-31", 0, null);
        assertThat(shrink.path("saved").asBoolean()).isFalse();
        assertThat(shrink.path("approvedLeaves").asLong()).isEqualTo(1);

        assertThat(status("無効", 0, true).path("saved").asBoolean()).isTrue();
        JsonNode activate = status("有効", 1, null);
        assertThat(activate.path("saved").asBoolean()).isFalse();
        assertThat(activate.path("approvedLeaves").asLong()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM m_work_calendar WHERE id = ?", String.class, legalCalendar))
                .isEqualTo("無効");
        assertThat(status("有効", 1, true).path("saved").asBoolean()).isTrue();
    }

    /** 今日を含む法人の表が無くなると、個人・組織の表の無い要員は勤怠の入力も休暇の申請もできなくなる（全社の表は代わりにならない）。 */
    @Test
    void 今日を含む法人の表が無くなる変更は休暇が無くても確認を求める() throws Exception {
        LocalDate today = LocalDate.now(clock);
        jdbc.update("UPDATE m_work_calendar SET valid_from = ?, valid_to = ? WHERE id = ?", today.minusDays(5),
                today.plusDays(5), legalCalendar);

        JsonNode deactivate = status("無効", 0, null);
        assertThat(deactivate.path("saved").asBoolean()).isFalse();
        assertThat(deactivate.path("scopeUncovered").asBoolean()).isTrue();
        assertThat(deactivate.path("companyWideUncovered").asBoolean()).isFalse();
        assertThat(update(today.plusDays(1).toString(), today.plusDays(5).toString(), 0, null)
                .path("scopeUncovered").asBoolean()).isTrue();
        assertThat(update(today.toString(), today.plusDays(5).toString(), 0, null).path("saved").asBoolean()).isTrue();
    }

    @Test
    void 期間を延ばすと足りない日の件数を返す() throws Exception {
        JsonNode extended = update("2027-04-01", "2028-04-10", 0, null);

        assertThat(extended.path("saved").asBoolean()).isTrue();
        assertThat(extended.path("missingDays").asLong()).isEqualTo(10);
        assertThat(update("2027-04-01", "2028-03-31", 1, null).path("missingDays").asLong()).isZero();
    }

    @Test
    void 全社の表には同じ期間の有効な法人の表を示す() throws Exception {
        JsonNode company = create("COMPANY", null, "2027-04-01", "2028-03-31", null);
        assertThat(company.path("saved").asBoolean()).isTrue();

        JsonNode detail = objectMapper.valueToTree(service.detail(company.path("id").asLong(), null, null));
        assertThat(detail.path("legalEntityCalendars").asLong()).isEqualTo(1);
        assertThat(objectMapper.valueToTree(service.detail(legalCalendar, null, null)).path("legalEntityCalendars").asLong())
                .as("法人の表には出さない").isZero();

        assertThat(status("無効", 0, true).path("saved").asBoolean()).isTrue();
        assertThat(objectMapper.valueToTree(service.detail(company.path("id").asLong(), null, null))
                .path("legalEntityCalendars").asLong()).as("無効の表は使われない").isZero();
    }

    /** P3-10: 変えた日の前後を監査に残す。列の長さを超える件数は、行を分けて全て残す。 */
    @Test
    void 変えた日の前後を監査に全て残す() throws Exception {
        assertThat(days(0, null, MONDAY, MONDAY.plusDays(1)).path("saved").asBoolean()).isTrue();

        List<Map<String, Object>> rows = audits("WORK_CALENDAR_DAYS_CHANGED");
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(String.valueOf(row.get("before_state"))).contains("2027-04-05=通常/480", "2027-04-06=通常/480");
            assertThat(String.valueOf(row.get("after_state"))).contains("2027-04-05=所定休日", "2027-04-06=所定休日");
        });

        LocalDate[] many = new LocalDate[60];
        for (int i = 0; i < many.length; i++) {
            many[i] = LocalDate.of(2027, 6, 1).plusDays(i);
        }
        assertThat(days(1, null, many).path("saved").asBoolean()).isTrue();
        List<Map<String, Object>> all = audits("WORK_CALENDAR_DAYS_CHANGED");
        String after = all.stream().map(row -> String.valueOf(row.get("after_state")))
                .collect(java.util.stream.Collectors.joining(";"));
        String before = all.stream().map(row -> String.valueOf(row.get("before_state")))
                .collect(java.util.stream.Collectors.joining(";"));
        for (LocalDate date : many) {
            // 土日は既に休日（区分が同じ日は変わった日に入らない）
            if (date.getDayOfWeek().getValue() <= 5) {
                assertThat(after).contains(date + "=所定休日");
                assertThat(before).contains(date + "=通常/480");
            }
        }
        assertThat(all).allSatisfy(row -> {
            assertThat(String.valueOf(row.get("before_state")).length()).isLessThanOrEqualTo(255);
            assertThat(String.valueOf(row.get("after_state")).length()).isLessThanOrEqualTo(255);
        });
        assertThat(all.stream().skip(1).map(row -> row.get("correlation_id")).distinct())
                .as("同じ操作の行は同じ相関ID").hasSize(1);
    }

    private JsonNode create(String scope, String target, String from, String to, Boolean confirmed) throws Exception {
        StringBuilder rules = new StringBuilder();
        for (int day = 1; day <= 7; day++) {
            rules.append(day == 1 ? "" : ",").append("{\"dayOfWeek\":").append(day).append(",\"dayType\":\"")
                    .append(day <= 5 ? "通常" : "所定休日").append("\",\"scheduledMinutes\":").append(day <= 5 ? 480 : null)
                    .append("}");
        }
        String json = "{\"scopeType\":\"" + scope + "\"," + (target == null ? "" : target + ",") + "\"name\":\"" + scope
                + "\",\"validFrom\":\"" + from + "\",\"validTo\":\"" + to + "\",\"weekRules\":[" + rules
                + "],\"confirmed\":" + confirmed + "}";
        return objectMapper.valueToTree(service.create(objectMapper.readValue(json, WorkCalendarCreateRequest.class)));
    }

    private JsonNode days(int version, Boolean confirmed, LocalDate... dates) throws Exception {
        StringBuilder days = new StringBuilder();
        for (LocalDate date : dates) {
            days.append(days.isEmpty() ? "" : ",").append("{\"date\":\"").append(date).append("\",\"dayType\":\"所定休日\"}");
        }
        String json = "{\"days\":[" + days + "],\"version\":" + version + ",\"confirmed\":" + confirmed + "}";
        return objectMapper.valueToTree(service.saveDays(legalCalendar,
                objectMapper.readValue(json, WorkCalendarDaysRequest.class)));
    }

    private JsonNode status(String status, int version, Boolean confirmed) {
        return objectMapper.valueToTree(service.changeStatus(legalCalendar,
                new WorkCalendarStatusRequest(status, version, confirmed)));
    }

    private JsonNode update(String from, String to, int version, Boolean confirmed) {
        return objectMapper.valueToTree(service.update(legalCalendar, new WorkCalendarUpdateRequest("法人の表",
                LocalDate.parse(from), LocalDate.parse(to), version, confirmed)));
    }

    private void leave(Long legalEntityId, LocalDate from, LocalDate to, String status) {
        jdbc.update("INSERT INTO t_leave_request (engineer_id, legal_entity_id, organization_id, leave_type, start_date, "
                + "end_date, requested_minutes, status) VALUES (?, ?, ?, '有給', ?, ?, 480, ?)", engineerId, legalEntityId,
                organizationId, from, to, status);
    }

    private String dayType(LocalDate date) {
        return jdbc.queryForObject("SELECT day_type FROM m_work_calendar_day WHERE calendar_id = ? AND calendar_date = ?",
                String.class, legalCalendar, date);
    }

    private long calendars(String where) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar WHERE " + where, Long.class);
        return count == null ? 0L : count;
    }

    private List<Map<String, Object>> audits(String code) {
        return jdbc.queryForList("SELECT before_state, after_state, correlation_id FROM t_audit_log "
                + "WHERE application_code = ? AND reference_id = ? ORDER BY id", code, legalCalendar);
    }
}
