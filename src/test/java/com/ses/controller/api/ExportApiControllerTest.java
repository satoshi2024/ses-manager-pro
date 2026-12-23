package com.ses.controller.api;

import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.dto.engineerfollowup.RetentionRiskDto;
import com.ses.dto.export.ContractExportDto;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.EngineerService;
import com.ses.service.export.ExportConcurrencyLimiter;
import com.ses.service.export.ExcelExportService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.OutputStream;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ExportApiController の Web層テスト。
 * Excelダウンロードエンドポイントの Content-Type / Content-Disposition を検証する。
 */
@WebMvcTest(ExportApiController.class)
class ExportApiControllerTest {

    private static final String XLSX_MEDIA_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EngineerService engineerService;

    @MockitoBean
    private ContractMapper contractMapper;

    @MockitoBean
    private ProjectMapper projectMapper;

    @MockitoBean
    private CustomerMapper customerMapper;

    @MockitoBean
    private WorkRecordMapper workRecordMapper;

    @MockitoBean
    private ExcelExportService excelExportService;

    @MockitoBean
    private com.ses.service.billing.MonthlyRevenueCalcService monthlyRevenueCalcService;

    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;

    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @MockitoBean
    private com.ses.service.security.AuthorizationService authorizationService;

    @MockitoBean
    private com.ses.service.security.MfaService mfaService;

    @MockitoBean
    private com.ses.service.security.PersistentSessionService persistentSessionService;

    /** wrapper の SQL を読む case が、他の test の実行順に依らず列名を解決できるようにする。 */
    @org.junit.jupiter.api.BeforeAll
    static void initTableInfo() {
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, Engineer.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, Contract.class);
    }

    @BeforeEach
    void allowFullScopeForExistingControllerCases() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
        when(persistentSessionService.validateAndTouch(any(), any())).thenReturn(true);
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @MockitoBean
    private com.ses.service.RetentionRiskService retentionRiskService;

    @Test
    @WithMockUser
    void exportEngineers_returnsXlsxWithAttachmentHeader() throws Exception {
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any()))
                .thenReturn(List.of(new Engineer()));
        when(excelExportService.exportEngineers(any())).thenReturn(new byte[]{1, 2, 3});

        mockMvc.perform(get("/api/engineers/export"))
                .andExpect(status().isOk())
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertTrue(
                        result.getResponse().getContentType() != null
                                && result.getResponse().getContentType().startsWith(XLSX_MEDIA_TYPE)))
                .andExpect(header().exists("Content-Disposition"))
                .andExpect(result -> {
                    String disposition = result.getResponse().getHeader("Content-Disposition");
                    org.junit.jupiter.api.Assertions.assertTrue(disposition.contains("attachment"));
                    // ファイル名は filename*=UTF-8''... 形式でURLエンコードされるため、デコードして検証する
                    String decoded = java.net.URLDecoder.decode(disposition, java.nio.charset.StandardCharsets.UTF_8);
                    org.junit.jupiter.api.Assertions.assertTrue(decoded.contains("要員一覧"));
                });
    }


    /** #270: Excel出力にもログインアカウント絞り込みが反映される */
    @Test
    @WithMockUser
    void exportEngineers_appliesAccountLinkedFilter() throws Exception {
        when(engineerService.count(any())).thenReturn(0L);
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any()))
                .thenReturn(List.of());
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        try {
            mockMvc.perform(get("/api/engineers/export").param("accountLinked", "true"))
                    .andExpect(status().isOk());
            ArgumentCaptor<Wrapper<Engineer>> captor = ArgumentCaptor.captor();
            verify(engineerService).count(captor.capture());
            String sql = captor.getValue().getSqlSegment();
            org.junit.jupiter.api.Assertions.assertTrue(
                    sql.contains("EXISTS (SELECT 1 FROM t_engineer_account_link"), sql);
            org.junit.jupiter.api.Assertions.assertTrue(
                    ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) captor.getValue())
                            .getParamNameValuePairs().containsValue("default"));
        } finally {
            com.ses.service.accounting.AccountingTenantContextHolder.clear();
        }
    }

    @Test
    @WithMockUser
    void exportContracts_returnsXlsxWithAttachmentHeader() throws Exception {
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(new Contract()));
        when(excelExportService.exportContracts(any())).thenReturn(new byte[]{1, 2, 3});

        mockMvc.perform(get("/api/contracts/export"))
                .andExpect(status().isOk())
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertTrue(
                        result.getResponse().getContentType() != null
                                && result.getResponse().getContentType().startsWith(XLSX_MEDIA_TYPE)))
                .andExpect(header().exists("Content-Disposition"));
    }

    @Test
    @WithMockUser
    void exportContracts_組織scopeをcountと取得の共通条件へ渡す() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any(java.time.LocalDate.class)))
                .thenReturn(java.util.Set.of(22L));
        when(organizationScopeService.intersectWithDataScope(any(), any()))
                .thenReturn(java.util.Set.of(22L));
        ArgumentCaptor<Wrapper<Contract>> captor = ArgumentCaptor.captor();
        when(contractMapper.selectCountForTenant(any(), any())).thenReturn(0L);

        mockMvc.perform(get("/api/contracts/export"))
                .andExpect(status().isOk());

        verify(contractMapper).selectCountForTenant(captor.capture(), any());
        org.junit.jupiter.api.Assertions.assertTrue(captor.getValue().getSqlSegment().contains("id"));
    }

    @Test
    @WithMockUser
    void exportContracts_appliesListSearchParameters() throws Exception {
        when(contractMapper.selectCountForTenant(any(), any())).thenReturn(1201L);
        when(engineerService.listByIds(any())).thenReturn(List.of());
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of());
        when(customerMapper.selectBatchIds(any())).thenReturn(List.of());

        AtomicInteger fetchCount = new AtomicInteger();
        List<Wrapper<Contract>> batchWrappers = new ArrayList<>();
        when(contractMapper.selectListForTenant(any(), any())).thenAnswer(invocation -> {
            batchWrappers.add(invocation.getArgument(0));
            int batch = fetchCount.incrementAndGet();
            if (batch > 3) return List.of();
            int start = batch == 1 ? 1201 : batch == 2 ? 701 : 201;
            int size = batch == 3 ? 201 : 500;
            List<Contract> rows = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                Contract contract = new Contract();
                contract.setId((long) (start - i));
                contract.setContractNo("C-" + contract.getId());
                rows.add(contract);
            }
            return rows;
        });
        List<ContractExportDto> exported = new ArrayList<>();
        doAnswer(invocation -> {
            Iterable<List<ContractExportDto>> batches = invocation.getArgument(0);
            for (List<ContractExportDto> batch : batches) exported.addAll(batch);
            return null;
        }).when(excelExportService).streamContracts(
                org.mockito.ArgumentMatchers.<Iterable<List<ContractExportDto>>>any(), any(OutputStream.class));

        mockMvc.perform(get("/api/contracts/export")
                        .param("status", "稼動中")
                        .param("customerId", "10")
                        .param("salesUserId", "20")
                        .param("contractNo", "C-001")
                        .param("endDateFrom", "2026-07-01")
                        .param("endDateTo", "2026-07-31"))
                .andExpect(status().isOk());

        ArgumentCaptor<Wrapper<Contract>> captor = ArgumentCaptor.captor();
        verify(contractMapper, times(3)).selectListForTenant(captor.capture(), any());
        assertEquals(1201, exported.size());
        assertEquals("C-1201", exported.get(0).getContractNo());
        assertEquals("C-1", exported.get(1200).getContractNo());
        assertEquals(3, fetchCount.get());
        String sqlSegment = captor.getAllValues().get(0).getSqlSegment();
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("status"));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("customer_id"));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("sales_user_id"));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("contract_no"));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("end_date >="));
        org.junit.jupiter.api.Assertions.assertTrue(sqlSegment.contains("end_date <="));
        org.junit.jupiter.api.Assertions.assertTrue(captor.getAllValues().get(1).getSqlSegment().contains("id <"));
        org.junit.jupiter.api.Assertions.assertTrue(captor.getAllValues().get(2).getSqlSegment().contains("id <"));
        for (Wrapper<Contract> batchWrapper : captor.getAllValues()) {
            String batchSql = batchWrapper.getSqlSegment();
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("status"));
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("customer_id"));
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("sales_user_id"));
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("contract_no"));
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("end_date >="));
            org.junit.jupiter.api.Assertions.assertTrue(batchSql.contains("end_date <="));
        }
        ArgumentCaptor<Wrapper<Contract>> countCaptor = ArgumentCaptor.captor();
        verify(contractMapper).selectCountForTenant(countCaptor.capture(), any());
        String countSql = countCaptor.getValue().getSqlSegment();
        org.junit.jupiter.api.Assertions.assertTrue(countSql.contains("status"));
        org.junit.jupiter.api.Assertions.assertTrue(countSql.contains("customer_id"));
        org.junit.jupiter.api.Assertions.assertTrue(countSql.contains("sales_user_id"));
    }

    // #284: 担当営業「未設定」(salesUnassigned=true) で400にならず IS NULL 条件で出力する
    @Test
    @WithMockUser
    void exportContracts_担当営業未設定で絞り込める() throws Exception {
        when(contractMapper.selectCountForTenant(any(), any())).thenReturn(1L);
        Contract contract = new Contract();
        contract.setId(1L);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(contract)).thenReturn(List.of());
        List<ContractExportDto> exported = new ArrayList<>();
        doAnswer(invocation -> {
            Iterable<List<ContractExportDto>> batches = invocation.getArgument(0);
            for (List<ContractExportDto> batch : batches) exported.addAll(batch);
            return null;
        }).when(excelExportService).streamContracts(
                org.mockito.ArgumentMatchers.<Iterable<List<ContractExportDto>>>any(), any(OutputStream.class));

        mockMvc.perform(get("/api/contracts/export").param("salesUnassigned", "true"))
                .andExpect(status().isOk());

        assertEquals(1, exported.size());
        ArgumentCaptor<Wrapper<Contract>> countCaptor = ArgumentCaptor.captor();
        verify(contractMapper).selectCountForTenant(countCaptor.capture(), any());
        org.junit.jupiter.api.Assertions.assertTrue(
                countCaptor.getValue().getSqlSegment().contains("sales_user_id IS NULL"),
                countCaptor.getValue().getSqlSegment());
    }

    @Test
    @WithMockUser
    void exportContracts_原価閲覧権限なしではcostPriceを出力しない() throws Exception {
        Contract contract = new Contract();
        contract.setId(1L);
        contract.setCostPrice(new java.math.BigDecimal("600000"));
        when(contractMapper.selectCountForTenant(any(), any())).thenReturn(1L);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(contract)).thenReturn(List.of());
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq("contract.cost.view")))
                .thenReturn(false);
        List<ContractExportDto> exported = new ArrayList<>();
        doAnswer(invocation -> {
            Iterable<List<ContractExportDto>> batches = invocation.getArgument(0);
            for (List<ContractExportDto> batch : batches) exported.addAll(batch);
            return null;
        }).when(excelExportService).streamContracts(
                org.mockito.ArgumentMatchers.<Iterable<List<ContractExportDto>>>any(), any(OutputStream.class));

        mockMvc.perform(get("/api/contracts/export"))
                .andExpect(status().isOk());

        assertEquals(1, exported.size());
        org.junit.jupiter.api.Assertions.assertNull(exported.get(0).getCostPrice());
    }

    @Test
    @WithMockUser
    void exportEngineers_overMaxRowsFailsBeforeResponseHeaders() throws Exception {
        when(engineerService.count(any())).thenReturn(50001L);

        mockMvc.perform(get("/api/engineers/export"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @WithMockUser
    void exportEngineers_rejectsHighRiskCandidateSetBeforeScoring() throws Exception {
        when(engineerService.count(any())).thenReturn(100001L);

        mockMvc.perform(get("/api/engineers/export").param("riskLevel", "high"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(retentionRiskService, never()).scoreBatchFor(any());
    }

    @Test
    @WithMockUser
    void exportEngineers_highRiskScansBatchesForCountThenStreamsBatches() throws Exception {
        when(engineerService.count(any())).thenReturn(1201L);
        when(retentionRiskService.scoreBatchFor(any())).thenAnswer(invocation -> {
            List<Engineer> rows = invocation.getArgument(0);
            Map<Long, RetentionRiskDto> result = new HashMap<>();
            rows.forEach(engineer -> result.put(engineer.getId(),
                    RetentionRiskDto.builder().engineerId(engineer.getId()).highRisk(true).build()));
            return result;
        });

        AtomicInteger fetchCount = new AtomicInteger();
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any())).thenAnswer(invocation -> {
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
            Iterable<List<Engineer>> batches = invocation.getArgument(0);
            for (List<Engineer> batch : batches) {
                batch.forEach(engineer -> exportedIds.add(engineer.getId()));
            }
            return null;
        }).when(excelExportService).streamEngineers(
                org.mockito.ArgumentMatchers.<Iterable<List<Engineer>>>any(), any(OutputStream.class));

        mockMvc.perform(get("/api/engineers/export").param("riskLevel", "high"))
                .andExpect(status().isOk());

        assertEquals(6, fetchCount.get());
        assertEquals(1201, exportedIds.size());
        assertEquals(1201L, exportedIds.get(0));
        assertEquals(1L, exportedIds.get(1200));
    }

    @Test
    @WithMockUser
    void exportEngineers_thirdConcurrentRequestReturns429() throws Exception {
        ExportConcurrencyLimiter.configure(2);
        ExportConcurrencyLimiter.acquire();
        ExportConcurrencyLimiter.acquire();
        try {
            mockMvc.perform(get("/api/engineers/export"))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value(429));
        } finally {
            ExportConcurrencyLimiter.release();
            ExportConcurrencyLimiter.release();
        }
    }

    @Test
    @WithMockUser
    void exportEngineers_releasesPermitWhenStreamingFails() throws Exception {
        when(engineerService.count(any())).thenReturn(0L);
        doThrow(new RuntimeException("stream failed"))
                .when(excelExportService).streamEngineers(
                        org.mockito.ArgumentMatchers.<Iterable<List<Engineer>>>any(), any(OutputStream.class));

        // 書出しの失敗は API の 500（ApiResult）になる。DispatcherServlet は例外の処理の前に controller が置いた xlsx の
        // Content-Type を消し、GlobalExceptionHandler が JSON を書く。Spring 6.2 の MockHttpServletResponse はこの消去で
        // Content-Type を残したため JSON を書けず例外が MockMvc の外へ出ていたが、Tomcat と Spring 7.1 の mock は消す（ENT-BOOT42）。
        mockMvc.perform(get("/api/engineers/export"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(500));

        doNothing().when(excelExportService)
                .streamEngineers(org.mockito.ArgumentMatchers.<Iterable<List<Engineer>>>any(), any(OutputStream.class));
        mockMvc.perform(get("/api/engineers/export"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser
    void exportMonthlyRevenue_returnsXlsxWithAttachmentHeader() throws Exception {
        when(contractMapper.selectList(any())).thenReturn(List.of());
        when(workRecordMapper.selectList(any())).thenReturn(List.of());
        when(monthlyRevenueCalcService.calc(any(), any(), any()))
                .thenReturn(new com.ses.service.billing.MonthlyRevenueCalcService.MonthlyAmount(0L, 0L, false));
        when(excelExportService.exportMonthlyRevenue(any(Integer.class), any())).thenReturn(new byte[]{1, 2, 3});

        mockMvc.perform(get("/api/dashboard/revenue-export").param("fiscalYear", "2026"))
                .andExpect(status().isOk())
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertTrue(
                        result.getResponse().getContentType() != null
                                && result.getResponse().getContentType().startsWith(XLSX_MEDIA_TYPE)))
                .andExpect(header().exists("Content-Disposition"));
    }

    @Test
    @WithMockUser(roles = "HR")
    void exportMonthlyRevenue_原価を見られない利用者の粗利は空欄() throws Exception {
        // #626: 売上と粗利がそろえば原価が復元できるため、契約出力と同じ認可で伏せる。
        when(authorizationService.isAllowed(any(),
                org.mockito.ArgumentMatchers.eq("contract.cost.view"))).thenReturn(false);
        when(monthlyRevenueCalcService.calc(any(), any(), any()))
                .thenReturn(new com.ses.service.billing.MonthlyRevenueCalcService.MonthlyAmount(
                        1000000L, 400000L, true));
        when(excelExportService.exportMonthlyRevenue(any(Integer.class), any())).thenReturn(new byte[]{1, 2, 3});

        mockMvc.perform(get("/api/dashboard/revenue-export").param("fiscalYear", "2026"))
                .andExpect(status().isOk());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.ses.dto.export.MonthlyRevenueDto>> rows =
                ArgumentCaptor.forClass(List.class);
        verify(excelExportService).exportMonthlyRevenue(any(Integer.class), rows.capture());
        org.junit.jupiter.api.Assertions.assertEquals(12, rows.getValue().size());
        org.junit.jupiter.api.Assertions.assertTrue(
                rows.getValue().get(0).getLabel().contains("2026"),
                "年に桁区切りを付けないこと: " + rows.getValue().get(0).getLabel());
        org.junit.jupiter.api.Assertions.assertTrue(
                rows.getValue().stream().allMatch(row -> row.getProfit() == null),
                "粗利は全月 null（Excelでは空欄）であること");
        org.junit.jupiter.api.Assertions.assertTrue(
                rows.getValue().stream().allMatch(row -> row.getSales() == 1000000L),
                "売上は従来どおり出力されること");
    }

    /** #1011: fullAccessでも要員Excelにtenant条件が付く（tenant未設定行を混ぜない）。 */
    @Test
    @WithMockUser
    void exportEngineers_appliesTenantConditionEvenWithFullAccess() throws Exception {
        when(engineerService.count(any())).thenReturn(0L);
        when(engineerService.list(org.mockito.ArgumentMatchers.<Wrapper<Engineer>>any()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/engineers/export").param("status", "Bench"))
                .andExpect(status().isOk());

        ArgumentCaptor<Wrapper<Engineer>> captor = ArgumentCaptor.captor();
        verify(engineerService).count(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        org.junit.jupiter.api.Assertions.assertTrue(sql.contains("tenant_id"), sql);
        org.junit.jupiter.api.Assertions.assertTrue(
                ((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) captor.getValue())
                        .getParamNameValuePairs().containsValue("default"));
    }

    /** #1011: 一覧で0件になる未知ステータスは、Excelでも空の表だけにする。 */
    @Test
    @WithMockUser
    void exportEngineers_unknownStatusReturnsEmptySheet() throws Exception {
        mockMvc.perform(get("/api/engineers/export").param("status", "待機"))
                .andExpect(status().isOk());

        verify(excelExportService).streamEngineers(
                org.mockito.ArgumentMatchers.<List<Engineer>>argThat(List::isEmpty),
                any(OutputStream.class));
        org.mockito.Mockito.verifyNoInteractions(engineerService);
    }
}
