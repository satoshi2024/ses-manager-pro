package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.LoginUser;
import com.ses.entity.Project;
import com.ses.entity.SysUser;
import com.ses.service.ProjectService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 案件APIのテスト（P8 Task9）: 一覧・登録・バリデーションエラー・tenant境界。
 */
@WebMvcTest(ProjectApiController.class)
@org.springframework.context.annotation.Import(com.ses.service.security.ProjectAccessService.class)
class ProjectApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @MockitoBean
    private ProjectService projectService;

    @MockitoBean
    private com.ses.mapper.ProjectMapper projectMapper;

    @MockitoBean
    private com.ses.mapper.ProjectSkillMapper projectSkillMapper;

    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;
    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;

    @BeforeEach
    void allowFullOrganizationScope() {
        AccountingTenantContextHolder.setTenantId("default");
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of(1L));
        when(tenantOwnershipResolver.resolveProjectIds("default")).thenReturn(Set.of(10L));
        when(tenantOwnershipResolver.selectCustomer("default", 1L)).thenReturn(new com.ses.entity.Customer());
        when(tenantOwnershipResolver.selectProject(eq("default"), eq(10L))).thenAnswer(inv -> {
            Project p = new Project();
            p.setId(10L);
            p.setCustomerId(1L);
            p.setProjectName("自tenant案件");
            return p;
        });
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void page_一覧は200() throws Exception {
        when(projectMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(new Page<>());
        mockMvc.perform(get("/api/projects").with(tenantAuthentication("管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void page_スキル一括取得でNPlus1を回避する() throws Exception {
        com.ses.dto.project.ProjectListDto dto = new com.ses.dto.project.ProjectListDto();
        dto.setId(10L);
        dto.setProjectName("一括スキル取得案件");
        Page<com.ses.dto.project.ProjectListDto> pageResult = new Page<>(1, 10, 1);
        pageResult.setRecords(List.of(dto));
        when(projectMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(pageResult);

        com.ses.dto.project.ProjectSkillDetailDto skill = new com.ses.dto.project.ProjectSkillDetailDto();
        skill.setProjectId(10L);
        skill.setSkillId(1L);
        skill.setSkillName("Java");
        skill.setIsMust(1);
        when(projectSkillMapper.selectDetailsByProjectIdsForTenant(eq(List.of(10L)), eq("default")))
                .thenReturn(List.of(skill));

        mockMvc.perform(get("/api/projects").with(tenantAuthentication("管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].skills[0].skillName").value("Java"));
        verify(projectSkillMapper).selectDetailsByProjectIdsForTenant(eq(List.of(10L)), eq("default"));
    }

    @Test
    void save_正常は200() throws Exception {
        Project p = new Project();
        p.setProjectName("金融システム開発");
        p.setCustomerId(1L);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(p)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void save_案件名空は400() throws Exception {
        Map<String, Object> body = Map.of("customerId", 1);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void save_終了日が開始日より前は400() throws Exception {
        Project p = new Project();
        p.setProjectName("案件");
        p.setCustomerId(1L);
        p.setStartDate(LocalDate.of(2026, 8, 1));
        p.setEndDate(LocalDate.of(2026, 7, 1));
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(p)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    // #279: 単価の負数・募集人数0は項目別メッセージ付き400で保存しない
    @Test
    void save_単価下限が負数は400で項目別メッセージ() throws Exception {
        Map<String, Object> body = Map.of("projectName", "案件", "customerId", 1,
                "unitPriceMin", -100, "unitPriceMax", 500000, "requiredCount", 2);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("単価下限は0以上で入力してください")));
        verify(projectService, never()).saveProjectWithSkills(any());
    }

    @Test
    void save_募集人数0と単価上限負数は両方の項目別メッセージ() throws Exception {
        Map<String, Object> body = Map.of("projectName", "案件", "customerId", 1,
                "unitPriceMax", -1, "requiredCount", 0);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("募集人数は1名以上で入力してください")))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("単価上限は0以上で入力してください")));
        verify(projectService, never()).saveProjectWithSkills(any());
    }

    @Test
    void update_募集人数0は400で更新しない() throws Exception {
        Map<String, Object> body = Map.of("id", 10, "projectName", "案件", "customerId", 1,
                "requiredCount", 0);
        mockMvc.perform(put("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("募集人数は1名以上で入力してください")));
        verify(projectService, never()).updateProjectWithSkills(any());
    }

    // #523: 案件名201文字は500でなく項目別メッセージ付き400で保存しない
    @Test
    void save_案件名201文字は500でなく400() throws Exception {
        Map<String, Object> body = Map.of("projectName", "あ".repeat(201), "customerId", 1);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("案件名は200文字以内で入力してください")));
        verify(projectService, never()).saveProjectWithSkills(any());
    }

    @Test
    void update_案件名201文字は400で更新しない() throws Exception {
        Map<String, Object> body = Map.of("id", 10, "projectName", "a".repeat(201), "customerId", 1);
        mockMvc.perform(put("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("案件名は200文字以内で入力してください")));
        verify(projectService, never()).updateProjectWithSkills(any());
    }

    @Test
    void save_単価11桁は500でなく400() throws Exception {
        Map<String, Object> body = Map.of("projectName", "案件", "customerId", 1,
                "unitPriceMin", 99999999999L);
        mockMvc.perform(post("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("単価下限は10桁以内の整数で入力してください")));
    }

    @Test
    void fullAccessでも他tenant案件のGETは404() throws Exception {
        when(tenantOwnershipResolver.selectProject("default", 99L)).thenReturn(null);

        mockMvc.perform(get("/api/projects/99").with(tenantAuthentication("管理者")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        verify(projectService, never()).getById(99L);
    }

    @Test
    void fullAccessでも他tenant案件のPUTは404() throws Exception {
        when(tenantOwnershipResolver.selectProject("default", 99L)).thenReturn(null);
        Project body = new Project();
        body.setId(99L);
        body.setProjectName("侵入");
        body.setCustomerId(1L);

        mockMvc.perform(put("/api/projects").with(tenantAuthentication("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        verify(projectService, never()).updateProjectWithSkills(any());
    }

    @Test
    void fullAccessでも他tenant案件のDELETEは404() throws Exception {
        when(tenantOwnershipResolver.selectProject("default", 99L)).thenReturn(null);

        mockMvc.perform(delete("/api/projects/99").with(tenantAuthentication("管理者")).with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        verify(projectService, never()).removeById(99L);
    }

    // #1505: 案件は社内で共有する。一覧は契約・提案の有無で絞らず、詳細も同じ範囲で開ける
    @Test
    void マネージャーは範囲外の案件も一覧と詳細で見られるが操作はできない() throws Exception {
        restrictToOtherProjects();
        com.ses.dto.project.ProjectListDto row = new com.ses.dto.project.ProjectListDto();
        row.setId(10L);
        row.setCustomerId(1L);
        row.setCreatedBy(2L);
        Page<com.ses.dto.project.ProjectListDto> result = new Page<>(1, 10, 1);
        result.setRecords(List.of(row));
        when(projectMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(result);

        mockMvc.perform(get("/api/projects").with(tenantAuthentication("マネージャー")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].id").value(10))
                .andExpect(jsonPath("$.data.records[0].operable").value(false))
                .andExpect(jsonPath("$.data.records[0].customerViewable").value(false));
        verify(projectMapper).selectPageWithNames(any(), any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.isNull(), eq("default"));

        mockMvc.perform(get("/api/projects/10").with(tenantAuthentication("マネージャー")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operable").value(false))
                .andExpect(jsonPath("$.data.customerViewable").value(false));

        mockMvc.perform(put("/api/projects").with(tenantAuthentication("マネージャー")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(updateBody(1L)))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/projects/10").with(tenantAuthentication("マネージャー")).with(csrf()))
                .andExpect(status().isNotFound());
        verify(projectService, never()).updateProjectWithSkills(any());
        verify(projectService, never()).removeById(any());
    }

    @Test
    void 登録者本人は範囲外になった案件も編集と削除ができるが範囲外の顧客へは付け替えられない() throws Exception {
        restrictToOtherProjects();
        Project own = new Project();
        own.setId(10L);
        own.setCustomerId(1L);
        own.setCreatedBy(1L);
        when(tenantOwnershipResolver.selectProject("default", 10L)).thenReturn(own);
        when(tenantOwnershipResolver.selectCustomer("default", 2L)).thenReturn(new com.ses.entity.Customer());
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(404, "error.scope.notFound"))
                .when(dataScopeService).assertAllowedCustomer(any());
        when(projectService.updateProjectWithSkills(any())).thenReturn(true);
        when(projectService.removeById(10L)).thenReturn(true);

        mockMvc.perform(get("/api/projects/10").with(tenantAuthentication("マネージャー")))
                .andExpect(jsonPath("$.data.operable").value(true));
        mockMvc.perform(put("/api/projects").with(tenantAuthentication("マネージャー")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(updateBody(2L)))
                .andExpect(status().isNotFound());
        verify(projectService, never()).updateProjectWithSkills(any());
        mockMvc.perform(put("/api/projects").with(tenantAuthentication("マネージャー")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(updateBody(1L)))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/projects/10").with(tenantAuthentication("マネージャー")).with(csrf()))
                .andExpect(status().isOk());
    }

    @Test
    void 担当データだけの営業は一覧も詳細も担当と自分が登録した案件に限る() throws Exception {
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedProjectIds()).thenReturn(Set.of(30L));
        when(projectMapper.selectIdsCreatedByForTenant(1L, "default")).thenReturn(Set.of(31L));
        when(projectMapper.selectPageWithNames(any(), any(), any(), any(), any(), any(), anyString()))
                .thenReturn(new Page<>());
        Project own = new Project();
        own.setId(31L);
        when(tenantOwnershipResolver.selectProject("default", 31L)).thenReturn(own);

        mockMvc.perform(get("/api/projects").with(tenantAuthentication("営業"))).andExpect(status().isOk());
        verify(projectMapper).selectPageWithNames(any(), any(), any(), any(), any(),
                eq(Set.of(30L, 31L)), eq("default"));
        mockMvc.perform(get("/api/projects/10").with(tenantAuthentication("営業"))).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/projects/31").with(tenantAuthentication("営業"))).andExpect(status().isOk());
    }

    /** 案件10・顧客1が範囲に入らない部門責任者。 */
    private void restrictToOtherProjects() {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedProjectIds(any())).thenReturn(Set.of(20L));
        when(organizationScopeService.allowedCustomerIds(any())).thenReturn(Set.of(2L));
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedProjectIds()).thenReturn(Set.of(20L));
        when(dataScopeService.allowedCustomerIds()).thenReturn(Set.of(2L));
    }

    private String updateBody(Long customerId) throws Exception {
        return objectMapper.writeValueAsString(Map.of("id", 10, "projectName", "案件",
                "customerId", customerId, "version", 0));
    }

    private RequestPostProcessor tenantAuthentication(String role) {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("project-admin");
        user.setPassword("password");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
    // #281: 詳細は顧客名・要求スキルを含む（一覧と同じ項目）
    @Test
    void getById_顧客名と要求スキルを返す() throws Exception {
        com.ses.entity.Customer customer = new com.ses.entity.Customer();
        customer.setId(1L);
        customer.setCompanyName("架空テスト顧客株式会社");
        when(tenantOwnershipResolver.selectCustomer("default", 1L)).thenReturn(customer);
        com.ses.dto.project.ProjectSkillDetailDto skill = new com.ses.dto.project.ProjectSkillDetailDto();
        skill.setProjectId(10L);
        skill.setSkillId(5L);
        skill.setSkillName("C#");
        skill.setIsMust(1);
        when(projectSkillMapper.selectDetailsByProjectIdsForTenant(eq(List.of(10L)), eq("default")))
                .thenReturn(List.of(skill));

        mockMvc.perform(get("/api/projects/10").with(tenantAuthentication("管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customerName").value("架空テスト顧客株式会社"))
                .andExpect(jsonPath("$.data.skills[0].skillName").value("C#"))
                .andExpect(jsonPath("$.data.skills[0].isMust").value(1));
    }

}
