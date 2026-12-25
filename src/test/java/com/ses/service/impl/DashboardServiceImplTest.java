package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.dto.dashboard.ContractProfitDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DashboardServiceImplTest {

    @Mock
    private EngineerMapper engineerMapper;

    @Mock
    private ContractMapper contractMapper;

    @Mock
    private ProjectMapper projectMapper;

    @Mock
    private WorkRecordMapper workRecordMapper;

    @Mock
    private EngineerSkillMapper engineerSkillMapper;

    @Mock
    private ProposalMapper proposalMapper;

    @Mock
    private com.ses.service.SystemConfigService systemConfigService;

    @Mock
    private com.ses.service.security.DataScopeService dataScopeService;

    @Mock
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Mock
    private com.ses.mapper.AcceptanceMapper acceptanceMapper;

    // 共通集計基準サービスは純粋ロジックのため実体をSpyとして注入する(Dashboardのチャート/KPIが実ロジックで計算される)
    @org.mockito.Spy
    private MonthlyRevenueCalcServiceImpl monthlyRevenueCalcService = new MonthlyRevenueCalcServiceImpl();

    // 稼働率の共通集計基準サービス(将来稼働率予測と同一実装)
    @org.mockito.Spy
    private UtilizationCalcServiceImpl utilizationCalcService = new UtilizationCalcServiceImpl();

    @InjectMocks
    private DashboardServiceImpl dashboardService;

    @org.junit.jupiter.api.BeforeEach
    void setUpTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearSecurityContext() {
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private Contract createContract(Long id, String contractNo, Integer sellingPrice, Integer costPrice, LocalDate startDate) {
        Contract c = new Contract();
        c.setId(id);
        c.setContractNo(contractNo);
        c.setEngineerId(id);
        c.setProjectId(id);
        c.setSellingPrice(sellingPrice != null ? java.math.BigDecimal.valueOf(sellingPrice) : null);
        c.setCostPrice(costPrice != null ? java.math.BigDecimal.valueOf(costPrice) : null);
        c.setStartDate(startDate);
        return c;
    }

    private Engineer createEngineer(Long id, String name) {
        Engineer e = new Engineer();
        e.setId(id);
        e.setFullName(name);
        return e;
    }

    private Project createProject(Long id, String name) {
        Project p = new Project();
        p.setId(id);
        p.setProjectName(name);
        return p;
    }

    @Test
    void testGetProfitAnalysis_Success() {
        Contract c1 = createContract(1L, "C001", 1000000, 600000, LocalDate.of(2026, 7, 1));
        Engineer e1 = createEngineer(1L, "Test Engineer 1");
        Project p1 = createProject(1L, "Test Project 1");

        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e1));
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(p1));

        List<ContractProfitDto> result = dashboardService.getProfitAnalysis();

        assertEquals(1, result.size());
        ContractProfitDto dto = result.get(0);
        assertEquals("C001", dto.getContractNo());
        assertEquals("Test Engineer 1", dto.getEngineerName());
        assertEquals("Test Project 1", dto.getProjectName());
        assertEquals(1000000, dto.getSellingPrice());
        assertEquals(600000, dto.getCostPrice());
        assertEquals(400000, dto.getGrossProfitAmount());
        assertEquals("40.0%", dto.getGrossProfitRate());
    }

    @Test
    void testGetProfitAnalysis_ZeroSellingPrice() {
        Contract c1 = createContract(1L, "C001", 0, 600000, LocalDate.of(2026, 7, 1));
        Engineer e1 = createEngineer(1L, "Test Engineer 1");
        Project p1 = createProject(1L, "Test Project 1");

        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e1));
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(p1));

        List<ContractProfitDto> result = dashboardService.getProfitAnalysis();

        assertEquals(1, result.size());
        assertEquals(0, result.get(0).getSellingPrice());
        assertEquals(-600000, result.get(0).getGrossProfitAmount());
        assertEquals("N/A", result.get(0).getGrossProfitRate());
    }

    @Test
    void testGetProfitAnalysis_SortDesc() {
        Contract c1 = createContract(1L, "C001", 1000000, 600000, LocalDate.of(2026, 7, 1)); // Older
        Contract c2 = createContract(2L, "C002", 800000, 500000, LocalDate.of(2026, 8, 1)); // Newer
        
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1, c2));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(createEngineer(1L, "Eng")));
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(createProject(1L, "Proj")));

        List<ContractProfitDto> result = dashboardService.getProfitAnalysis();

        assertEquals(2, result.size());
        assertEquals("C002", result.get(0).getContractNo()); // Newer first
        assertEquals("C001", result.get(1).getContractNo());
    }

    @Test
    void testGetProfitAnalysis_Empty() {
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());
        List<ContractProfitDto> result = dashboardService.getProfitAnalysis();
        assertTrue(result.isEmpty());
    }

    @Test
    void testGetProfitAnalysis_対象月の確定実績で契約別粗利が出る() {
        // #1163: 10月の確定実績（精算後）で出し、対象月外の契約は含めない
        Contract oct = createContract(1L, "C-202610-0007", 700000, 550000, LocalDate.of(2026, 10, 1));
        oct.setStatus("終了");
        oct.setEndDate(LocalDate.of(2026, 10, 31));
        Contract nov = createContract(2L, "C-202611-0001", 800000, 500000, LocalDate.of(2026, 11, 1));
        nov.setStatus("稼動中");
        nov.setEndDate(LocalDate.of(2026, 11, 30));

        WorkRecord confirmed = new WorkRecord();
        confirmed.setContractId(1L);
        confirmed.setWorkMonth("2026-10");
        confirmed.setBillingAmount(new java.math.BigDecimal("738888"));
        confirmed.setPaymentAmount(new java.math.BigDecimal("580000"));

        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(oct, nov));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(List.of(confirmed));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(createEngineer(1L, "Eng")));
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(createProject(1L, "Proj")));

        List<ContractProfitDto> result = dashboardService.getProfitAnalysis(java.time.YearMonth.of(2026, 10));

        assertEquals(1, result.size());
        assertEquals("C-202610-0007", result.get(0).getContractNo());
        assertEquals(738888, result.get(0).getSellingPrice());
        assertEquals(580000, result.get(0).getCostPrice());
        assertEquals(158888, result.get(0).getGrossProfitAmount());
        assertEquals("21.5%", result.get(0).getGrossProfitRate());
        assertEquals("2026-10", result.get(0).getTargetMonth());
        assertEquals(Boolean.TRUE, result.get(0).getActual());
    }

    @Test
    void testGetProfitAnalysis_大きな単価でもint溢出しない() {
        // Integer.MAX_VALUE を超える単価でも long で粗利を保持する
        Contract c1 = createContract(1L, "C-BIG", null, null, LocalDate.of(2026, 7, 1));
        c1.setSellingPrice(new java.math.BigDecimal("3000000000"));
        c1.setCostPrice(new java.math.BigDecimal("1000000000"));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1));
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(createEngineer(1L, "Eng")));
        when(projectMapper.selectBatchIds(any())).thenReturn(List.of(createProject(1L, "Proj")));

        List<ContractProfitDto> result = dashboardService.getProfitAnalysis();

        assertEquals(1, result.size());
        assertEquals(3_000_000_000L, result.get(0).getSellingPrice());
        assertEquals(1_000_000_000L, result.get(0).getCostPrice());
        assertEquals(2_000_000_000L, result.get(0).getGrossProfitAmount());
        assertEquals("66.7%", result.get(0).getGrossProfitRate());
    }

    @Test
    void testGetSummary_FiscalYear_下々月開始の稼動契約も売上に含む() {
        // 旧実装は start_date <= 当月末+1ヶ月 のため、下々月開始契約がFY図から欠落していた。
        java.time.YearMonth startYm = java.time.YearMonth.now().plusMonths(2);
        int fiscalYear = startYm.getMonthValue() >= 4 ? startYm.getYear() : startYm.getYear() - 1;

        Contract future = new Contract();
        future.setId(99L);
        future.setStatus("稼動中");
        future.setStartDate(startYm.atDay(1));
        future.setEndDate(null);
        future.setSellingPrice(new java.math.BigDecimal("800000"));
        future.setCostPrice(new java.math.BigDecimal("500000"));

        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(future));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any())).thenReturn(Collections.emptyList());

        var revenue = dashboardService.getSummary(fiscalYear).getCharts().getRevenue();

        java.time.YearMonth fyStart = java.time.YearMonth.of(fiscalYear, 4);
        int monthIndex = (int) java.time.temporal.ChronoUnit.MONTHS.between(fyStart, startYm);
        assertTrue(monthIndex >= 0 && monthIndex < 12, "開始月は対象FY内であること: " + startYm);
        assertEquals(800000L, revenue.getSales().get(monthIndex),
                "下々月開始の稼動契約の売上がFY図に含まれること");
        assertEquals(300000L, revenue.getProfit().get(monthIndex));
    }

    @Test
    void testGetSummary_WithYear() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(2026);
        assertNotNull(result);
        assertEquals(12, result.getCharts().getRevenue().getLabels().size());
        assertEquals("4月", result.getCharts().getRevenue().getLabels().get(0));
        assertEquals("3月", result.getCharts().getRevenue().getLabels().get(11));
    }

    /** #756: 売上・粗利推移の月ラベルが表示言語（en/zh-CN/ko/ja）で返ること。 */
    @Test
    void testGetSummary_MonthLabelsFollowLocale() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        var en = dashboardService.getSummary(2026).getCharts().getRevenue().getLabels();
        assertEquals("Apr", en.get(0));
        assertEquals("Mar", en.get(11));

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.SIMPLIFIED_CHINESE);
        var zh = dashboardService.getSummary(2026).getCharts().getRevenue().getLabels();
        assertEquals("4月", zh.get(0));
        assertEquals("3月", zh.get(11));

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.KOREAN);
        var ko = dashboardService.getSummary(2026).getCharts().getRevenue().getLabels();
        assertEquals("4월", ko.get(0));
        assertEquals("3월", ko.get(11));

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
        var ja = dashboardService.getSummary(2026).getCharts().getRevenue().getLabels();
        assertEquals("4月", ja.get(0));
        assertEquals("3月", ja.get(11));
    }

    @Test
    void testGetSummary_ForecastEnabled_addsPipelineToFutureMonths() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());
        when(systemConfigService.getString(eq("forecast.enabled"), any())).thenReturn("true");
        when(systemConfigService.getDecimal(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        com.ses.entity.Proposal p = new com.ses.entity.Proposal();
        p.setStatus(com.ses.common.constant.StatusConstants.PROPOSAL_DOCUMENT_SCREENING);
        p.setProposedUnitPrice(new java.math.BigDecimal("500000")); // 20% = 100000/月
        when(proposalMapper.selectList(any())).thenReturn(List.of(p));

        var revenue = dashboardService.getSummary(2027).getCharts().getRevenue();
        assertNotNull(revenue.getForecast());
        assertEquals(12, revenue.getForecast().size());
        assertEquals(1, revenue.getForecastPipelineCount());
        assertEquals(100000L, revenue.getForecastPipelineAmount());
        // 2027年度は全月が翌月以降のため、売上0に対し予測は各月100000が乗る
        assertEquals(100000L, revenue.getForecast().get(11));
    }

    @Test
    void testGetSummary_ForecastPipeline_usesEffectiveEngineerScope() {
        org.mockito.Mockito.lenient().when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        org.mockito.Mockito.lenient().when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());
        org.mockito.Mockito.lenient().when(systemConfigService.getString(eq("forecast.enabled"), any())).thenReturn("true");
        org.mockito.Mockito.lenient().when(systemConfigService.getDecimal(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        org.mockito.Mockito.lenient().when(dataScopeService.isScoped()).thenReturn(false);
        org.mockito.Mockito.lenient().when(organizationScopeService.hasFullAccess()).thenReturn(false);
        org.mockito.Mockito.lenient().when(organizationScopeService.allowedOrganizationIds(any(LocalDate.class))).thenReturn(java.util.Set.of(1L));
        org.mockito.Mockito.lenient().when(organizationScopeService.allowedEngineerIds(any(LocalDate.class))).thenReturn(java.util.Set.of(101L));
        org.mockito.Mockito.lenient().when(organizationScopeService.intersectWithDataScope(any(), eq(null))).thenAnswer(inv -> inv.getArgument(0));
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "organizationScopeService", organizationScopeService);

        com.ses.entity.Proposal proposal = new com.ses.entity.Proposal();
        proposal.setEngineerId(101L);
        proposal.setStatus(com.ses.common.constant.StatusConstants.PROPOSAL_DOCUMENT_SCREENING);
        proposal.setProposedUnitPrice(new java.math.BigDecimal("500000"));
        when(proposalMapper.selectList(any())).thenReturn(List.of(proposal));

        dashboardService.getSummary(2027);

        org.mockito.ArgumentCaptor<QueryWrapper<com.ses.entity.Proposal>> captor =
                org.mockito.ArgumentCaptor.captor();
        verify(proposalMapper).selectList(captor.capture());
        assertTrue(captor.getValue().getSqlSegment().contains("engineer_id"),
                captor.getValue().getSqlSegment());
        assertFalse(captor.getValue().getParamNameValuePairs().isEmpty());
    }

    @Test
    void testGetSummary_ForecastDisabled_forecastNull() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());
        when(systemConfigService.getString(eq("forecast.enabled"), any())).thenReturn("false");

        var revenue = dashboardService.getSummary(2026).getCharts().getRevenue();
        assertNull(revenue.getForecast());
        assertNull(revenue.getForecastPipelineAmount());
    }

    @Test
    void testGetSummary_WithoutYear() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);
        assertNotNull(result);
        assertEquals(6, result.getCharts().getRevenue().getLabels().size());
    }

    @Test
    void testGetSummary_WithActuals() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        // 共通の集計基準は契約単位フォールバック: 実績は該当契約に紐づく必要があるため、稼動契約を用意する
        java.time.YearMonth actualMonth = java.time.YearMonth.now().minusMonths(5);
        Contract c1 = new Contract();
        c1.setId(1L);
        c1.setStatus("稼動中");
        c1.setStartDate(actualMonth.atDay(1));
        c1.setEndDate(null);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1));

        WorkRecord wr = new WorkRecord();
        wr.setContractId(1L);
        wr.setWorkMonth(actualMonth.toString());
        wr.setBillingAmount(java.math.BigDecimal.valueOf(1000000));
        wr.setPaymentAmount(java.math.BigDecimal.valueOf(600000));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any())).thenReturn(List.of(wr));

        var result = dashboardService.getSummary(null);
        assertNotNull(result);
        assertEquals(6, result.getCharts().getRevenue().getLabels().size());
        assertEquals(1000000, result.getCharts().getRevenue().getSales().get(0));
        assertEquals(400000, result.getCharts().getRevenue().getProfit().get(0));
        assertTrue(result.getCharts().getRevenue().getIsActual().get(0));
    }

    @Test
    void testGetSummary_退場予定の抽出は終了日の下限も条件に含む() {
        // 退場予定リストは「本日〜30日以内に終了する」契約が対象であり、
        // 既に終了済み（end_date < 本日）の契約を含めてはならない。
        Engineer e2 = new Engineer();
        e2.setId(2L);
        e2.setFullName("Target Engineer");
        e2.setStatus("稼動中");
        when(engineerMapper.selectList(any())).thenReturn(List.of(e2));

        Contract c1 = new Contract();
        c1.setId(1L);
        c1.setEngineerId(1L);
        c1.setStatus("稼動中");
        c1.setEndDate(LocalDate.now().minusDays(1)); // 既に終了
        
        Contract c2 = new Contract();
        c2.setId(2L);
        c2.setEngineerId(2L);
        c2.setStatus("稼動中");
        c2.setEndDate(LocalDate.now().plusDays(10)); // 対象
        
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1, c2));

        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e2));

        var result = dashboardService.getSummary(null);

        assertEquals(1, result.getRetiring().size(), "退場予定リストに既に終了した契約が含まれていないこと");
        assertEquals(2L, result.getRetiring().get(0).getId());
    }

    @Test
    void testGetSummary_退場予定チャートは退場予定リストと同じ契約終了日ベースで集計する() {
        Engineer engineer = createEngineer(1L, "Retiring Engineer");
        engineer.setStatus("稼動中");
        when(engineerMapper.selectList(any())).thenReturn(List.of(engineer));

        Contract contract = new Contract();
        contract.setId(1L);
        contract.setEngineerId(1L);
        contract.setStatus("稼動中");
        contract.setEndDate(LocalDate.now().plusDays(10));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(contract));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any())).thenReturn(Collections.emptyList());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(engineer));
        when(engineerSkillMapper.selectTopSkillCandidates(any())).thenReturn(Collections.emptyList());
        when(proposalMapper.selectList(any())).thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);

        assertEquals(List.of(0, 0, 1, 0), result.getCharts().getStatus().getData());
        assertEquals(1, result.getRetiring().size());
        assertEquals(1L, result.getRetiring().get(0).getId());
    }

    @Test
    void testGetSummary_退場予定は要員単位で重複せず他ステータスにも重複計上しない() {
        Engineer engineer = createEngineer(1L, "Retiring Engineer");
        engineer.setStatus("Bench");
        when(engineerMapper.selectList(any())).thenReturn(List.of(engineer));

        Contract later = createContract(1L, "C001", 100, 50, LocalDate.now());
        later.setStatus("稼動中");
        later.setEndDate(LocalDate.now().plusDays(20));
        Contract earlier = createContract(2L, "C002", 100, 50, LocalDate.now());
        earlier.setEngineerId(1L);
        earlier.setStatus("稼動中");
        earlier.setEndDate(LocalDate.now().plusDays(10));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(later, earlier));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any())).thenReturn(Collections.emptyList());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(engineer));
        when(engineerSkillMapper.selectTopSkillCandidates(any())).thenReturn(Collections.emptyList());
        when(proposalMapper.selectList(any())).thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);

        assertEquals(List.of(0, 0, 1, 0), result.getCharts().getStatus().getData());
        assertEquals(1, result.getRetiring().size());
        assertEquals(LocalDate.now().plusDays(10).toString().replace('-', '/'), result.getRetiring().get(0).getDate());
    }

    @Test
    void testGetSummary_トレンド計算() {
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        // 当月・前月ともに実績が該当契約に紐づく前提(共通の集計基準は契約単位)
        Contract c1 = new Contract();
        c1.setId(1L);
        c1.setStatus("稼動中");
        c1.setStartDate(java.time.YearMonth.now().minusMonths(2).atDay(1));
        c1.setEndDate(null);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1));

        WorkRecord currentWr = new WorkRecord();
        currentWr.setContractId(1L);
        currentWr.setWorkMonth(java.time.YearMonth.now().toString());
        currentWr.setBillingAmount(java.math.BigDecimal.valueOf(1200000));
        currentWr.setPaymentAmount(java.math.BigDecimal.valueOf(800000));

        WorkRecord prevWr = new WorkRecord();
        prevWr.setContractId(1L);
        prevWr.setWorkMonth(java.time.YearMonth.now().minusMonths(1).toString());
        prevWr.setBillingAmount(java.math.BigDecimal.valueOf(1000000));
        prevWr.setPaymentAmount(java.math.BigDecimal.valueOf(700000));

        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any())).thenReturn(List.of(currentWr, prevWr));

        var result = dashboardService.getSummary(null);
        assertNotNull(result);
        assertEquals("+20.0%", result.getKpi().getRevenueTrend()); // (120-100)/100 = 20%
        assertEquals("+33.3%", result.getKpi().getProfitTrend()); // (40-30)/30 = 33.33...
        assertNull(result.getKpi().getUtilizationTrend());
    }

    @Test
    void testGetSummary_代表スキル選定と提案数() {
        Engineer e = createEngineer(1L, "Test Engineer");
        e.setStatus("稼動中");
        when(engineerMapper.selectList(any())).thenReturn(List.of(e));
        
        Contract c = createContract(1L, "C001", 1000000, 600000, LocalDate.now().minusDays(10));
        c.setEndDate(LocalDate.now().plusDays(10));
        c.setStatus("稼動中");
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c));
        
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e));

        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setEngineerId(1L);
        skill.setSkillName("Java");
        when(engineerSkillMapper.selectTopSkillCandidates(any())).thenReturn(List.of(skill));

        com.ses.entity.Proposal p1 = new com.ses.entity.Proposal();
        p1.setEngineerId(1L);
        com.ses.entity.Proposal p2 = new com.ses.entity.Proposal();
        p2.setEngineerId(1L);
        when(proposalMapper.selectList(any())).thenReturn(List.of(p1, p2));

        var result = dashboardService.getSummary(null);
        assertNotNull(result.getRetiring());
        assertEquals(1, result.getRetiring().size());
        assertEquals("Java", result.getRetiring().get(0).getSkill());
        assertEquals(2, result.getRetiring().get(0).getProposals());
    }

    @Test
    void testGetSummary_未検収Kpiは0件と1件の境界を直接返す() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "organizationScopeService", organizationScopeService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "acceptanceMapper", acceptanceMapper);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        Contract contract = createContract(77L, "KPI-77", 600000, 300000, LocalDate.now().minusMonths(1));
        contract.setStatus("稼動中");
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(contract));
        when(acceptanceMapper.sumUnacceptedSales(org.mockito.ArgumentMatchers.nullable(List.class)))
                .thenReturn(java.math.BigDecimal.ZERO);
        when(acceptanceMapper.selectAcceptanceDurations(org.mockito.ArgumentMatchers.nullable(List.class)))
                .thenReturn(List.of());

        var zero = dashboardService.getSummary(null);
        assertEquals(0L, zero.getKpi().getUnacceptedSales());
        assertEquals(0.0, zero.getKpi().getAvgAcceptanceDays());

        com.ses.dto.acceptance.AcceptanceDurationRow duration =
                new com.ses.dto.acceptance.AcceptanceDurationRow();
        duration.setSubmittedAt(java.time.LocalDateTime.of(2026, 8, 1, 9, 0));
        duration.setAcceptedAt(java.time.LocalDateTime.of(2026, 8, 3, 9, 0));
        when(acceptanceMapper.sumUnacceptedSales(org.mockito.ArgumentMatchers.nullable(List.class)))
                .thenReturn(new java.math.BigDecimal("600000"));
        when(acceptanceMapper.selectAcceptanceDurations(org.mockito.ArgumentMatchers.nullable(List.class)))
                .thenReturn(List.of(duration));

        var one = dashboardService.getSummary(null);
        assertEquals(600000L, one.getKpi().getUnacceptedSales());
        assertEquals(2.0, one.getKpi().getAvgAcceptanceDays());
    }

    @Test
    void testGetSummary_稼働率の前月比を契約ベースで計算する() {
        // #169: utilizationTrend が常に null で「前月比」ラベルだけ表示されていた。
        // #247: 表示は相対変化率ではなくポイント差。前月は2名中1名稼働(50%)、
        // 当月は2名とも稼働(100%)のため前月比は +50.0pt。
        Engineer e1 = createEngineer(1L, "Engineer 1");
        e1.setStatus("稼動中");
        e1.setCreatedAt(java.time.YearMonth.now().minusMonths(6).atDay(1).atStartOfDay());
        Engineer e2 = createEngineer(2L, "Engineer 2");
        e2.setStatus("稼動中");
        e2.setCreatedAt(java.time.YearMonth.now().minusMonths(6).atDay(1).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1, e2));

        Contract ongoing = createContract(1L, "C001", 1000000, 600000,
                java.time.YearMonth.now().minusMonths(2).atDay(1));
        ongoing.setStatus("稼動中");
        ongoing.setEndDate(null);
        Contract startedThisMonth = createContract(2L, "C002", 500000, 300000,
                java.time.YearMonth.now().atDay(1));
        startedThisMonth.setStatus("稼動中");
        startedThisMonth.setEndDate(null);
        when(contractMapper.selectListForTenant(any(), any()))
                .thenReturn(List.of(ongoing, startedThisMonth));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);

        assertEquals(100.0, result.getKpi().getUtilization());
        assertEquals("+50.0pt", result.getKpi().getUtilizationTrend());
    }

    @Test
    void testGetSummary_前月稼働率が0でもポイント差を出す() {
        // #247: ポイント差は前月0%でも定義できるため出す（相対変化率時代の null 仕様を廃止）。
        // 前月の在籍が0人のときだけ null（下の当月入社のみのケース）。
        Engineer e1 = createEngineer(1L, "Engineer 1");
        e1.setStatus("稼動中");
        e1.setCreatedAt(java.time.YearMonth.now().minusMonths(6).atDay(1).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));

        Contract startedThisMonth = createContract(1L, "C001", 1000000, 600000,
                java.time.YearMonth.now().atDay(1));
        startedThisMonth.setStatus("稼動中");
        startedThisMonth.setEndDate(null);
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(startedThisMonth));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);

        assertEquals(100.0, result.getKpi().getUtilization());
        assertEquals("+100.0pt", result.getKpi().getUtilizationTrend());
    }

    @Test
    void testGetSummary_当月入社の要員は前月の母数に入らない() {
        // #247: 当月入社（登録日・契約開始とも当月）の要員を前月の契約なしとして数えると
        // 前月稼働率が低く出て前月比がプラスに偏る。在籍開始推定で前月母数から外す。
        // 前月は在籍1名・稼働1名(100%)、当月は2名とも稼働(100%)のため前月比は +0.0pt。
        Engineer e1 = createEngineer(1L, "Engineer 1");
        e1.setStatus("稼動中");
        e1.setCreatedAt(java.time.YearMonth.now().minusMonths(6).atDay(1).atStartOfDay());
        Engineer e2 = createEngineer(2L, "Engineer 2");
        e2.setStatus("稼動中");
        e2.setCreatedAt(java.time.YearMonth.now().atDay(1).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1, e2));

        Contract ongoing = createContract(1L, "C001", 1000000, 600000,
                java.time.YearMonth.now().minusMonths(2).atDay(1));
        ongoing.setStatus("稼動中");
        ongoing.setEndDate(null);
        Contract startedThisMonth = createContract(2L, "C002", 500000, 300000,
                java.time.YearMonth.now().atDay(1));
        startedThisMonth.setStatus("稼動中");
        startedThisMonth.setEndDate(null);
        when(contractMapper.selectListForTenant(any(), any()))
                .thenReturn(List.of(ongoing, startedThisMonth));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(Collections.emptyList());

        var result = dashboardService.getSummary(null);

        assertEquals(100.0, result.getKpi().getUtilization());
        assertEquals("+0.0pt", result.getKpi().getUtilizationTrend());
    }

    @Test
    void testGetSummary_HRは未検収金額と平均日数を常に0で返す() {
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "organizationScopeService", organizationScopeService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "acceptanceMapper", acceptanceMapper);
        var authentication = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "hr", "x", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_HR")));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(authentication);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);

        var result = dashboardService.getSummary(null);

        assertEquals(0L, result.getKpi().getUnacceptedSales());
        assertEquals(0.0, result.getKpi().getAvgAcceptanceDays());
        org.mockito.Mockito.verify(acceptanceMapper, org.mockito.Mockito.never())
                .sumUnacceptedSales(org.mockito.ArgumentMatchers.nullable(List.class));
        org.mockito.Mockito.verify(acceptanceMapper, org.mockito.Mockito.never())
                .selectAcceptanceDurations(org.mockito.ArgumentMatchers.nullable(List.class));
    }

    @Test
    void testGetSummary_グラフ年度を変えても当月KPIと退場予定は変わらない() {
        // #168: 過去年度を選ぶとグラフ対象年度末より後に開始した契約が当月KPI・
        // 退場予定リストの母集団から落ち、年度と無関係なはずの値まで変わっていた。
        Engineer e1 = createEngineer(1L, "Engineer 1");
        e1.setStatus("稼動中");
        Engineer e2 = createEngineer(2L, "Engineer 2");
        e2.setStatus("稼動中");
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1, e2));

        Contract ongoing = createContract(1L, "C001", 1000000, 600000,
                java.time.YearMonth.now().minusMonths(2).atDay(1));
        ongoing.setStatus("稼動中");
        ongoing.setEndDate(null);
        Contract retiring = createContract(2L, "C002", 500000, 300000,
                java.time.YearMonth.now().atDay(1));
        retiring.setStatus("稼動中");
        retiring.setEndDate(LocalDate.now().plusDays(10));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(ongoing, retiring));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(Collections.emptyList());
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(e2));
        when(engineerSkillMapper.selectTopSkillCandidates(any())).thenReturn(Collections.emptyList());
        when(proposalMapper.selectList(any())).thenReturn(Collections.emptyList());

        int currentFiscalYear = LocalDate.now().getMonthValue() >= 4
                ? LocalDate.now().getYear() : LocalDate.now().getYear() - 1;
        var pastYear = dashboardService.getSummary(currentFiscalYear - 4);
        var currentYear = dashboardService.getSummary(currentFiscalYear);
        var nextYear = dashboardService.getSummary(currentFiscalYear + 1);

        // 当月KPI（売上・粗利率・前月比）は年度によらず同じ
        assertEquals(1500000L, pastYear.getKpi().getRevenue());
        assertEquals(currentYear.getKpi().getRevenue(), pastYear.getKpi().getRevenue());
        assertEquals(currentYear.getKpi().getRevenue(), nextYear.getKpi().getRevenue());
        assertEquals(currentYear.getKpi().getProfitMargin(), pastYear.getKpi().getProfitMargin());
        assertEquals("+50.0%", pastYear.getKpi().getRevenueTrend());
        assertEquals(currentYear.getKpi().getRevenueTrend(), pastYear.getKpi().getRevenueTrend());
        assertEquals(currentYear.getKpi().getProfitTrend(), pastYear.getKpi().getProfitTrend());
        // 退場予定リストも年度によらず同じ
        assertEquals(1, pastYear.getRetiring().size());
        assertEquals(2L, pastYear.getRetiring().get(0).getId());
        assertEquals(currentYear.getRetiringTotal(), pastYear.getRetiringTotal());
        assertEquals(currentYear.getRetiringTotal(), nextYear.getRetiringTotal());
        // 一方グラフは対象年度の値のまま（過去年度には当月の契約売上は入らない）
        assertTrue(pastYear.getCharts().getRevenue().getSales().stream().allMatch(s -> s == 0L));
    }

    @Test
    void testGetSummary_原価を見られない利用者へ集計粗利を返さない() {
        // #626: 契約ごとの原価を伏せても、月別粗利・粗利率・粗利前月比が残れば原価が復元できる。
        Contract ongoing = createContract(1L, "C001", 1000000, 600000,
                java.time.YearMonth.now().minusMonths(2).atDay(1));
        ongoing.setStatus("稼動中");
        ongoing.setEndDate(null);
        Contract startedThisMonth = createContract(2L, "C002", 500000, 300000,
                java.time.YearMonth.now().atDay(1));
        startedThisMonth.setStatus("稼動中");
        startedThisMonth.setEndDate(null);
        org.mockito.Mockito.lenient().when(engineerMapper.selectList(any()))
                .thenReturn(Collections.emptyList());
        org.mockito.Mockito.lenient().when(contractMapper.selectListForTenant(any(), any()))
                .thenReturn(List.of(ongoing, startedThisMonth));
        org.mockito.Mockito.lenient()
                .when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(Collections.emptyList());

        com.ses.service.security.AuthorizationService authorizationService =
                org.mockito.Mockito.mock(com.ses.service.security.AuthorizationService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                dashboardService, "authorizationService", authorizationService);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                        "hr", "x", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_HR"))));
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        var hidden = dashboardService.getSummary(null);

        assertEquals(1500000L, hidden.getKpi().getRevenue(), "売上は従来どおり見えること");
        assertNull(hidden.getKpi().getProfitMargin());
        assertNull(hidden.getKpi().getProfitTrend());
        assertNull(hidden.getCharts().getRevenue().getProfit());

        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(true);
        var visible = dashboardService.getSummary(null);

        assertEquals(Double.valueOf(40.0), visible.getKpi().getProfitMargin());
        assertNotNull(visible.getKpi().getProfitTrend());
        assertTrue(visible.getCharts().getRevenue().getProfit().contains(600000L));
    }

    @Test
    void testGetSummary_KpiEngineerPopulationIsTenantScoped() {
        // #1407同型: KPI要員母集団は現在tenantに閉じる（見本・他tenant要員の人数混入防止）。
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-kpi");
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(Collections.emptyList());

        dashboardService.getSummary(2026);

        org.mockito.ArgumentCaptor<QueryWrapper<Engineer>> captor =
                org.mockito.ArgumentCaptor.captor();
        verify(engineerMapper).selectList(captor.capture());
        assertTrue(captor.getValue().getSqlSegment().contains("tenant_id"),
                captor.getValue().getSqlSegment());
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue("tenant-kpi"),
                String.valueOf(captor.getValue().getParamNameValuePairs()));
    }
}
