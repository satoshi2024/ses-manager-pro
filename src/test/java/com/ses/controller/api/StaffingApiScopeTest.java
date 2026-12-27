package com.ses.controller.api;

import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T077 A1: staffing APIのscope適用（DataScopeが拒否した場合は404へ変換）を検証する。
 * DataScopeServiceをmockして「scope外」を再現する（config依存にしない決定的なtest）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class StaffingApiScopeTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private javax.sql.DataSource dataSource;

    @MockitoBean
    private AuthorizationService authorizationService;

    @MockitoBean
    private MenuCacheService menuCacheService;

    @MockitoBean
    private DataScopeService dataScopeService;

    @BeforeEach
    void setUp() {
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(menuCacheService.getAllMenus()).thenReturn(List.of(
                Menu.builder().menuKey("engineer").pathPrefix("/engineer").apiPrefix("/api/engineers").build(),
                Menu.builder().menuKey("project").pathPrefix("/project").apiPrefix("/api/projects").build()));
        when(menuCacheService.getMenuKeysByRole("営業")).thenReturn(List.of("engineer", "project"));
        when(menuCacheService.getMenuKeysByRole("マネージャー")).thenReturn(List.of("engineer", "project"));
    }

    /** #1505: 案件は社内で共有するので開けるが、範囲外の要員は期間だけにし、変更の操作は許さない。 */
    @Test
    @WithMockUser(roles = "マネージャー")
    void DataScope外の案件ボードは開けるが範囲外の要員を特定できる値を返さない() throws Exception {
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO m_customer (company_name, tenant_id) VALUES ('board-cust', 'default')");
        long customerId = jdbc.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = 'board-cust'", Long.class);
        jdbc.update("INSERT INTO t_project (project_name, customer_id, status) VALUES ('board-prj', ?, '募集中')", customerId);
        long projectId = jdbc.queryForObject("SELECT id FROM t_project WHERE project_name = 'board-prj'", Long.class);
        jdbc.update("INSERT INTO t_project_position (project_id, position_no, role_name, required_count, "
                + "allocation_percent, status, version) VALUES (?, 'P1', 'Java', 2, 100, '募集中', 0)", projectId);
        long positionId = jdbc.queryForObject(
                "SELECT id FROM t_project_position WHERE project_id = ?", Long.class, projectId);
        jdbc.update("INSERT INTO t_engineer (id, full_name, employment_type, status) VALUES (915051, '範囲内 太郎', '正社員', '稼動中')");
        jdbc.update("INSERT INTO t_engineer (id, full_name, employment_type, status) VALUES (915052, '範囲外 花子', '正社員', '稼動中')");
        for (long engineerId : new long[] {915051L, 915052L}) {
            jdbc.update("INSERT INTO t_allocation_plan (id, engineer_id, position_id, allocation_type, start_date, "
                    + "end_date, allocation_percent, status, source_contract_id, exception_reason, version) "
                    + "VALUES (?, ?, ?, '案件', '2026-09-01', '2026-09-30', 100, '確定', ?, '例外理由', 0)",
                    engineerId + 1000, engineerId, positionId, engineerId + 2000);
        }
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedProjectIds()).thenReturn(java.util.Set.of());
        when(dataScopeService.allowedEngineerIds()).thenReturn(java.util.Set.of(915051L));

        String body = mockMvc.perform(get("/api/projects/" + projectId + "/board"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operable").value(false))
                .andExpect(jsonPath("$.data.allocatable").value(false))
                .andExpect(jsonPath("$.data.columns[0].filledCount").value(2))
                .andExpect(jsonPath("$.data.columns[0].allocations.length()").value(2))
                .andExpect(jsonPath("$.data.columns[0].allocations[?(@.outOfScope == true)].startDate")
                        .value("2026-09-01"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        org.assertj.core.api.Assertions.assertThat(body).contains("範囲内 太郎", "915051")
                .doesNotContain("範囲外 花子", "915052", "916052", "917052");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/projects/" + projectId + "/positions/" + positionId)
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(roles = "営業")
    void DataScope外の要員タイムラインは404へ変換される() throws Exception {
        doThrow(com.ses.common.exception.BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedEngineer(anyLong());
        mockMvc.perform(get("/api/engineers/123/allocations"))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(roles = "営業")
    void DataScope外の案件positionへの配置は404へ変換される() throws Exception {
        // positionの案件がDataScope外なら配置保存を拒否する（S12-R1-P1-06）
        org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO m_customer (company_name) VALUES ('scope-pos-cust')");
        long customerId = jdbc.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = 'scope-pos-cust'", Long.class);
        jdbc.update("INSERT INTO t_project (project_name, customer_id, status) VALUES ('scope-pos-prj', ?, '募集中')", customerId);
        long projectId = jdbc.queryForObject(
                "SELECT id FROM t_project WHERE project_name = 'scope-pos-prj'", Long.class);
        jdbc.update("INSERT INTO t_project_position "
                + "(project_id, position_no, role_name, required_count, allocation_percent, status, version) "
                + "VALUES (?, 'P1', 'Javaエンジニア', 1, 100, '募集中', 0)", projectId);
        long positionId = jdbc.queryForObject(
                "SELECT id FROM t_project_position WHERE project_id = ?", Long.class, projectId);

        doThrow(com.ses.common.exception.BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedProject(anyLong());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/engineers/123/allocations")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"allocationType\":\"案件\",\"positionId\":" + positionId
                                + ",\"startDate\":\"2026-09-01\",\"endDate\":\"2026-09-30\",\"allocationPercent\":100}"))
                .andExpect(status().isNotFound());
    }
}
