package com.ses.leave;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.LeaveLedger;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.service.NotificationService;
import com.ses.service.EngineerSalesService;
import com.ses.service.leave.LeaveApprovalAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T071の承認adapter直接test（L2）。最終承認時の状態CAS・残数CAS・月次反映・営業通知・取消戻しを固定する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LeaveApprovalAdapterTest {

    private static final long USER_ID = 92031L;

    @Autowired
    private LeaveApprovalAdapter adapter;

    @Autowired
    private LeaveRequestMapper leaveRequestMapper;

    @Autowired
    private LeaveLedgerMapper leaveLedgerMapper;

    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private EngineerSalesService engineerSalesService;

    @MockitoBean
    private NotificationService notificationService;

    private long engineerId;
    private long organizationId;
    private long calendarId;

    @BeforeEach
    void setUp() {
        String name = "T071adapter-" + System.nanoTime();
        String code = "T071adapter-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70001, ?, ?, '部門', '2026-01-01', '有効')", code, name);
        organizationId = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                name, organizationId);
        engineerId = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
        jdbcTemplate.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, engineer_id, name, valid_from, status) "
                + "VALUES (70001, ?, ?, ?, '2026-01-01', '有効')", organizationId, engineerId, name);
        calendarId = jdbcTemplate.queryForObject("SELECT id FROM m_work_calendar WHERE engineer_id = ?", Long.class, engineerId);
        jdbcTemplate.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                + "VALUES (?, '2026-08-03', '通常', 480)", calendarId);
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(USER_ID), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_要員"))));
    }

    private void authenticateWithTenant(String tenantId) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken(
                String.valueOf(USER_ID), "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_要員")));
        token.setDetails(java.util.Map.of("tenant_id", tenantId));
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    private void closeCompanyMonth(String tenantId) {
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = ? AND work_month = '2026-08'",
                tenantId);
        jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                + "VALUES (?, '2026-08', ?, CURRENT_TIMESTAMP, 1)", tenantId, USER_ID);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 最終承認で承認済へ遷移し消化行と月次leaveMinutesと営業通知が行われる() {
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        when(engineerSalesService.findPrimarySalesUserId(engineerId)).thenReturn(93001L);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));

        assertEquals("承認済", leaveRequestMapper.selectById(leave.getId()).getStatus());
        List<LeaveLedger> consumes = leaveLedgerMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LeaveLedger>()
                        .eq(LeaveLedger::getLeaveRequestId, leave.getId()));
        assertEquals(1, consumes.size());
        assertEquals("CONSUME", consumes.get(0).getLedgerType());
        assertEquals(480, consumes.get(0).getAmountMinutes());

        AttendanceMonth month = attendanceMonthMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AttendanceMonth>()
                        .eq(AttendanceMonth::getEngineerId, engineerId)
                        .eq(AttendanceMonth::getWorkMonth, LocalDate.of(2026, 8, 1)));
        assertTrue(month != null, "月次行が作成されるはず");
        assertEquals(480, month.getLeaveMinutes());

        verify(notificationService).publishToUser(org.mockito.ArgumentMatchers.eq(93001L),
                org.mockito.ArgumentMatchers.eq("LEAVE_APPROVED_SALES"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 客先報告不要な種別の承認では営業通知しない() {
        LeaveRequest leave = insertLeave("欠勤", "申請中", 480);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));

        verify(notificationService, never()).publishToUser(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.eq("LEAVE_APPROVED_SALES"), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 承認時点で残数が不足していれば承認を失敗させる() {
        insertGrant(240);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);

        assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("申請中", leaveRequestMapper.selectById(leave.getId()).getStatus());
    }

    @Test
    void 全社の月次締め済み月は承認も取消承認も拒否する() {
        // #741: 申請後に全社締めが済んだ月は、承認時に再判定して止める。
        // 他のテストが ensureRow で ('default','2026-08') の未締め行を残している場合があるため、
        // 先に消してから締め済み行を入れる（実行順に依存させない。テストtxのrollbackで元に戻る）。
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-08'");
        jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                + "VALUES ('default', '2026-08', ?, CURRENT_TIMESTAMP, 1)", USER_ID);

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        assertEquals("申請中", leaveRequestMapper.selectById(leave.getId()).getStatus());

        LeaveRequest approved = insertLeave("有給", "承認済", 480);
        BusinessException cancelError = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(approved, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE, 0)));
        assertEquals("error.leave.closedMonth", cancelError.getMessageKey());
        assertEquals("承認済", leaveRequestMapper.selectById(approved.getId()).getStatus());
    }

    @Test
    void tenant未設定の要員でも認証tenantがあれば承認できる() {
        // #741 review: 要員行tenantがNULL（legacy行）でも、認証tenantへ
        // fallbackして全社締め判定ができれば承認を通す（全403にしない）。
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        jdbcTemplate.update("UPDATE t_engineer SET tenant_id = NULL WHERE id = ?", engineerId);
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-08'");
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        authenticateWithTenant("default");

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));

        assertEquals("承認済", leaveRequestMapper.selectById(leave.getId()).getStatus());
    }

    @Test
    void tenant未設定の要員は認証tenantの締め済み月で承認を拒否する() {
        // #741 review: fallback先（認証tenant）の締め済み月は正しく検出する。
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        jdbcTemplate.update("UPDATE t_engineer SET tenant_id = NULL WHERE id = ?", engineerId);
        closeCompanyMonth("default");
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        authenticateWithTenant("default");

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        assertEquals("申請中", leaveRequestMapper.selectById(leave.getId()).getStatus());
    }

    @Test
    void 要員tenantが非空なら認証tenantと不一致でも要員tenantで判定する() {
        // #741 review: 跨tenantへ広げない。要員行tenant（default）が締め済みなら、
        // 認証tenantが別でも要員行を正として拒否する。
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        closeCompanyMonth("default");
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        authenticateWithTenant("other-tenant");

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        assertEquals("申請中", leaveRequestMapper.selectById(leave.getId()).getStatus());
    }

    @Test
    void 取消承認で取消済へ遷移し消化行と月次leaveMinutesを戻す() {
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "承認済", 480);
        LeaveLedger consume = LeaveLedger.builder()
                .engineerId(engineerId)
                .leaveType("有給")
                .ledgerType("CONSUME")
                .amountMinutes(480)
                .entryDate(LocalDate.of(2026, 8, 3))
                .leaveRequestId(leave.getId())
                .source("system")
                .version(0)
                .build();
        leaveLedgerMapper.insert(consume);
        jdbcTemplate.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, work_month, leave_minutes, status, version) "
                + "VALUES (?, 70001, ?, '2026-08-01', 480, '入力中', 0)", engineerId, organizationId);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE, 0));

        assertEquals("取消済", leaveRequestMapper.selectById(leave.getId()).getStatus());
        assertEquals(0, leaveLedgerMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LeaveLedger>()
                        .eq(LeaveLedger::getLeaveRequestId, leave.getId())).size());
        AttendanceMonth month = attendanceMonthMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AttendanceMonth>()
                        .eq(AttendanceMonth::getEngineerId, engineerId)
                        .eq(AttendanceMonth::getWorkMonth, LocalDate.of(2026, 8, 1)));
        assertEquals(0, month.getLeaveMinutes());
    }

    /** ENT-UI-B P2-1: 承認の後に休日の設定で所定時間が無くなっても、取消は承認した時の分数を戻す（残りが月に残らない）。 */
    @Test
    void 承認の後に日が休日に変わっても取消は承認した時の分数を戻す() {
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));
        assertEquals(480, leaveMinutes("2026-08-01"));
        jdbcTemplate.update("UPDATE m_work_calendar_day SET day_type = '所定休日', scheduled_minutes = NULL WHERE calendar_id = ?",
                calendarId);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE, 1));

        assertEquals("取消済", leaveRequestMapper.selectById(leave.getId()).getStatus());
        assertEquals(0, leaveMinutes("2026-08-01"));
    }

    /** ENT-UI-B P2-1: 承認の後に所定時間が増えても、取消は承認した時の分数だけを戻す（以前は負になるため 409 で取り消せなかった）。 */
    @Test
    void 承認の後に所定時間が増えても取消できる() {
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));
        jdbcTemplate.update("UPDATE m_work_calendar_day SET scheduled_minutes = 600 WHERE calendar_id = ?", calendarId);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE, 1));

        assertEquals(0, leaveMinutes("2026-08-01"));
    }

    /** ENT-UI-B P2-1: 承認の後に休日の表が無効になっても取り消せる（以前は表が見つからず 400 で取り消せなかった）。 */
    @Test
    void 承認の後に休日の表が無効になっても月をまたぐ休暇を取り消せる() {
        insertGrant(960);
        jdbcTemplate.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                + "VALUES (?, '2026-08-31', '通常', 450), (?, '2026-09-01', '通常', 30)", calendarId, calendarId);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        jdbcTemplate.update("UPDATE t_leave_request SET start_date = '2026-08-31', end_date = '2026-09-01' WHERE id = ?",
                leave.getId());
        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));
        assertEquals(450, leaveMinutes("2026-08-01"));
        assertEquals(30, leaveMinutes("2026-09-01"));
        jdbcTemplate.update("UPDATE m_work_calendar SET status = '無効' WHERE id = ?", calendarId);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.CANCEL_REQUEST_TYPE, 1));

        assertEquals(0, leaveMinutes("2026-08-01"));
        assertEquals(0, leaveMinutes("2026-09-01"));
    }

    @Test
    void version不一致の承認は競合として拒否する() {
        LeaveRequest leave = insertLeave("有給", "申請中", 480);

        assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 99)));
    }

    @Test
    void 半休の承認は有給残数から一度だけ消化する() {
        // #1133: 半休240分は有給付与から引き、消化行も有給名義で1行だけ作る。
        insertGrant(4320);
        LeaveRequest leave = insertLeave("半休", "申請中", 240);

        adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0));

        List<LeaveLedger> consumes = leaveLedgerMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<LeaveLedger>()
                        .eq(LeaveLedger::getLeaveRequestId, leave.getId()));
        assertEquals(1, consumes.size());
        assertEquals("有給", consumes.get(0).getLeaveType());
        assertEquals(240, consumes.get(0).getAmountMinutes());
    }

    @Test
    void 申請後に出勤記録や勤怠承認が入った休暇は承認できない() {
        // #1134: 承認済の月のleave_minutesを後から変えない。
        insertGrant(960);
        LeaveRequest leave = insertLeave("有給", "申請中", 480);
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, "
                        + "work_date, clock_in, clock_out, regular_minutes) VALUES (?, 70001, ?, '2026-08-03', "
                        + "'09:00', '21:00', 660)", engineerId, organizationId);
        BusinessException e = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("error.leave.attendanceRecordExists", e.getMessageKey());
        assertEquals("申請中", leaveRequestMapper.selectById(leave.getId()).getStatus());

        jdbcTemplate.update("DELETE FROM t_employee_attendance WHERE engineer_id = ?", engineerId);
        jdbcTemplate.update("INSERT INTO t_attendance_month (engineer_id, legal_entity_id, organization_id, "
                        + "work_month, status, leave_minutes) VALUES (?, 70001, ?, '2026-08-01', '承認済', 480)",
                engineerId, organizationId);
        BusinessException monthError = assertThrows(BusinessException.class,
                () -> adapter.applyApproved(approvalRequest(leave, LeaveApprovalAdapter.REQUEST_TYPE, 0)));
        assertEquals("error.leave.attendanceMonthApproved", monthError.getMessageKey());
        assertEquals(480, leaveMinutes("2026-08-01"));
    }

    private LeaveRequest insertLeave(String type, String status, int minutes) {
        LeaveRequest leave = LeaveRequest.builder()
                .engineerId(engineerId)
                .legalEntityId(70001L)
                .organizationId(organizationId)
                .leaveType(type)
                .startDate(LocalDate.of(2026, 8, 3))
                .endDate(LocalDate.of(2026, 8, 3))
                .startTime(type.equals("時間休") ? LocalTime.of(10, 0) : null)
                .endTime(type.equals("時間休") ? LocalTime.of(12, 0) : null)
                .requestedMinutes(minutes)
                .status(status)
                .version(0)
                .createdBy(USER_ID)
                .build();
        leaveRequestMapper.insert(leave);
        return leave;
    }

    private int leaveMinutes(String workMonth) {
        Integer minutes = jdbcTemplate.queryForObject("SELECT leave_minutes FROM t_attendance_month WHERE engineer_id = ? "
                + "AND work_month = ?", Integer.class, engineerId, LocalDate.parse(workMonth));
        return minutes == null ? 0 : minutes;
    }

    private void insertGrant(int minutes) {
        jdbcTemplate.update("INSERT INTO t_leave_ledger "
                + "(engineer_id, legal_entity_id, leave_type, ledger_type, amount_minutes, entry_date, source, version) "
                + "VALUES (?, 70001, '有給', 'GRANT', ?, '2026-04-01', 'manual', 0)", engineerId, minutes);
    }

    private ApprovalRequest approvalRequest(LeaveRequest leave, String requestType, long targetVersion) {
        ApprovalRequest request = new ApprovalRequest();
        request.setRequestType(requestType);
        request.setTargetId(leave.getId());
        request.setTargetVersion(targetVersion);
        return request;
    }
}
