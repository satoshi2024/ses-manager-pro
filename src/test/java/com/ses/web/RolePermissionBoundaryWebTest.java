package com.ses.web;

import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.service.DashboardService;
import com.ses.service.SalesPerformanceService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** #1770・#1776・#1777: 営業・HR・マネージャーの境界を、画面・API・集計の実際の入口で確かめる。 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class RolePermissionBoundaryWebTest {

    private static final List<String> MENUS = List.of("dashboard", "engineer", "customer", "project", "proposal",
            "contract", "email", "organization", "interview", "ai-matching", "sales-performance");
    private static final long SELF = 97701L;
    private static final long OTHER = 97702L;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SalesPerformanceService salesPerformanceService;
    @Autowired private DashboardService dashboardService;
    @Autowired private com.ses.service.security.DataScopeService dataScopeService;
    @Autowired private com.ses.controller.api.ExportApiController exportApiController;
    @Autowired private com.ses.service.SystemConfigService systemConfigService;
    @MockitoBean private com.ses.service.RoleMenuService roleMenuService;

    @BeforeEach
    void setUp() {
        when(roleMenuService.getAllMenuKeys()).thenReturn(MENUS);
        when(roleMenuService.getMenuKeysByRole(anyString())).thenReturn(MENUS);
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void HRの画面には顧客案件提案契約の書き込みボタンが出ない() throws Exception {
        assertDenied("/customer/list", "HR", "customer.create,customer.update,customer.delete");
        assertFalse(page("/customer/list", "HR").contains("id=\"btn-new-customer\""));
        assertFalse(page("/project/list", "HR").contains("id=\"project-new-button\""));
        assertFalse(page("/proposal/kanban", "HR").contains("onclick=\"openNewProposalModal()\""));
        assertFalse(page("/contract/list", "HR").contains("onclick=\"openNewContract()\""));
        assertFalse(page("/contract/renewal-calendar", "HR").contains("id=\"renewalDetailBtnContinue\""));
        // ヘッダーの「新規作成」は要員だけになる
        String header = page("/customer/list", "HR");
        assertFalse(header.contains("/customer/list?action=new") || header.contains("/contract/list?action=new"));

        assertTrue(page("/customer/list", "営業").contains("id=\"btn-new-customer\""));
        assertTrue(page("/customer/list", "マネージャー").contains("id=\"btn-new-customer\""));
        assertTrue(page("/project/list", "営業").contains("id=\"project-new-button\""));
    }

    @Test
    void 営業の画面には要員の削除とメールテンプレートの変更が出ない() throws Exception {
        assertDenied("/engineer/list", "営業", "engineer.delete");
        assertDenied("/email/template/list", "営業", "email.create,email.update,email.delete");
        assertFalse(page("/email/template/list", "営業").contains("onclick=\"showTemplateModal()\""));
        assertTrue(page("/email/template/list", "HR").contains("onclick=\"showTemplateModal()\""));
        assertFalse(page("/engineer/list", "マネージャー").contains("data-denied-actions"), "マネージャーは変わらない");
    }

    @Test
    void APIは画面と同じ境界で403になる() throws Exception {
        for (String uri : List.of("/api/customers", "/api/projects", "/api/proposals", "/api/contracts",
                "/api/customers/1/activities", "/api/proposals/1/send-mail", "/api/contracts/1/price-revisions",
                "/api/batch-operations/projects/preview", "/api/batch-operations/projects/apply")) {
            assertEquals(403, call(HttpMethod.POST, uri, "HR"), "HR POST " + uri);
        }
        assertEquals(403, call(HttpMethod.PUT, "/api/contracts/1/renewal-decision", "HR"));
        assertEquals(403, call(HttpMethod.DELETE, "/api/customers/1", "HR"));
        assertEquals(403, call(HttpMethod.DELETE, "/api/engineers/1", "営業"));
        assertEquals(403, call(HttpMethod.POST, "/api/email-templates", "営業"));
        assertEquals(403, call(HttpMethod.PUT, "/api/email-templates/1", "営業"));
        assertEquals(403, call(HttpMethod.DELETE, "/api/email-templates/1", "営業"));

        // 残す仕事は止めない（対象が無い・入力不足の応答は境界とは別）
        assertNotEquals(403, call(HttpMethod.GET, "/api/customers?current=1&size=10", "HR"));
        assertNotEquals(403, call(HttpMethod.GET, "/api/email-templates", "営業"));
        assertNotEquals(403, call(HttpMethod.POST, "/api/batch-operations/engineers/preview", "HR"));
        assertNotEquals(403, call(HttpMethod.POST, "/api/batch-operations/projects/preview", "営業"));
    }

    @Test
    void 最上位の組織を作れない人だけフォームに案内が出る() throws Exception {
        assertTrue(page("/organization/list", "管理者").contains("data-root-creatable=\"true\""));
        String manager = page("/organization/list", "マネージャー");
        assertTrue(manager.contains("id=\"organizationParentHelp\""));
        assertTrue(manager.contains("data-root-creatable="));
    }

    @Test
    void 営業の集計は本人の担当分だけになる() {
        insertUser(SELF, "sales-self");
        insertUser(OTHER, "sales-other");
        jdbc.update("INSERT INTO m_customer (id, tenant_id, company_name, deleted_flag) VALUES (97711, 'default', '境界顧客', 0)");
        jdbc.update("INSERT INTO t_project (id, project_name, customer_id, status, deleted_flag) "
                + "VALUES (97712, '境界案件', 97711, '募集中', 0)");
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status, deleted_flag) "
                + "VALUES (97713, 'default', '境界要員', '正社員', '稼動中', 0)");
        insertContract(97801L, SELF, 700000);
        insertContract(97802L, OTHER, 900000);
        insertContract(97803L, null, 500000);

        signIn(SELF, "営業");
        assertTrue(dataScopeService.isSalesFigureScoped());
        assertFalse(dataScopeService.isScoped(), "一覧の範囲は変えない");
        var own = salesPerformanceService.calculateMonthlyPerformance(java.time.YearMonth.now().toString());
        assertEquals(List.of(SELF), own.stream().map(row -> row.getSalesUserId()).toList());
        assertEquals(0, new java.math.BigDecimal("700000").compareTo(own.get(0).getTotalSalesAmount()));
        var summary = dashboardService.getSummary(null);
        assertEquals("LIMITED", summary.getKpi().getScopeType());
        assertEquals(700000L, summary.getKpi().getRevenue());

        // 月次売上Excelも同じ範囲（他の営業・担当の無い契約を足さない）
        int fiscalYear = com.ses.common.util.FiscalYears.yearOf(java.time.YearMonth.now(),
                com.ses.common.util.FiscalYears.startMonth(systemConfigService));
        @SuppressWarnings("unchecked")
        var rows = (List<com.ses.dto.export.MonthlyRevenueDto>) org.springframework.test.util.ReflectionTestUtils
                .invokeMethod(exportApiController, "buildMonthlyRevenueRows", fiscalYear);
        assertTrue(rows.stream().allMatch(row -> row.getSales() == 0L || row.getSales() == 700000L), rows.toString());
        assertTrue(rows.stream().anyMatch(row -> row.getSales() == 700000L), rows.toString());

        signIn(SELF, "マネージャー");
        assertFalse(dataScopeService.isSalesFigureScoped(), "営業以外は変わらない");

        signIn(SELF, "管理者");
        assertTrue(dashboardService.getSummary(null).getKpi().getRevenue() >= 2100000L);
    }

    private void assertDenied(String uri, String role, String actions) throws Exception {
        assertTrue(page(uri, role).contains("data-denied-actions=\"" + actions + "\""), role + " " + uri);
    }

    private String page(String uri, String role) throws Exception {
        var response = mockMvc.perform(get(uri).with(authentication(principal(SELF, role)))).andReturn().getResponse();
        assertEquals(200, response.getStatus(), role + " " + uri);
        return response.getContentAsString();
    }

    private int call(HttpMethod method, String uri, String role) throws Exception {
        return mockMvc.perform(request(method, uri).with(authentication(principal(SELF, role))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn().getResponse().getStatus();
    }

    private static UsernamePasswordAuthenticationToken principal(long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("boundary-" + id);
        user.setPassword("x");
        user.setRole(role);
        user.setStatus(1);
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }

    private static void signIn(long id, String role) {
        SecurityContextHolder.getContext().setAuthentication(principal(id, role));
    }

    private void insertUser(long id, String name) {
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES (?, ?, 'x', ?, '営業', 1, 0)", id, name, name);
    }

    private void insertContract(long id, Long salesUserId, int price) {
        jdbc.update("INSERT INTO t_contract (id, tenant_id, contract_no, engineer_id, project_id, customer_id, contract_type, "
                        + "start_date, end_date, selling_price, cost_price, status, sales_user_id, deleted_flag) "
                        + "VALUES (?, 'default', ?, 97713, 97712, 97711, '準委任', ?, ?, ?, 100000, '稼動中', ?, 0)",
                id, "C-" + id, java.time.LocalDate.now().minusMonths(2).withDayOfMonth(1),
                java.time.LocalDate.now().plusYears(1), price, salesUserId);
    }
}
