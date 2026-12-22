package com.ses.controller.api;

import com.ses.dto.accounting.ManagementAccountingSummaryDto;
import com.ses.mapper.ManagementBudgetMapper;
import com.ses.mapper.MonthlyAccountingDimensionMapper;
import com.ses.service.ManagementAccountingService;
import com.ses.service.ManagementBudgetService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 管理会計CSVのヘッダーとsummary/detail行の列数を同時に固定する。 */
@WebMvcTest(ManagementAccountingApiController.class)
class ManagementAccountingApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ManagementBudgetService budgetService;
    @MockitoBean
    private ManagementAccountingService managementAccountingService;
    @MockitoBean
    private ManagementBudgetMapper budgetMapper;
    @MockitoBean
    private MonthlyAccountingDimensionMapper dimensionMapper;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.mapper.CostCenterMapper costCenterMapper;

    /**
     * 組織名は利用者入力なので数式・制御文字を無害化する。一方で予算差は
     * 予算未達の行で必ず負数になるため、数値のまま出力しないとExcelで集計できない。
     * 実レスポンスをCSVとして読み直して両方を同時に固定する。
     */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void export_組織名は無害化し負の予算差は数値のまま出力する() throws Exception {
        ManagementAccountingSummaryDto.Row row = ManagementAccountingSummaryDto.Row.builder()
                .organizationId(1L).organizationName("=SUM(A1)\r営業部").costCenterId(2L).costCenterName("原価部門A")
                .revenue(new BigDecimal("100")).cost(new BigDecimal("160"))
                .grossProfit(new BigDecimal("-60")).budgetRevenue(new BigDecimal("300"))
                .budgetGrossProfit(new BigDecimal("90")).revenueVariance(new BigDecimal("-200"))
                .grossProfitVariance(new BigDecimal("-150")).waitCost(new BigDecimal("5"))
                .build();
        when(managementAccountingService.summary("2026-06", null, null, null, null, null, null))
                .thenReturn(ManagementAccountingSummaryDto.builder()
                        .month("2026-06").rows(List.of(row)).details(List.of()).build());

        byte[] body = mockMvc.perform(get("/api/management-accounting/export").param("month", "2026-06"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        String csv = new String(body, java.nio.charset.StandardCharsets.UTF_8).replace("﻿", "");

        List<List<String>> rows;
        try (java.io.InputStream in = new java.io.ByteArrayInputStream(
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            rows = com.ses.common.util.CsvUtils.parse(in);
        }
        List<String> data = rows.get(1);
        assertEquals(19, data.size());
        // 数式・CRを含む組織名はクォート前置で無害化される。
        assertEquals("'=SUM(A1)\r営業部", data.get(2));
        // 粗利・予算差の負数は「'」を付けずに数値のまま出す。
        assertEquals("-60", data.get(13));
        assertEquals("-200", data.get(16));
        assertEquals("-150", data.get(17));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void export_summaryAndDetailHaveSameNineteenColumnsAsHeaderAndNames() throws Exception {
        ManagementAccountingSummaryDto.Row row = ManagementAccountingSummaryDto.Row.builder()
                .organizationId(1L).organizationName("営業部").costCenterId(2L).costCenterName("原価部門A")
                .revenue(new BigDecimal("100")).cost(new BigDecimal("60"))
                .grossProfit(new BigDecimal("40")).budgetRevenue(new BigDecimal("90"))
                .budgetGrossProfit(new BigDecimal("30")).revenueVariance(new BigDecimal("10"))
                .grossProfitVariance(new BigDecimal("10")).waitCost(new BigDecimal("5"))
                .build();
        ManagementAccountingSummaryDto.Detail detail = ManagementAccountingSummaryDto.Detail.builder()
                .organizationId(1L).organizationName("営業部").costCenterId(2L).costCenterName("原価部門A")
                .customerId(3L).customerName("顧客A").projectId(4L).projectName("案件A")
                .salesUserId(5L).salesUserName("営業A")
                .revenue(new BigDecimal("100")).cost(new BigDecimal("60"))
                .grossProfit(new BigDecimal("40")).build();
        when(managementAccountingService.summary("2026-06", null, null, null, null, null, null))
                .thenReturn(ManagementAccountingSummaryDto.builder()
                        .month("2026-06").rows(List.of(row)).details(List.of(detail)).build());

        String csv = new String(mockMvc.perform(get("/api/management-accounting/export")
                        .param("month", "2026-06"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8)
                .replace("\uFEFF", "");
        String[] lines = csv.strip().split("\\R");
        assertEquals(19, lines[0].split(",", -1).length);
        assertEquals(19, lines[1].split(",", -1).length);
        assertEquals(19, lines[2].split(",", -1).length);
        // #601: ヘッダーは表示名、内訳行には名称が出る（内部キー・IDのみにしない）
        org.junit.jupiter.api.Assertions.assertTrue(lines[0].contains("原価部門")
                && lines[0].contains("顧客") && !lines[0].contains("organizationName"), lines[0]);
        org.junit.jupiter.api.Assertions.assertTrue(lines[2].contains("原価部門A")
                && lines[2].contains("顧客A") && lines[2].contains("案件A")
                && lines[2].contains("営業A"), lines[2]);
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void budgetCsv_全行が同じimportFromCsv経路を通る() throws Exception {
        com.ses.dto.csv.CsvImportResultDto imported = new com.ses.dto.csv.CsvImportResultDto();
        imported.incrementSuccess();
        imported.addError(3, "理由");
        when(budgetService.importFromCsv(any(MultipartFile.class))).thenReturn(imported);
        MockMultipartFile file = new MockMultipartFile("file", "budget.csv", "text/csv",
                ("organizationId,costCenterId,budgetMonth,revenue,grossProfit,utilizationCount,hireCount,version\n"
                        + "1,,2026-07-01,100,30,2,1,\n"
                        + "2,,2026-07-01,200,60,3,1,\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/management-accounting/budgets/csv").file(file).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.successCount").value(1))
                .andExpect(jsonPath("$.data.errors[0].line").value(3));
        verify(budgetService, times(1)).importFromCsv(any(MultipartFile.class));
        // トランザクション境界はControllerではなくサービス側に置く。
        org.junit.jupiter.api.Assertions.assertFalse(
                ManagementAccountingApiController.class.getMethod("importBudgetCsv", MultipartFile.class)
                        .isAnnotationPresent(Transactional.class));
        org.junit.jupiter.api.Assertions.assertTrue(
                ManagementBudgetService.class.getMethod("importFromCsv", MultipartFile.class)
                        .isAnnotationPresent(Transactional.class)
                        || com.ses.service.impl.ManagementBudgetServiceImpl.class
                        .getMethod("importFromCsv", MultipartFile.class)
                        .isAnnotationPresent(Transactional.class));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void budgetCsv_ファイル全体の業務エラーは成功に変換しない() throws Exception {
        when(budgetService.importFromCsv(any(MultipartFile.class)))
                .thenThrow(com.ses.common.exception.BusinessException.of("error.organization.budget.csvTooManyRows"));
        MockMultipartFile file = new MockMultipartFile("file", "budget.csv", "text/csv",
                ("organizationId,costCenterId,budgetMonth,revenue,grossProfit,utilizationCount,hireCount,version\n"
                        + "1,,2026-07-01,100,30,2,1,\n"
                        + "2,,2026-07-01,200,60,3,1,\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/management-accounting/budgets/csv").file(file).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(budgetService, times(1)).importFromCsv(any(MultipartFile.class));
    }

    /** #985: テンプレートは未登録の組織も並べ、登録済みの予算は値と版を入れて返す。 */
    @Test
    @WithMockUser(username = "manager", roles = {"マネージャー"})
    void budgetCsvTemplate_登録済みの値と版が入る() throws Exception {
        com.ses.entity.OrganizationUnit sales = new com.ses.entity.OrganizationUnit();
        sales.setId(1L);
        sales.setName("営業部");
        com.ses.entity.OrganizationUnit dev = new com.ses.entity.OrganizationUnit();
        dev.setId(2L);
        dev.setName("開発部");
        when(organizationScopeService.listVisibleOrganizations(null, java.time.LocalDate.of(2026, 12, 1)))
                .thenReturn(List.of(sales, dev));
        when(budgetMapper.selectList(any())).thenReturn(List.of(com.ses.entity.ManagementBudget.builder()
                .organizationId(1L).budgetMonth(java.time.LocalDate.of(2026, 12, 1))
                .revenue(new BigDecimal("1000")).grossProfit(new BigDecimal("300"))
                .utilizationCount(5).hireCount(1).version(4).build()));

        String csv = new String(mockMvc.perform(get("/api/management-accounting/budgets/csv-template")
                        .param("month", "2026-12-01"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),
                java.nio.charset.StandardCharsets.UTF_8);
        String[] lines = csv.split("\r\n");
        assertEquals("1,,2026-12-01,1000,300,5,1,4,営業部,", lines[1]);
        assertEquals("2,,2026-12-01,,,,,,開発部,", lines[2]);
    }

    /**
     * CSV経路の負数拒否はサービスへ委譲する。ControllerはBusinessExceptionを透過する。
     */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void budgetCsv_負数はJSON経路と同じく拒否する() throws Exception {
        when(budgetService.importFromCsv(any(MultipartFile.class)))
                .thenThrow(com.ses.common.exception.BusinessException.of("error.organization.budget.csvInvalid"));
        MockMultipartFile file = new MockMultipartFile("file", "budget.csv", "text/csv",
                ("organizationId,costCenterId,budgetMonth,revenue,grossProfit,utilizationCount,hireCount,version\n"
                        + "1,,2026-07-01,-100,30,2,1,\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/api/management-accounting/budgets/csv").file(file).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(budgetService, times(1)).importFromCsv(any(MultipartFile.class));
    }

    /** #602: DECIMAL(15,0) 超過は500でなく400。売上・粗利の両方を確認する。 */
    @Test
    @WithMockUser(username = "admin", roles = {"管理者"})
    void budget_16桁の売上と粗利は400() throws Exception {
        for (String body : java.util.List.of(
                "{\"organizationId\":1,\"budgetMonth\":\"2026-07-01\",\"revenue\":9999999999999999,"
                        + "\"grossProfit\":1,\"utilizationCount\":1,\"hireCount\":1}",
                "{\"organizationId\":1,\"budgetMonth\":\"2026-07-01\",\"revenue\":1,"
                        + "\"grossProfit\":9999999999999999,\"utilizationCount\":1,\"hireCount\":1}")) {
            mockMvc.perform(post("/api/management-accounting/budgets").with(csrf())
                            .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }
}
