package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ses.entity.Engineer;
import com.ses.dto.engineerfollowup.RetentionRiskDto;
import com.ses.service.EngineerService;
import com.ses.service.RetentionRiskService;
import com.ses.service.ProjectService;
import com.ses.service.csv.EngineerCsvService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CSV出力のkeysetページングと上限チェックを検証する。
 */
@WebMvcTest(CsvApiController.class)
class CsvApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EngineerService engineerService;

    @MockitoBean
    private ProjectService projectService;

    @MockitoBean
    private EngineerCsvService engineerCsvService;

    @MockitoBean
    private RetentionRiskService retentionRiskService;

    @MockitoBean
    private DataScopeService dataScopeService;

    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;

    @MockitoBean
    private com.ses.service.security.ProjectAccessService projectAccessService;

    @BeforeEach
    void initializeMybatisLambdaMetadata() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), Engineer.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                com.ses.entity.Project.class);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(projectAccessService.viewableProjectIds()).thenReturn(null);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    @WithMockUser
    void exportEngineersCsv_consumesThreeKeysetBatchesWithoutDuplicates() throws Exception {
        when(engineerService.count(any())).thenReturn(1201L);
        when(retentionRiskService.scoreBatchFor(any())).thenAnswer(invocation -> {
            List<Engineer> rows = invocation.getArgument(0);
            Map<Long, RetentionRiskDto> result = new HashMap<>();
            rows.forEach(engineer -> result.put(engineer.getId(),
                    RetentionRiskDto.builder().engineerId(engineer.getId()).highRisk(true).build()));
            return result;
        });
        AtomicInteger fetchCount = new AtomicInteger();
        List<Wrapper<Engineer>> batchWrappers = new ArrayList<>();
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any())).thenAnswer(invocation -> {
            batchWrappers.add(invocation.getArgument(0));
            int batch = fetchCount.incrementAndGet();
            int phaseBatch = ((batch - 1) % 3) + 1;
            int start = phaseBatch == 1 ? 1201 : phaseBatch == 2 ? 701 : 201;
            int size = phaseBatch == 3 ? 201 : 500;
            List<Engineer> rows = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                Engineer engineer = new Engineer();
                engineer.setId((long) (start - i));
                rows.add(engineer);
            }
            return rows;
        });

        List<Long> exportedIds = new ArrayList<>();
        doAnswer(invocation -> {
            List<Engineer> rows = invocation.getArgument(0);
            rows.forEach(engineer -> exportedIds.add(engineer.getId()));
            return null;
        }).when(engineerCsvService).writeCsvRows(any(), any(Writer.class));

        mockMvc.perform(get("/api/engineers/export-csv")
                        .param("fullName", "山田")
                        .param("status", "稼動中")
                        .param("employmentType", "正社員")
                        .param("salesUserId", "20")
                        .param("riskLevel", "high"))
                .andExpect(status().isOk());

        // riskLevel=highは候補上限を確認した後、判定走査と出力走査を各3バッチで行う。
        assertEquals(6, fetchCount.get());
        assertEquals(1201, exportedIds.size());
        assertEquals(1201L, exportedIds.get(0));
        assertEquals(1L, exportedIds.get(1200));
        assertEquals(1201, exportedIds.stream().distinct().count());
        for (Wrapper<Engineer> wrapper : batchWrappers) {
            String sql = wrapper.getSqlSegment();
            assertTrue(sql.contains("full_name"), sql);
            assertTrue(sql.contains("status"), sql);
            assertTrue(sql.contains("employment_type"), sql);
            assertTrue(sql.contains("sales_user_id"), sql);
        }
        // 2回目以降のkeyset条件は直前バッチの最終IDをバインドする。
        assertTrue(batchWrappers.get(1).getSqlSegment().contains("id <"));
        assertTrue(batchWrappers.get(2).getSqlSegment().contains("id <"));
        assertTrue(batchWrappers.get(4).getSqlSegment().contains("id <"));
        assertTrue(batchWrappers.get(5).getSqlSegment().contains("id <"));
        verify(engineerCsvService, times(3)).writeCsvRows(any(), any(Writer.class));
    }


    /** #270: CSV出力にもログインアカウント絞り込み（紐付け済/未紐付け）が反映される */
    @Test
    @WithMockUser
    void exportEngineersCsv_appliesAccountLinkedFilter() throws Exception {
        when(engineerService.count(any())).thenReturn(0L);
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any()))
                .thenReturn(List.of());
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            mockMvc.perform(get("/api/engineers/export-csv").param("accountLinked", "true"))
                    .andExpect(status().isOk());
            ArgumentCaptor<Wrapper<Engineer>> captor = ArgumentCaptor.captor();
            verify(engineerService).count(captor.capture());
            String sql = captor.getValue().getSqlSegment();
            assertTrue(sql.contains("EXISTS (SELECT 1 FROM t_engineer_account_link"), sql);
            assertTrue(((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) captor.getValue())
                    .getParamNameValuePairs().containsValue("default"));

            mockMvc.perform(get("/api/engineers/export-csv").param("accountLinked", "false"))
                    .andExpect(status().isOk());
            ArgumentCaptor<Wrapper<Engineer>> captor2 = ArgumentCaptor.captor();
            verify(engineerService, times(2)).count(captor2.capture());
            String sql2 = captor2.getAllValues().get(1).getSqlSegment();
            assertTrue(sql2.contains("NOT EXISTS (SELECT 1 FROM t_engineer_account_link"), sql2);
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }
    }

    @Test
    @WithMockUser
    void exportEngineersCsv_rejectsHighRiskCandidateSetBeforeScoring() throws Exception {
        when(engineerService.count(any())).thenReturn(100001L);

        mockMvc.perform(get("/api/engineers/export-csv").param("riskLevel", "high"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        org.mockito.Mockito.verifyNoInteractions(retentionRiskService);
    }

    @Test
    @WithMockUser
    void exportEngineersCsv_appliesDataScopeBeforeCounting() throws Exception {
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedEngineerIds()).thenReturn(Set.of(7L));
        when(dataScopeService.allowedEngineerIds(any(java.time.LocalDate.class))).thenReturn(Set.of(7L));
        when(engineerService.count(any())).thenReturn(0L);

        mockMvc.perform(get("/api/engineers/export-csv"))
                .andExpect(status().isOk());

        ArgumentCaptor<Wrapper<Engineer>> captor = ArgumentCaptor.captor();
        verify(engineerService).count(captor.capture());
        assertTrue(captor.getValue().getSqlSegment().contains("id IN"));
    }

    @Test
    @WithMockUser
    void exportEngineersCsv_rejectsRowsAboveConfiguredMaximum() throws Exception {
        when(engineerService.count(any())).thenReturn(50001L);

        mockMvc.perform(get("/api/engineers/export-csv"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser
    void exportEngineersCsv_allowsExactlyConfiguredMaximum() throws Exception {
        when(engineerService.count(any())).thenReturn(50000L);
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any())).thenReturn(List.of());

        mockMvc.perform(get("/api/engineers/export-csv"))
                .andExpect(status().isOk());

        verify(engineerCsvService).writeCsvHeader(any(Writer.class));
    }

    /** #1011: fullAccessでもtenant条件が付き、組織scopeも一覧と同じく効く。 */
    @Test
    @WithMockUser
    void exportEngineersCsv_appliesTenantAndOrganizationScope() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedEngineerIds(any(java.time.LocalDate.class)))
                .thenReturn(Set.of(7L, 8L));
        when(organizationScopeService.intersectWithDataScope(any(), any()))
                .thenAnswer(invocation -> {
                    java.util.Collection<Long> organizationIds = invocation.getArgument(0);
                    java.util.Collection<Long> dataIds = invocation.getArgument(1);
                    if (dataIds == null) return Set.copyOf(organizationIds);
                    java.util.Set<Long> result = new java.util.HashSet<>(organizationIds);
                    result.retainAll(dataIds);
                    return result;
                });
        when(engineerService.count(any())).thenReturn(0L);

        mockMvc.perform(get("/api/engineers/export-csv").param("status", "Bench"))
                .andExpect(status().isOk());

        ArgumentCaptor<Wrapper<Engineer>> captor = ArgumentCaptor.captor();
        verify(engineerService).count(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("tenant_id"), sql);
        assertTrue(sql.contains("id IN"), sql);
        java.util.Collection<Object> params = ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>)
                captor.getValue()).getParamNameValuePairs().values();
        assertTrue(params.contains("default"), params.toString());
        assertTrue(params.contains(7L) && params.contains(8L), params.toString());
    }

    /** #1011: 一覧で0件になる未知ステータスは、出力でもヘッダだけにする。 */
    @Test
    @WithMockUser
    void exportEngineersCsv_unknownStatusReturnsHeaderOnly() throws Exception {
        mockMvc.perform(get("/api/engineers/export-csv").param("status", "待機"))
                .andExpect(status().isOk());

        verify(engineerCsvService).writeCsvHeader(any(Writer.class));
        org.mockito.Mockito.verifyNoInteractions(engineerService);
    }

    /** #1011: 案件CSVは一覧と同じ顧客母集団（tenant所有顧客）で絞り、検索条件も受ける。 */
    @Test
    @WithMockUser
    void exportProjectsCsv_appliesTenantCustomerPopulationAndFilters() throws Exception {
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of(11L, 12L));
        when(projectService.count(any())).thenReturn(0L);
        when(projectService.list(org.mockito.ArgumentMatchers.<Wrapper<com.ses.entity.Project>>any()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/projects/export-csv")
                        .param("projectName", "基盤")
                        .param("status", "募集中")
                        .param("customerId", "11")
                        .param("customerName", "会社"))
                .andExpect(status().isOk());

        ArgumentCaptor<Wrapper<com.ses.entity.Project>> captor = ArgumentCaptor.captor();
        verify(projectService).count(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertTrue(sql.contains("customer_id IN"), sql);
        assertTrue(sql.contains("EXISTS (SELECT 1 FROM m_customer"), sql);
        java.util.Collection<Object> params = ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>)
                captor.getValue()).getParamNameValuePairs().values();
        assertTrue(params.contains("default"), params.toString());
        assertTrue(params.contains(11L) && params.contains(12L), params.toString());
        assertTrue(params.contains("%会社%"), params.toString());
    }

    /** #1011: tenant所有顧客が無ければ案件CSVはヘッダだけ（全件へ倒れない）。 */
    @Test
    @WithMockUser
    void exportProjectsCsv_emptyCustomerPopulationReturnsHeaderOnly() throws Exception {
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of());

        String body = mockMvc.perform(get("/api/projects/export-csv"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertTrue(body.contains("案件名"), body);
        org.mockito.Mockito.verifyNoInteractions(projectService);
    }

    /** #1505: 案件CSVは一覧と同じ「見てよい案件」。顧客のDataScope・組織scopeでは絞らず、tenant所有顧客は必ず残す。 */
    @Test
    @WithMockUser
    void exportProjectsCsv_usesViewableProjectsWithinTenant() throws Exception {
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of(11L, 12L));
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedCustomerIds()).thenReturn(Set.of(12L));
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(projectService.count(any())).thenReturn(0L);
        when(projectService.list(org.mockito.ArgumentMatchers.<Wrapper<com.ses.entity.Project>>any()))
                .thenReturn(List.of());

        when(projectAccessService.viewableProjectIds()).thenReturn(null);
        mockMvc.perform(get("/api/projects/export-csv")).andExpect(status().isOk());
        when(projectAccessService.viewableProjectIds()).thenReturn(Set.of(901L));
        mockMvc.perform(get("/api/projects/export-csv")).andExpect(status().isOk());

        ArgumentCaptor<Wrapper<com.ses.entity.Project>> captor = ArgumentCaptor.captor();
        verify(projectService, org.mockito.Mockito.times(2)).count(captor.capture());
        for (int i = 0; i < 2; i++) {
            // バインド値はSQL断片の生成時に確定するため、先に生成してから読む。
            assertTrue(captor.getAllValues().get(i).getSqlSegment().contains("customer_id IN"));
            java.util.Collection<Object> params = ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>)
                    captor.getAllValues().get(i)).getParamNameValuePairs().values();
            assertTrue(params.contains(11L) && params.contains(12L), params.toString());
            org.junit.jupiter.api.Assertions.assertEquals(i == 1, params.contains(901L), params.toString());
        }
    }

    /** #1505: 見てよい案件が無ければヘッダだけ（全件へ倒れない）。 */
    @Test
    @WithMockUser
    void exportProjectsCsv_noViewableProjectReturnsHeaderOnly() throws Exception {
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of(11L));
        when(projectAccessService.viewableProjectIds()).thenReturn(Set.of());

        mockMvc.perform(get("/api/projects/export-csv")).andExpect(status().isOk());
        org.mockito.Mockito.verifyNoInteractions(projectService);
    }
}
