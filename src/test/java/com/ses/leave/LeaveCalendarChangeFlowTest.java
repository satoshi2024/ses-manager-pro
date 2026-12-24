package com.ses.leave;

import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.calendar.WorkCalendarDayInput;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.leave.LeaveApplicationResult;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.service.LeaveService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.attendance.WorkCalendarAdminService;
import com.ses.service.impl.SystemConfigServiceImpl;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * ENT-UI-C P2-1・P3-1: 申請中・承認済みの休暇がある間に休日の設定が変わった時の手順を、実際の承認 engine と休日の設定の操作で固定する。
 *
 * <ul>
 *   <li>申請中: 申請した時間と変わった後の表の時間が違えば承認できない（消化と月の分が食い違わない）。却下し、新しく申請すると通る。
 *       差し戻して再提出しても時間は変わらないため、通らない（画面の案内が「差し戻す」と書いてはいけない理由）。</li>
 *   <li>承認済み: 取り消し、新しく申請すると、残数の消化と月の分が変わった後の表で一致する。</li>
 *   <li>表が変わらない間の半休・時間休・差戻し後の再提出は止めない。時間休は休日の表を使わないため、表が変わっても止めない。</li>
 *   <li>休日の設定の確認の「申請中」は、却下・取下げの休暇を数えない（どちらも休暇の行の状態は申請中のまま）。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class LeaveCalendarChangeFlowTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 8, 3);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = MONDAY.plusDays(2);

    @Autowired
    private LeaveService leaveService;
    @Autowired
    private ApprovalEngineService approvalEngineService;
    @Autowired
    private WorkCalendarAdminService workCalendarService;
    @Autowired
    private ApprovalRouteMapper approvalRouteMapper;
    @Autowired
    private ApprovalRouteStepMapper approvalRouteStepMapper;
    @Autowired
    private SystemConfigServiceImpl systemConfigService;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;

    private long engineerId;
    private long applicantId;
    private long approverId;
    private long calendarId;

    @BeforeEach
    void setUp() {
        useInternalBalance();
        String code = "ENTUIC-" + System.nanoTime();
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70001, ?, ?, '部門', '2026-01-01', '有効')", code, code);
        Long organizationId = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbc.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', ?, '正社員', 'Bench', ?)", code, organizationId);
        engineerId = jdbc.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, code);
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, engineer_id, name, valid_from, valid_to, "
                + "status, version) VALUES (70001, ?, ?, ?, '2026-01-01', '2026-12-31', '有効', 0)", organizationId, engineerId, code);
        calendarId = jdbc.queryForObject("SELECT id FROM m_work_calendar WHERE engineer_id = ?", Long.class, engineerId);
        for (LocalDate date : List.of(MONDAY, TUESDAY, WEDNESDAY)) {
            jdbc.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                    + "VALUES (?, ?, '通常', 480)", calendarId, date);
        }
        jdbc.update("INSERT INTO t_leave_ledger (engineer_id, legal_entity_id, leave_type, ledger_type, amount_minutes, "
                + "entry_date, source, version) VALUES (?, 70001, '有給', 'GRANT', 4800, '2026-04-01', 'manual', 0), "
                + "(?, 70001, '半休', 'GRANT', 4800, '2026-04-01', 'manual', 0), "
                + "(?, 70001, '時間休', 'GRANT', 4800, '2026-04-01', 'manual', 0)", engineerId, engineerId, engineerId);
        approverId = user("leave-approver");
        applicantId = user("leave-applicant");
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) VALUES ('default', ?, ?)",
                engineerId, applicantId);
        route("leave.request");
        route("leave.cancel");
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 申請中に休日が変わった休暇は承認できず却下して新しく申請すると残数と月の分が一致する() {
        LeaveApplicationResult first = apply("有給", MONDAY, WEDNESDAY);
        assertThat(requestedMinutes(first)).isEqualTo(1440);
        changeToHoliday(TUESDAY, 1, 0);

        BusinessException refused = refusedApproval(first);

        assertThat(refused.getCode()).isEqualTo(409);
        assertThat(refused.getMessageKey()).isEqualTo("error.leave.minutesChanged");
        assertThat(leaveStatus(first)).isEqualTo("申請中");
        assertThat(approvalStatus(first)).as("承認待ちのままなので却下できる").isEqualTo("in_review");
        assertThat(consumed("有給")).isZero();
        assertThat(monthMinutes()).isZero();

        reject(first);
        LeaveApplicationResult second = apply("有給", MONDAY, WEDNESDAY);
        assertThat(requestedMinutes(second)).isEqualTo(960);
        approve(second);

        assertThat(leaveStatus(second)).isEqualTo("承認済");
        assertThat(consumed("有給")).isEqualTo(960);
        assertThat(monthMinutes()).isEqualTo(960);
    }

    @Test
    void 差し戻して再提出しても申請した時間は変わらず承認できないため却下して申請し直す() {
        LeaveApplicationResult first = apply("有給", MONDAY, WEDNESDAY);
        changeToHoliday(TUESDAY, 1, 0);
        sendBack(first);
        as(applicantId, "要員");
        assertThat(refused(() -> apply("有給", MONDAY, WEDNESDAY)).getMessageKey())
                .as("差戻しの間は同じ日を新しく申請できない").isEqualTo("error.leave.overlap");
        resubmit(first);
        assertThat(requestedMinutes(first)).isEqualTo(1440);

        assertThat(refusedApproval(first).getMessageKey()).isEqualTo("error.leave.minutesChanged");
        reject(first);
        LeaveApplicationResult second = apply("有給", MONDAY, WEDNESDAY);
        approve(second);

        assertThat(consumed("有給")).isEqualTo(960);
        assertThat(monthMinutes()).isEqualTo(960);
    }

    @Test
    void 休日が変わらない間の半休と時間休と差戻し後の再提出は承認できる() {
        // #1133: 半休・時間休は独立残数を持たず、有給残数から引かれる（消化の台帳も有給名義）。
        // 種別ごとの合計では見えないため、承認のたびに有給の累計で各分の消化を固定する。
        LeaveApplicationResult half = apply("半休", MONDAY, MONDAY);
        approve(half);
        assertThat(consumed("有給")).as("半休240分が有給残数から引かれる").isEqualTo(240);
        assertThat(consumed("半休")).as("半休名義の消化は作らない").isZero();
        LeaveApplicationResult hourly = applyHours(TUESDAY, LocalTime.of(10, 0), LocalTime.of(12, 30));
        approve(hourly);
        assertThat(consumed("有給")).as("時間休150分も有給残数から引かれる").isEqualTo(240 + 150);
        assertThat(consumed("時間休")).as("時間休名義の消化は作らない").isZero();
        LeaveApplicationResult full = apply("有給", WEDNESDAY, WEDNESDAY);
        sendBack(full);
        resubmit(full);
        approve(full);

        assertThat(consumed("有給")).isEqualTo(240 + 150 + 480);
        assertThat(monthMinutes()).isEqualTo(240 + 150 + 480);
    }

    @Test
    void 時間休は休日の表を使わないため表が変わっても承認できる() {
        LeaveApplicationResult hourly = applyHours(TUESDAY, LocalTime.of(10, 0), LocalTime.of(12, 0));
        changeToHoliday(TUESDAY, 1, 0);

        approve(hourly);

        // #1133: 時間休120分は有給残数から引かれ、時間休名義の消化は作らない。
        assertThat(consumed("有給")).isEqualTo(120);
        assertThat(consumed("時間休")).isZero();
        assertThat(monthMinutes()).isEqualTo(120);
    }

    @Test
    void 半休も表の所定時間が変われば承認できない() {
        LeaveApplicationResult half = apply("半休", MONDAY, MONDAY);
        jdbc.update("UPDATE m_work_calendar_day SET scheduled_minutes = 420 WHERE calendar_id = ?", calendarId);

        assertThat(refusedApproval(half).getMessageKey()).isEqualTo("error.leave.minutesChanged");
    }

    @Test
    void 承認済みの休暇は取り消して新しく申請すると変わった後の休日で一致する() {
        LeaveApplicationResult first = apply("有給", MONDAY, WEDNESDAY);
        approve(first);
        assertThat(monthMinutes()).isEqualTo(1440);
        changeToHoliday(TUESDAY, 0, 1);
        assertThat(consumed("有給")).as("変えただけでは変わらない").isEqualTo(1440);

        as(applicantId, "要員");
        leaveService.cancel(first.leaveId(), "休日が変わったため");
        as(approverId, "管理者");
        approvalEngineService.approve(jdbc.queryForObject("SELECT MAX(id) FROM t_approval_request "
                + "WHERE request_type = 'leave.cancel' AND target_id = ?", Long.class, first.leaveId()), approverId, "取消");
        assertThat(monthMinutes()).isZero();
        LeaveApplicationResult second = apply("有給", MONDAY, WEDNESDAY);
        approve(second);

        assertThat(consumed("有給")).isEqualTo(960);
        assertThat(monthMinutes()).isEqualTo(960);
    }

    /** P3-1: 却下・取下げは engine が承認の行だけを変え、休暇の行は申請中のままにする。確認の件数には数えない。 */
    @Test
    void 確認の申請中の件数は却下と取下げを数えず差戻しを数える() {
        LeaveApplicationResult rejected = apply("有給", TUESDAY, TUESDAY);
        reject(rejected);
        LeaveApplicationResult withdrawn = apply("有給", TUESDAY, TUESDAY);
        as(applicantId, "要員");
        approvalEngineService.withdraw(withdrawn.approvalRequestId(), applicantId, null);
        assertThat(leaveStatus(rejected)).isEqualTo("申請中");
        assertThat(leaveStatus(withdrawn)).isEqualTo("申請中");

        as(1L, "管理者");
        WorkCalendarSaveResult saved = days(TUESDAY, "所定休日", null, 0, null);
        assertThat(saved.isSaved()).as("却下と取下げだけなら確認を求めない").isTrue();
        assertThat(saved.getPendingLeaves()).isZero();
        assertThat(days(TUESDAY, "通常", 480, 1, null).isSaved()).isTrue();

        LeaveApplicationResult returned = apply("有給", TUESDAY, TUESDAY);
        sendBack(returned);
        as(1L, "管理者");
        WorkCalendarSaveResult asked = days(TUESDAY, "所定休日", null, 2, null);
        assertThat(asked.isSaved()).isFalse();
        assertThat(asked.getPendingLeaves()).isEqualTo(1);
        assertThat(asked.getApprovedLeaves()).isZero();
    }

    /** #734: 却下・差戻しの理由が本人画面のDTOと本人向け通知（myLeave）に出る。 */
    @Test
    void 却下と差戻しの理由が本人画面と通知に出る() {
        LeaveApplicationResult rejected = apply("有給", TUESDAY, TUESDAY);
        reject(rejected);
        as(applicantId, "要員");
        var rejectedRow = leaveService.mine().stream()
                .filter(dto -> dto.getId().equals(rejected.leaveId())).findFirst().orElseThrow();
        assertThat(rejectedRow.getApprovalStatus()).isEqualTo("rejected");
        assertThat(rejectedRow.getApprovalComment()).isEqualTo("休日が変わったため");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'LEAVE_REJECTED' "
                        + "AND recipient_user_id = ? AND menu_key = 'myLeave' AND message LIKE ?",
                Integer.class, applicantId, "%休日が変わったため%")).isEqualTo(1);

        LeaveApplicationResult returned = apply("有給", WEDNESDAY, WEDNESDAY);
        sendBack(returned);
        as(applicantId, "要員");
        var returnedRow = leaveService.mine().stream()
                .filter(dto -> dto.getId().equals(returned.leaveId())).findFirst().orElseThrow();
        assertThat(returnedRow.getApprovalStatus()).isEqualTo("returned");
        assertThat(returnedRow.getApprovalComment()).isEqualTo("差戻し");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'LEAVE_RETURNED' "
                        + "AND recipient_user_id = ? AND menu_key = 'myLeave'",
                Integer.class, applicantId)).isEqualTo(1);
    }

    private LeaveApplicationResult apply(String type, LocalDate from, LocalDate to) {
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType(type);
        request.setStartDate(from);
        request.setEndDate(to);
        as(applicantId, "要員");
        return leaveService.apply(request);
    }

    private LeaveApplicationResult applyHours(LocalDate date, LocalTime from, LocalTime to) {
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType("時間休");
        request.setStartDate(date);
        request.setEndDate(date);
        request.setStartTime(from);
        request.setEndTime(to);
        as(applicantId, "要員");
        return leaveService.apply(request);
    }

    private void approve(LeaveApplicationResult leave) {
        as(approverId, "管理者");
        approvalEngineService.approve(leave.approvalRequestId(), approverId, "承認");
    }

    private BusinessException refusedApproval(LeaveApplicationResult leave) {
        return refused(() -> approve(leave));
    }

    /** 業務の拒否は transaction ごと戻る。試験の transaction を壊さないよう savepoint の中で呼ぶ。 */
    private BusinessException refused(Runnable operation) {
        TransactionTemplate nested = new TransactionTemplate(transactionManager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        BusinessException refused = catchThrowableOfType(
                () -> nested.executeWithoutResult(status -> operation.run()), BusinessException.class);
        assertThat(refused).as("拒まれる").isNotNull();
        return refused;
    }

    private void reject(LeaveApplicationResult leave) {
        as(approverId, "管理者");
        approvalEngineService.reject(leave.approvalRequestId(), approverId, "休日が変わったため");
        assertThat(approvalStatus(leave)).isEqualTo("rejected");
    }

    private void sendBack(LeaveApplicationResult leave) {
        as(approverId, "管理者");
        approvalEngineService.returnForRevision(leave.approvalRequestId(), approverId, "差戻し");
        assertThat(approvalStatus(leave)).isEqualTo("returned");
    }

    private void resubmit(LeaveApplicationResult leave) {
        as(applicantId, "要員");
        leaveService.resubmit(leave.leaveId());
        assertThat(approvalStatus(leave)).isEqualTo("in_review");
    }

    /** 休日の設定の画面と同じ操作で休日に変える（確認を求められ、件数が合い、確認すると書ける）。 */
    private void changeToHoliday(LocalDate date, long pending, long approved) {
        as(1L, "管理者");
        WorkCalendarSaveResult asked = days(date, "所定休日", null, 0, null);
        assertThat(asked.isSaved()).isFalse();
        assertThat(asked.getPendingLeaves()).isEqualTo(pending);
        assertThat(asked.getApprovedLeaves()).isEqualTo(approved);
        assertThat(days(date, "所定休日", null, 0, true).isSaved()).isTrue();
    }

    private WorkCalendarSaveResult days(LocalDate date, String type, Integer minutes, int version, Boolean confirmed) {
        return workCalendarService.saveDays(calendarId, new WorkCalendarDaysRequest(
                List.of(new WorkCalendarDayInput(date, type, minutes, null)), version, confirmed));
    }

    private void as(long userId, String role) {
        TenantTestSecurity.bindAs(userId, "entuic-" + userId, "default", role);
    }

    private int requestedMinutes(LeaveApplicationResult leave) {
        return number("SELECT requested_minutes FROM t_leave_request WHERE id = ?", leave.leaveId());
    }

    private String leaveStatus(LeaveApplicationResult leave) {
        return jdbc.queryForObject("SELECT status FROM t_leave_request WHERE id = ?", String.class, leave.leaveId());
    }

    private String approvalStatus(LeaveApplicationResult leave) {
        return jdbc.queryForObject("SELECT status FROM t_approval_request WHERE id = ?", String.class,
                leave.approvalRequestId());
    }

    private int consumed(String leaveType) {
        return number("SELECT COALESCE(SUM(amount_minutes), 0) FROM t_leave_ledger WHERE engineer_id = ? "
                + "AND ledger_type = 'CONSUME' AND deleted_flag = 0 AND leave_type = ?", engineerId, leaveType);
    }

    private int monthMinutes() {
        return number("SELECT COALESCE(SUM(leave_minutes), 0) FROM t_attendance_month WHERE engineer_id = ? "
                + "AND deleted_flag = 0", engineerId);
    }

    private int number(String sql, Object... args) {
        Map<String, Object> row = jdbc.queryForMap(sql, args);
        return ((Number) row.values().iterator().next()).intValue();
    }

    private long user(String name) {
        String username = name + "-" + System.nanoTime();
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', ?, 'x', ?, '管理者', 1, 0)", username, name);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        return id == null ? 0L : id;
    }

    private void route(String requestType) {
        ApprovalRoute route = ApprovalRoute.builder().tenantId(1L).requestType(requestType).organizationId(null)
                .minAmount(null).maxAmount(null).versionNo(1).validFrom(LocalDate.now().minusDays(1)).activeFlag(1).build();
        approvalRouteMapper.insert(route);
        approvalRouteStepMapper.insert(ApprovalRouteStep.builder().routeId(route.getId()).stepNo(1).parallelGroup(1)
                .approverType("USER").approverValue(String.valueOf(approverId)).build());
    }

    /** 残数の正を社内の台帳にする（共有 H2 と乱数順でも判定が変わらないよう、cache も落とす）。 */
    private void useInternalBalance() {
        if (jdbc.update("UPDATE m_system_config SET config_value = 'internal' WHERE config_key = 'leave.balance.source'") == 0) {
            jdbc.update("INSERT INTO m_system_config (config_key, config_value, description) "
                    + "VALUES ('leave.balance.source', 'internal', 'test')");
        }
        SystemConfigServiceImpl target = AopTestUtils.getUltimateTargetObject(systemConfigService);
        ((Map<?, ?>) ReflectionTestUtils.getField(target, "cache")).clear();
        ReflectionTestUtils.setField(target, "loaded", false);
    }
}
