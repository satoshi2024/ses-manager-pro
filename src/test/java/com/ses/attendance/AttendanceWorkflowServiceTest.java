package com.ses.attendance;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.attendance.AttendanceBreakRequest;
import com.ses.dto.attendance.AttendanceDayRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.AttendanceService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

/** T070の月次状態機械と締め済み編集拒否を確認するL2対象限定test。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AttendanceWorkflowServiceTest {

    private static final long USER_ID = 92001L;

    @Autowired
    private AttendanceService attendanceService;

    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private ApprovalEngineService approvalEngineService;

    private long engineerId;
    private long organizationId;
    private long calendarId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        String name = "T070-" + System.nanoTime();
        String code = "T070-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 1, ?, ?, '部門', '2026-01-01', '有効')", code, name);
        organizationId = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        insertScopedUser(USER_ID, "attendance-engineer", organizationId);
        insertScopedUser(93001L, "attendance-admin", organizationId);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status, organization_id) VALUES ('default', 1, ?, '正社員', 'Bench', ?)",
                name, organizationId);
        engineerId = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
        jdbcTemplate.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, engineer_id, name, valid_from, status) "
                + "VALUES (1, ?, ?, ?, '2026-01-01', '有効')", organizationId, engineerId, name);
        calendarId = jdbcTemplate.queryForObject("SELECT id FROM m_work_calendar WHERE engineer_id = ?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                + "VALUES (?, '2026-08-03', '通常', 480)", calendarId);
        // 共有 H2 で engineer id が再利用されると旧 link が UNIQUE(engineer_id) と衝突する
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getSysUserId, USER_ID)
                .or()
                .eq(EngineerAccountLink::getEngineerId, engineerId));
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(USER_ID);
        engineerAccountLinkMapper.insert(link);
        authenticate(USER_ID, "要員");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void 本人提出差戻し再提出承認締めの状態CASと締め後編集拒否() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(23, 0));
        request.setBreakMinutes(0);
        request.setWorkType("法定休日");

        attendanceService.saveMyDay(request);
        AttendanceMonth month = month();
        assertEquals("入力中", month.getStatus());
        assertEquals(840, month.getWorkedMinutes());
        assertEquals(480, month.getRegularMinutes());
        assertEquals(360, month.getOvertimeMinutes());
        assertEquals(60, month.getLateNightMinutes());

        attendanceService.submitMyMonth("2026-08");
        assertEquals("提出済", month().getStatus());

        authenticate(93001L, "管理者");
        attendanceService.reject(engineerId, "2026-08");
        assertEquals("差戻し", month().getStatus());

        authenticate(USER_ID, "要員");
        attendanceService.submitMyMonth("2026-08");
        assertEquals("提出済", month().getStatus());

        authenticate(93001L, "管理者");
        attendanceService.approve(engineerId, "2026-08");
        attendanceService.reject(engineerId, "2026-08");
        assertEquals("差戻し", month().getStatus());
        authenticate(USER_ID, "要員");
        attendanceService.submitMyMonth("2026-08");
        authenticate(93001L, "管理者");
        attendanceService.approve(engineerId, "2026-08");
        attendanceService.close(engineerId, "2026-08");
        assertEquals("締め済", month().getStatus());

        authenticate(USER_ID, "要員");
        assertThrows(BusinessException.class, () -> attendanceService.saveMyDay(request));
    }

    @Test
    void 再openは理由必須で承認engineへ委譲し締め済みを直接戻さない() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        AttendanceBreakRequest breakRequest = new AttendanceBreakRequest();
        breakRequest.setStartTime(LocalTime.of(12, 0));
        breakRequest.setEndTime(LocalTime.of(13, 0));
        request.setBreaks(List.of(breakRequest));
        request.setWorkType("通常");
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");
        authenticate(93001L, "管理者");
        attendanceService.approve(engineerId, "2026-08");
        attendanceService.close(engineerId, "2026-08");

        assertThrows(BusinessException.class,
                () -> attendanceService.reopen(engineerId, "2026-08", " "));
        assertEquals("締め済", month().getStatus());

        attendanceService.reopen(engineerId, "2026-08", "訂正申請の根拠");
        verify(approvalEngineService).request(any());
        assertEquals("締め済", month().getStatus());
    }

    @Test
    void 未来日の実績は保存できず既にある未来日を含む月は提出できない() {
        // #643: 当日に先の日の出退勤を保存して月の途中で提出でき、未来日の分が実働に含まれていた。
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"));
        AttendanceDayRequest future = new AttendanceDayRequest();
        future.setWorkDate(today.plusDays(1));
        future.setClockIn(LocalTime.of(9, 0));
        future.setClockOut(LocalTime.of(18, 0));
        future.setWorkType("通常");
        BusinessException saved = assertThrows(BusinessException.class,
                () -> attendanceService.saveMyDay(future));
        assertEquals(400, saved.getCode());
        assertEquals("error.attendance.futureDate", saved.getMessageKey());

        // チェック前・取込で入った未来日の行がある月は提出で拒否する。
        LocalDate futureDate = today.plusDays(1);
        jdbcTemplate.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, "
                        + "work_month, status, version) VALUES (?, 1, ?, ?, '入力中', 0)",
                engineerId, organizationId, futureDate.withDayOfMonth(1));
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, "
                        + "work_date, clock_in, clock_out, regular_minutes, work_type, source, status, version) "
                        + "VALUES (?, 1, ?, ?, '09:00', '18:00', 480, '通常', 'manual', '入力中', 0)",
                engineerId, organizationId, futureDate);
        String month = java.time.YearMonth.from(futureDate).toString();
        assertEquals("error.attendance.futureDate", assertThrows(BusinessException.class,
                () -> attendanceService.submitMyMonth(month)).getMessageKey());

        // 未来日の行を消せば、当日までの分として提出できる（月の途中の提出自体は止めない）。
        jdbcTemplate.update("DELETE FROM t_employee_attendance WHERE engineer_id = ? AND work_date = ?",
                engineerId, futureDate);
        attendanceService.submitMyMonth(month);
    }

    @Test
    void 承認前の提出は本人が取り下げて再編集再提出でき承認者へ通知される() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        AttendanceBreakRequest breakRequest = new AttendanceBreakRequest();
        breakRequest.setStartTime(LocalTime.of(12, 0));
        breakRequest.setEndTime(LocalTime.of(13, 0));
        request.setBreaks(List.of(breakRequest));
        request.setWorkType("通常");
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");
        assertEquals("提出済", month().getStatus());
        // 代行提出だった月を本人が取り下げた場合も想定し、代行提出者を残しておく。
        jdbcTemplate.update("UPDATE t_attendance_month SET proxy_submitted_by = 93001 WHERE id = ?",
                month().getId());

        // 提出済の間は編集できないが、取下げで入力中へ戻れば編集・再提出できる（#1779）。
        assertThrows(BusinessException.class, () -> attendanceService.saveMyDay(request));
        attendanceService.withdrawMyMonth("2026-08", "退勤時刻を誤入力したため");
        AttendanceMonth withdrawn = month();
        assertEquals("入力中", withdrawn.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(withdrawn.getSubmittedAt());
        org.junit.jupiter.api.Assertions.assertNull(withdrawn.getSubmittedBy());
        // 取下げ後は「代行提出」表示が残らないよう代行提出者も消える。
        org.junit.jupiter.api.Assertions.assertNull(withdrawn.getProxySubmittedBy());

        // 理由付きの通知が対象組織（承認者側）へ1件だけ残る。
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'ATTENDANCE_WITHDRAWN' "
                        + "AND organization_id = ? AND message LIKE '%退勤時刻を誤入力したため%'",
                Integer.class, organizationId));
        // 通知リンクは対象要員の行まで指す（NotificationLinks.attendance）。
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'ATTENDANCE_WITHDRAWN' AND link_url = ?",
                Integer.class, "/work-record/attendance?month=2026-08&engineerId=" + engineerId));

        // 繰り返し取下げは不正遷移で拒否され、状態も通知も増えない。
        BusinessException repeated = assertThrows(BusinessException.class,
                () -> attendanceService.withdrawMyMonth("2026-08", null));
        assertEquals("error.attendance.invalidTransition", repeated.getMessageKey());
        assertEquals("入力中", month().getStatus());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'ATTENDANCE_WITHDRAWN'",
                Integer.class));

        request.setClockOut(LocalTime.of(19, 0));
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");
        assertEquals("提出済", month().getStatus());
    }

    @Test
    void 承認済と締め済は取り下げできず理由が長すぎても拒否される() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        request.setWorkType("通常");
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");

        BusinessException tooLong = assertThrows(BusinessException.class,
                () -> attendanceService.withdrawMyMonth("2026-08", "あ".repeat(501)));
        assertEquals("error.attendance.withdrawReasonTooLong", tooLong.getMessageKey());
        assertEquals("提出済", month().getStatus());

        authenticate(93001L, "管理者");
        attendanceService.approve(engineerId, "2026-08");
        authenticate(USER_ID, "要員");
        BusinessException approved = assertThrows(BusinessException.class,
                () -> attendanceService.withdrawMyMonth("2026-08", null));
        assertEquals("error.attendance.invalidTransition", approved.getMessageKey());
        assertEquals("承認済", month().getStatus());

        authenticate(93001L, "管理者");
        attendanceService.close(engineerId, "2026-08");
        authenticate(USER_ID, "要員");
        assertThrows(BusinessException.class,
                () -> attendanceService.withdrawMyMonth("2026-08", null));
        assertEquals("締め済", month().getStatus());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'ATTENDANCE_WITHDRAWN'",
                Integer.class));
    }

    @Test
    void 差戻し後は代行提出の表示が残らない() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        request.setWorkType("通常");
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");
        jdbcTemplate.update("UPDATE t_attendance_month SET proxy_submitted_by = 93001 WHERE id = ?",
                month().getId());

        authenticate(93001L, "管理者");
        // 提出済の間は代行提出者が見える。
        assertEquals(93001L, managementRow().getProxySubmittedBy());
        attendanceService.reject(engineerId, "2026-08");
        assertEquals("差戻し", month().getStatus());
        // 差戻し後は一覧DTOに出さない（履歴として列自体は残る）。
        org.junit.jupiter.api.Assertions.assertNull(managementRow().getProxySubmittedBy());
        assertEquals(93001L, month().getProxySubmittedBy());
    }

    @Test
    void 代行入力が無い月は本人画面と日次明細が開ける() {
        // PR #1785 再レビュー高1: 代行入力行が1件も無いと氏名Mapが空のままで、
        // 本人入力行（proxy_input_by=null）の氏名解決で落ちていた。
        attendanceService.saveMyDay(dayRequest());

        var mine = attendanceService.mine("2026-08");
        assertEquals(1, mine.getMonths().size());
        assertEquals(1, mine.getMonths().get(0).getDays().size());
        assertNull(mine.getMonths().get(0).getDays().get(0).getProxyInputBy());
        assertNull(mine.getMonths().get(0).getDays().get(0).getProxyInputByName());
        assertFalse(mine.getMonths().get(0).isProxyInputByCurrentUser());

        authenticate(93001L, "管理者");
        var days = attendanceService.managementDays(engineerId, "2026-08");
        assertEquals(1, days.size());
        assertNull(days.get(0).getProxyInputBy());
        assertNull(days.get(0).getProxyInputByName());
        assertFalse(managementRow().isProxyInputByCurrentUser());
    }

    @Test
    void 本人が保存し直すと代行入力が消えて代行者が承認できる() {
        // PR #1785 再レビュー低1: proxy_input_by が残ると表示も自己承認禁止も残る。
        attendanceService.saveMyDay(dayRequest());
        jdbcTemplate.update("UPDATE t_employee_attendance SET proxy_input_by = 93001 "
                + "WHERE engineer_id = ? AND work_date = '2026-08-03'", engineerId);
        assertEquals(93001L, jdbcTemplate.queryForObject(
                "SELECT proxy_input_by FROM t_employee_attendance "
                        + "WHERE engineer_id = ? AND work_date = '2026-08-03'",
                Long.class, engineerId));

        AttendanceDayRequest corrected = dayRequest();
        corrected.setClockOut(LocalTime.of(19, 0));
        attendanceService.saveMyDay(corrected);

        assertNull(jdbcTemplate.queryForObject(
                "SELECT proxy_input_by FROM t_employee_attendance "
                        + "WHERE engineer_id = ? AND work_date = '2026-08-03'",
                Long.class, engineerId));
        assertNull(attendanceService.mine("2026-08").getMonths().get(0)
                .getDays().get(0).getProxyInputBy());

        // 代行入力が消えたので、その代行者は月の承認もできる。
        attendanceService.submitMyMonth("2026-08");
        authenticate(93001L, "管理者");
        assertFalse(managementRow().isProxyInputByCurrentUser());
        attendanceService.approve(engineerId, "2026-08");
        assertEquals("承認済", month().getStatus());
    }

    @Test
    void 日次代行入力者には一覧で自己承認不可が伝わる() {
        // PR #1785 再レビュー低2: 承認ボタン非表示の判定材料を一覧DTOで渡す。
        attendanceService.saveMyDay(dayRequest());
        jdbcTemplate.update("UPDATE t_employee_attendance SET proxy_input_by = 93001 "
                + "WHERE engineer_id = ? AND work_date = '2026-08-03'", engineerId);
        attendanceService.submitMyMonth("2026-08");

        authenticate(93001L, "管理者");
        assertTrue(managementRow().isProxyInputByCurrentUser());
        // サーバー側の自己承認禁止は従来どおり。
        BusinessException denied = assertThrows(BusinessException.class,
                () -> attendanceService.approve(engineerId, "2026-08"));
        assertEquals(403, denied.getCode());

        authenticate(93002L, "管理者");
        assertFalse(managementRow().isProxyInputByCurrentUser());
    }

    private AttendanceDayRequest dayRequest() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        AttendanceBreakRequest breakRequest = new AttendanceBreakRequest();
        breakRequest.setStartTime(LocalTime.of(12, 0));
        breakRequest.setEndTime(LocalTime.of(13, 0));
        request.setBreaks(List.of(breakRequest));
        request.setWorkType("通常");
        return request;
    }

    private com.ses.dto.attendance.AttendanceMonthDto managementRow() {
        return attendanceService.management("2026-08", 1L, 100L).getMonths().stream()
                .filter(row -> row.getEngineerId() == engineerId)
                .findFirst().orElseThrow();
    }

    @Test
    void 他人の提出は取り下げられない() {
        AttendanceDayRequest request = new AttendanceDayRequest();
        request.setWorkDate(LocalDate.of(2026, 8, 3));
        request.setClockIn(LocalTime.of(9, 0));
        request.setClockOut(LocalTime.of(18, 0));
        request.setWorkType("通常");
        attendanceService.saveMyDay(request);
        attendanceService.submitMyMonth("2026-08");

        // 別の要員としてログインしても、対象は自分の月次だけなので他人の提出には触れない。
        long otherUserId = 92002L;
        String otherName = "T070-other-" + System.nanoTime();
        insertScopedUser(otherUserId, "attendance-other", organizationId);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status, organization_id) "
                        + "VALUES ('default', 1, ?, '正社員', 'Bench', ?)", otherName, organizationId);
        long otherEngineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, otherName);
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getSysUserId, otherUserId)
                .or()
                .eq(EngineerAccountLink::getEngineerId, otherEngineerId));
        EngineerAccountLink otherLink = new EngineerAccountLink();
        otherLink.setTenantId("default");
        otherLink.setEngineerId(otherEngineerId);
        otherLink.setSysUserId(otherUserId);
        engineerAccountLinkMapper.insert(otherLink);

        authenticate(otherUserId, "要員");
        BusinessException denied = assertThrows(BusinessException.class,
                () -> attendanceService.withdrawMyMonth("2026-08", null));
        assertEquals(404, denied.getCode());
        assertEquals("提出済", month().getStatus());
    }

    private AttendanceMonth month() {
        return attendanceMonthMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AttendanceMonth>()
                .eq(AttendanceMonth::getEngineerId, engineerId)
                .eq(AttendanceMonth::getWorkMonth, LocalDate.of(2026, 8, 1)));
    }

    private void authenticate(long userId, String role) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setTenantId("default");
        user.setUsername("attendance-" + userId);
        user.setRole(role);
        user.setStatus(1);
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)), "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities()));
    }

    private void insertScopedUser(long userId, String username, long scopedOrganizationId) {
        jdbcTemplate.update("INSERT INTO sys_user "
                        + "(id, tenant_id, username, password, real_name, role, status, deleted_flag) "
                        + "VALUES (?, 'default', ?, 'x', ?, '管理者', 1, 0)",
                userId, username + "-" + System.nanoTime(), username);
        jdbcTemplate.update("INSERT INTO t_user_organization "
                        + "(tenant_id, user_id, organization_id, primary_flag, valid_from, version, deleted_flag) "
                        + "VALUES ('default', ?, ?, 1, '2026-01-01', 0, 0)",
                userId, scopedOrganizationId);
    }
}
