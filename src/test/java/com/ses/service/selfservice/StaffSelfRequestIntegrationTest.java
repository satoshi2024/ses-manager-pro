package com.ses.service.selfservice;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerService;
import com.ses.service.MenuCacheService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.LeaveService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 営業・HR・マネージャー本人の休暇・経費申請（#1757）。
 * 行の用意は別transactionのため、このtestはtransactionに入れず、自分の行だけを片付ける。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class StaffSelfRequestIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StaffEmployeeRecordService staffRecords;
    @Autowired private LeaveService leaveService;
    @Autowired private ApprovalEngineService approvalEngineService;
    @Autowired private EngineerAccountLinkService linkService;
    @Autowired private EngineerService engineerService;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private MenuCacheService menuCacheService;
    @Autowired private com.ses.service.SystemConfigService systemConfigService;

    private final String tag = "staff1757-" + System.nanoTime();
    private long organizationId;
    private long salesId;
    private long managerId;
    private long adminId;
    private long routeId;

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 71757, ?, ?, '部門', '2026-01-01', '有効')", tag, tag);
        organizationId = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, tag);
        salesId = user("sales", "営業", true);
        managerId = user("manager", "マネージャー", true);
        adminId = user("admin", "管理者", false);
        for (String role : List.of("営業", "HR", "マネージャー")) {
            jdbc.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, m.id FROM m_menu m "
                    + "WHERE m.menu_key IN ('myLeave', 'myExpenses') AND NOT EXISTS "
                    + "(SELECT 1 FROM t_role_menu x WHERE x.role = ? AND x.menu_id = m.id)", role, role);
        }
        menuCacheService.invalidate();
        useInternalBalance();
    }

    /** 残数の正を社内の台帳にする（ほかの試験が設定を消していても、実行の順で結果が変わらないよう cache も落とす）。 */
    private void useInternalBalance() {
        if (jdbc.update("UPDATE m_system_config SET config_value = 'internal' WHERE config_key = 'leave.balance.source'") == 0) {
            jdbc.update("INSERT INTO m_system_config (config_key, config_value, description) "
                    + "VALUES ('leave.balance.source', 'internal', 'test')");
        }
        Object target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(systemConfigService);
        ((Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(target, "cache")).clear();
        org.springframework.test.util.ReflectionTestUtils.setField(target, "loaded", false);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
        List<Long> users = List.of(salesId, managerId, adminId);
        jdbc.update("DELETE FROM m_work_calendar_day WHERE calendar_id IN (SELECT id FROM m_work_calendar WHERE name = ?)", tag);
        jdbc.update("DELETE FROM m_work_calendar WHERE name = ?", tag);
        List<Long> engineers = jdbc.queryForList("SELECT id FROM t_engineer WHERE full_name LIKE ?", Long.class, tag + "%");
        for (Long id : engineers) {
            jdbc.update("DELETE FROM t_approval_action WHERE request_id IN (SELECT id FROM t_approval_request "
                    + "WHERE target_type = 'LEAVE_REQUEST' AND target_id IN (SELECT id FROM t_leave_request WHERE engineer_id = ?))", id);
            jdbc.update("DELETE FROM t_approval_request WHERE target_type = 'LEAVE_REQUEST' "
                    + "AND target_id IN (SELECT id FROM t_leave_request WHERE engineer_id = ?)", id);
            jdbc.update("DELETE FROM t_leave_ledger WHERE engineer_id = ?", id);
            jdbc.update("DELETE FROM t_leave_request WHERE engineer_id = ?", id);
            jdbc.update("DELETE FROM t_expense_request WHERE engineer_id = ?", id);
            jdbc.update("DELETE FROM t_engineer_account_link WHERE engineer_id = ?", id);
            jdbc.update("DELETE FROM t_engineer_account_link_history WHERE engineer_id = ?", id);
            jdbc.update("DELETE FROM t_engineer WHERE id = ?", id);
        }
        if (routeId > 0) {
            jdbc.update("DELETE FROM m_approval_route_step WHERE route_id = ?", routeId);
            jdbc.update("DELETE FROM m_approval_route WHERE id = ?", routeId);
        }
        for (Long id : users) {
            jdbc.update("DELETE FROM t_notification WHERE recipient_user_id = ?", id);
            jdbc.update("DELETE FROM t_user_organization WHERE user_id = ?", id);
            jdbc.update("DELETE FROM sys_user WHERE id = ?", id);
        }
        jdbc.update("DELETE FROM m_organization_unit WHERE id = ?", organizationId);
    }

    @Test
    void 画面を開くと本人の行が1件だけでき_経費は本人の分だけ見える() throws Exception {
        for (int i = 0; i < 2; i++) {
            mockMvc.perform(get("/my/leave").with(authentication(principal(salesId, "営業")))).andExpect(status().isOk());
        }
        mockMvc.perform(get("/my/expenses").with(authentication(principal(managerId, "マネージャー"))))
                .andExpect(status().isOk());
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, legal_entity_id, organization_id FROM t_engineer WHERE full_name = ?", tag + "-sales");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("STATUS", "社内").containsEntry("LEGAL_ENTITY_ID", 71757L)
                .containsEntry("ORGANIZATION_ID", null);

        mockMvc.perform(post("/api/my/expenses").with(authentication(principal(salesId, "営業"))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expenseDate\":\"2026-12-01\",\"category\":\"交通費\",\"amount\":1200}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/api/my/expenses").with(authentication(principal(salesId, "営業"))))
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/my/expenses").with(authentication(principal(managerId, "マネージャー"))))
                .andExpect(jsonPath("$.data.total").value(0));
        // ほかの本人画面は要員だけのまま
        for (String path : List.of("/my/attendance", "/my/payroll", "/api/my/attendance?month=2026-12")) {
            mockMvc.perform(get(path).with(authentication(principal(salesId, "営業")))).andExpect(status().isForbidden());
        }
        // 管理者本人の申請は開かない
        mockMvc.perform(get("/my/leave").with(authentication(principal(adminId, "管理者")))).andExpect(status().isForbidden());
    }

    @Test
    void 主所属が無い利用者には案内だけを出し行を作らない() throws Exception {
        jdbc.update("DELETE FROM t_user_organization WHERE user_id = ?", salesId);
        mockMvc.perform(get("/my/leave").with(authentication(principal(salesId, "営業"))))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("leaveApplyForm"))));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_engineer WHERE full_name LIKE ?", Integer.class, tag + "%"))
                .isZero();
    }

    @Test
    void 休暇は本人では承認できず_ほかの人の承認で確定し_勤怠の月は作らない() {
        authenticate(salesId, "営業");
        assertThat(staffRecords.ensureForCurrentUser()).isTrue();
        Long engineerId = linkService.findEngineerIdByUserId(salesId);
        route(salesId, managerId);
        jdbc.update("INSERT INTO m_work_calendar (legal_entity_id, organization_id, name, valid_from, status) "
                + "VALUES (71757, ?, ?, '2026-01-01', '有効')", organizationId, tag);
        jdbc.update("INSERT INTO m_work_calendar_day (calendar_id, calendar_date, day_type, scheduled_minutes) "
                + "SELECT id, '2026-12-01', '通常', 480 FROM m_work_calendar WHERE name = ?", tag);

        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType("欠勤");
        request.setStartDate(LocalDate.of(2026, 12, 1));
        request.setEndDate(LocalDate.of(2026, 12, 1));
        var result = leaveService.apply(request);

        assertThatThrownBy(() -> approvalEngineService.approve(result.approvalRequestId(), salesId, "自分で"))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(403));

        authenticate(managerId, "マネージャー");
        approvalEngineService.approve(result.approvalRequestId(), managerId, "承認します");
        assertThat(jdbc.queryForObject("SELECT status FROM t_leave_request WHERE id = ?", String.class, result.leaveId()))
                .isEqualTo("承認済");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_attendance_month WHERE engineer_id = ?", Integer.class, engineerId))
                .isZero();
        assertThat(jdbc.queryForList("SELECT link_url FROM t_notification WHERE recipient_user_id = ?", String.class, salesId))
                .isNotEmpty().allMatch(url -> url.startsWith("/my/leave"));
    }

    @Test
    void 社内の行は要員の一覧と稼働率の母集団に出ず_要員として変えられず_役割変更で外れる() {
        authenticate(salesId, "営業");
        staffRecords.ensureForCurrentUser();
        Long engineerId = linkService.findEngineerIdByUserId(salesId);
        assertThat(engineerMapper.selectPageForTenant(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 1000),
                "default", null, tag, null, null, null, null, null, true).getRecords()).isEmpty();
        assertThat(engineerMapper.selectPopulationForTenant("default", null, engineerId, null, null, true)).isEmpty();
        assertThat(engineerMapper.selectCreatedAtOnly("default")).noneMatch(row -> engineerId.equals(row.getId()));
        assertThat(engineerMapper.selectInternalStaffForTenant("default")).extracting(Engineer::getId).contains(engineerId);

        Engineer changed = new Engineer();
        changed.setId(engineerId);
        changed.setVersion(0);
        changed.setStatus("Bench");
        assertThatThrownBy(() -> engineerService.updateWithStatusGuard(changed))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.engineer.internalRecord"));

        linkService.releaseInternalRecord(salesId, LocalDate.of(2026, 12, 31));
        assertThat(linkService.findEngineerIdByUserId(salesId)).isNull();
        assertThat(engineerMapper.selectInternalStaffForTenant("default")).extracting(Engineer::getId).doesNotContain(engineerId);
    }

    private long user(String suffix, String role, boolean affiliated) {
        String username = tag + "-" + suffix;
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) "
                + "VALUES ('default', ?, 'x', ?, ?, 1)", username, username, role);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        if (affiliated) {
            jdbc.update("INSERT INTO t_user_organization (tenant_id, user_id, organization_id, primary_flag, valid_from) "
                    + "VALUES ('default', ?, ?, 1, '2026-01-01')", id, organizationId);
        }
        return id;
    }

    private void route(long... approvers) {
        // 本人を候補に入れても、経路の解決で外れる
        jdbc.update("INSERT INTO m_approval_route (tenant_id, request_type, organization_id, version_no, valid_from, active_flag) "
                + "VALUES ('default', 'leave.request', ?, 1, '2026-01-01', 1)", organizationId);
        routeId = jdbc.queryForObject("SELECT MAX(id) FROM m_approval_route WHERE organization_id = ?", Long.class, organizationId);
        jdbc.update("INSERT INTO m_approval_route_step (route_id, step_no, parallel_group, approver_type, approver_value) "
                + "VALUES (?, 1, 1, 'USER', ?)", routeId, String.valueOf(approvers[approvers.length - 1]));
    }

    private Authentication principal(long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId("default");
        user.setUsername(tag + "-" + id);
        user.setPassword("x");
        user.setRole(role);
        user.setStatus(1);
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private void authenticate(long id, String role) {
        SecurityContextHolder.getContext().setAuthentication(principal(id, role));
        AccountingTenantContextHolder.setTenantId("default");
    }
}
