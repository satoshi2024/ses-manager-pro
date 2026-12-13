package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.entity.CostCenter;
import com.ses.entity.OrganizationUnit;
import com.ses.service.CostCenterService;
import com.ses.service.OrganizationService;
import com.ses.service.security.OrganizationLegalEntityGuard;
import com.ses.service.security.OrganizationScopeService;
import com.ses.mapper.UserOrganizationMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 組織APIの入力、CSRF、組織scope境界を検証する。 */
@WebMvcTest(OrganizationApiController.class)
class OrganizationApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OrganizationService organizationService;

    @MockitoBean
    private OrganizationScopeService organizationScopeService;

    @MockitoBean
    private CostCenterService costCenterService;

    @MockitoBean
    private UserOrganizationMapper userOrganizationMapper;

    @MockitoBean
    private OrganizationLegalEntityGuard organizationLegalEntityGuard;

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void create_blankCode_returns400() throws Exception {
        String body = "{" +
                "\"name\":\"営業本部\",\"type\":\"部門\",\"validFrom\":\"2026-01-01\"}";

        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void create_validOrganization_withCsrf_returns200() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(organizationService.save(any(OrganizationUnit.class))).thenAnswer(invocation -> true);
        String body = "{\"code\":\"D01\",\"name\":\"営業本部\",\"type\":\"部\",\"validFrom\":\"2026-01-01\"}";

        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(organizationService).save(any(OrganizationUnit.class));
    }

    /** #305: 組織名201文字・組織コード51文字は500ではなく入力エラー400になる。境界値は通る。 */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void create_tooLongNameOrCode_returns400() throws Exception {
        String longName = "{\"code\":\"QA1-ORG\",\"name\":\"" + "あ".repeat(201)
                + "\",\"type\":\"チーム\",\"validFrom\":\"2026-01-01\"}";
        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(longName))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        String longCode = "{\"code\":\"" + "A".repeat(51)
                + "\",\"name\":\"組織\",\"type\":\"チーム\",\"validFrom\":\"2026-01-01\"}";
        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(longCode))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(organizationService, never()).save(any(OrganizationUnit.class));

        // 境界値（コード50文字・名前200文字）は保存できる。
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(organizationService.save(any(OrganizationUnit.class))).thenAnswer(invocation -> true);
        String boundary = "{\"code\":\"" + "A".repeat(50) + "\",\"name\":\"" + "あ".repeat(200)
                + "\",\"type\":\"チーム\",\"validFrom\":\"2026-01-01\"}";
        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(boundary))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    /** #305 と同型: 原価部門名201文字・役職101文字も入力エラー400になる。 */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void createCostCenterAndAssignment_tooLong_returns400() throws Exception {
        String longCenter = "{\"code\":\"C01\",\"name\":\"" + "あ".repeat(201)
                + "\",\"organizationId\":1,\"validFrom\":\"2026-01-01\"}";
        mockMvc.perform(post("/api/organizations/cost-centers").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(longCenter))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        String longPosition = "{\"organizationId\":1,\"positionName\":\"" + "あ".repeat(101)
                + "\",\"validFrom\":\"2026-01-01\"}";
        mockMvc.perform(post("/api/organizations/1/assignments").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(longPosition))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    /**
     * 親なしのルート組織は誰のscopeにも属さない。scope制限を受けるロールに作らせると、
     * 作成者本人にも一覧に出ない孤立組織が無制限に増える。
     */
    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void create_rootOrganization_byScopedRole_isRejected() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        String body = "{\"code\":\"D99\",\"name\":\"勝手な本部\",\"type\":\"部\",\"validFrom\":\"2026-01-01\"}";

        mockMvc.perform(post("/api/organizations").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(organizationService, never()).save(any(OrganizationUnit.class));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void create_withoutCsrf_returns403() throws Exception {
        mockMvc.perform(post("/api/organizations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"D01\",\"name\":\"営業本部\",\"type\":\"部門\",\"validFrom\":\"2026-01-01\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void list_usesScopeServiceQueryBoundary() throws Exception {
        when(organizationScopeService.listVisibleOrganizations(any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/organizations").param("asOf", "2026-07-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        // 既定は従来どおり有効のみ（#304）。
        verify(organizationScopeService).listVisibleOrganizations(null, LocalDate.of(2026, 7, 1), false);

        mockMvc.perform(get("/api/organizations").param("includeInactive", "true"))
                .andExpect(status().isOk());
        verify(organizationScopeService).listVisibleOrganizations(null, null, true);
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void status_usesProtectedServiceWithRequiredVersion() throws Exception {
        when(organizationService.updateStatus(10L, "無効", 3)).thenReturn(true);

        mockMvc.perform(put("/api/organizations/10/status")
                        .with(csrf()).param("status", "無効").param("version", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(organizationService).updateStatus(10L, "無効", 3);
        verify(organizationService, never()).updateById(any(OrganizationUnit.class));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void status_withoutVersion_returns400() throws Exception {
        mockMvc.perform(put("/api/organizations/10/status")
                        .with(csrf()).param("status", "無効"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(organizationService, never()).updateStatus(any(), any(), any());
    }
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void updateCostCenter_withoutVersion_returns400() throws Exception {
        CostCenter existing = CostCenter.builder().organizationId(11L)
                .legalEntityId(1L).code("CC-7").name("原価部門").validFrom(LocalDate.of(2026, 1, 1))
                .status("有効").version(2).build();
        existing.setId(7L);
        when(costCenterService.getById(7L)).thenReturn(existing);
        String body = "{\"legalEntityId\":1,\"code\":\"CC-7\",\"name\":\"原価部門\","
                + "\"organizationId\":11,\"validFrom\":\"2026-01-01\"}";

        mockMvc.perform(put("/api/organizations/cost-centers/7").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(costCenterService, never()).updateById(any(CostCenter.class));
    }

    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void deleteCostCenter_outsideScope_isRejectedBeforeService() throws Exception {
        CostCenter existing = CostCenter.builder().organizationId(99L)
                .legalEntityId(1L).code("CC-8").name("原価部門").validFrom(LocalDate.of(2026, 1, 1))
                .status("有効").version(0).build();
        existing.setId(8L);
        when(costCenterService.getById(8L)).thenReturn(existing);
        doThrow(BusinessException.of("error.organization.scope.notAllowed"))
                .when(organizationScopeService).assertAllowedOrganization(99L);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/organizations/cost-centers/8").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(costCenterService, never()).removeById(any());
    }

    /**
     * 親が無効化されると通常scope（有効な組織のみ）から外れる。現在値と同一の親を
     * 保持したままの更新は親scope検査を免除し、親を変更する場合だけ検査する。
     */
    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void update_unchangedInactiveParent_skipsParentScopeCheck() throws Exception {
        OrganizationUnit existing = OrganizationUnit.builder()
                .code("CHILD").name("子組織").type("課").parentId(99L)
                .validFrom(LocalDate.of(2026, 1, 1)).status("有効").version(3).build();
        existing.setId(10L);
        when(organizationService.getById(10L)).thenReturn(existing);
        doThrow(BusinessException.of(404, "error.organization.scope.notFound"))
                .when(organizationScopeService).assertAllowedOrganization(99L);
        doThrow(BusinessException.of(404, "error.organization.scope.notFound"))
                .when(organizationScopeService).assertAllowedOrganization(100L);

        String keepParent = "{\"code\":\"CHILD\",\"name\":\"子組織（改名）\",\"type\":\"課\","
                + "\"parentId\":99,\"validFrom\":\"2026-01-01\",\"status\":\"有効\",\"version\":3}";
        mockMvc.perform(put("/api/organizations/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(keepParent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(organizationScopeService, never()).assertAllowedOrganization(99L);
        verify(organizationService).updateOrganization(any(OrganizationUnit.class), eq(3));

        // 親を変更する場合は従来どおりscope検査で拒否される。
        String changeParent = "{\"code\":\"CHILD\",\"name\":\"子組織\",\"type\":\"課\","
                + "\"parentId\":100,\"validFrom\":\"2026-01-01\",\"status\":\"有効\",\"version\":3}";
        mockMvc.perform(put("/api/organizations/10").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(changeParent))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        verify(organizationScopeService).assertAllowedOrganization(100L);
    }

    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void get_outsideScope_returns400() throws Exception {
        doThrow(BusinessException.of("error.organization.scope.notAllowed"))
                .when(organizationScopeService).assertAllowedOrganizationIncludingInactive(99L);

        mockMvc.perform(get("/api/organizations/99"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }
}
