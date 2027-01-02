package com.ses.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ses.dto.analytics.BenchEngineerDto;
import com.ses.dto.analytics.ContractDateRangeDto;
import com.ses.dto.analytics.EngineerCreatedAtDto;
import com.ses.dto.analytics.UtilizationPointDto;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.dto.engineersales.EngineerPrimarySalesDto;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnalyticsServiceImplTest {

    /** Springを起動しないため、LambdaQueryWrapper が使う列名を先に読み込む。他のテストの実行順に頼らない。 */
    @BeforeAll
    static void initTableInfo() {
        for (Class<?> entity : List.of(Engineer.class, Contract.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), entity);
        }
    }

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("tenant-a");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @BeforeEach
    void bridgeTenantAwareContractMocks() {
        lenient().when(contractMapper.selectActiveDateRanges("tenant-a"))
                .thenAnswer(invocation -> contractMapper.selectActiveDateRanges());
        lenient().when(contractMapper.selectListForTenant(any(), org.mockito.ArgumentMatchers.eq("tenant-a")))
                .thenAnswer(invocation -> contractMapper.selectList(null));
    }

    @Mock
    private EngineerMapper engineerMapper;

    @Mock
    private ContractMapper contractMapper;

    @Mock
    private EngineerSkillMapper engineerSkillMapper;

    @Mock
    private EngineerSalesMapper engineerSalesMapper;

    private AnalyticsServiceImpl analyticsService;

    private Engineer createEngineer(Long id, String fullName, String status, LocalDateTime createdAt) {
        Engineer e = new Engineer();
        e.setId(id);
        e.setFullName(fullName);
        e.setStatus(status);
        e.setCreatedAt(createdAt);
        return e;
    }

    private Contract createContract(Long engineerId, String status, LocalDate startDate, LocalDate endDate) {
        Contract c = new Contract();
        c.setEngineerId(engineerId);
        c.setStatus(status);
        c.setStartDate(startDate);
        c.setEndDate(endDate);
        return c;
    }

    private EngineerCreatedAtDto createEngineerProjection(Long id, LocalDateTime createdAt) {
        EngineerCreatedAtDto dto = new EngineerCreatedAtDto();
        dto.setId(id);
        dto.setCreatedAt(createdAt);
        return dto;
    }

    private ContractDateRangeDto createContractRange(Long engineerId, LocalDate startDate, LocalDate endDate) {
        return createContractRange(engineerId, startDate, endDate, "稼動中");
    }

    private ContractDateRangeDto createContractRange(Long engineerId, LocalDate startDate, LocalDate endDate,
                                                     String status) {
        ContractDateRangeDto dto = new ContractDateRangeDto();
        dto.setEngineerId(engineerId);
        dto.setStartDate(startDate);
        dto.setEndDate(endDate);
        dto.setStatus(status);
        return dto;
    }

    @Mock
    private com.ses.service.SystemConfigService systemConfigService;

    private void initService() {
        // forecast.assume-renew は既定値（第2引数）を返すよう stub する
        lenient().when(systemConfigService.getString(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        analyticsService = new AnalyticsServiceImpl(engineerMapper, contractMapper, engineerSkillMapper,
                engineerSalesMapper, systemConfigService, new UtilizationCalcServiceImpl());
    }

    // --- utilizationTrend boundary tests ---

    @Test
    void utilizationTrend_contractStartingExactlyOnMonthEnd_countedAsActiveThatMonth() {
        initService();
        // Current month reference point
        YearMonth targetMonth = YearMonth.from(LocalDate.now());
        LocalDate monthEnd = targetMonth.atEndOfMonth();

        EngineerCreatedAtDto e1 = createEngineerProjection(1L, monthEnd.minusMonths(6).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1));

        // Contract starts exactly on the last day of the target month -> should count as active that month
        ContractDateRangeDto c1 = createContractRange(1L, monthEnd, null);
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(c1));

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(1);
        assertEquals(1, result.size());
        UtilizationPointDto point = result.get(0);
        assertEquals(1, point.getActiveCount());
        assertEquals(1, point.getTotalCount());
        assertEquals(0, point.getBenchCount());
        assertEquals(100.0, point.getUtilizationRate());
    }

    @Test
    void utilizationTrend_contractEndingExactlyOnMonthEnd_stillActiveThatMonth_excludedNextMonth() {
        initService();
        YearMonth currentMonth = YearMonth.from(LocalDate.now());
        YearMonth previousMonth = currentMonth.minusMonths(1);
        LocalDate previousMonthEnd = previousMonth.atEndOfMonth();

        EngineerCreatedAtDto e1 = createEngineerProjection(1L, previousMonthEnd.minusMonths(6).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1));

        // Contract ends exactly on the last day of the previous month.
        ContractDateRangeDto c1 = createContractRange(1L, previousMonthEnd.minusMonths(3), previousMonthEnd);
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(c1));

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(2);
        assertEquals(2, result.size());

        UtilizationPointDto previousMonthPoint = result.get(0);
        assertEquals(previousMonth.toString(), previousMonthPoint.getYearMonth());
        assertEquals(1, previousMonthPoint.getActiveCount(), "終了日が月末と同日の契約はその月は稼動扱いとする");

        UtilizationPointDto currentMonthPoint = result.get(1);
        assertEquals(currentMonth.toString(), currentMonthPoint.getYearMonth());
        assertEquals(0, currentMonthPoint.getActiveCount(), "契約終了月の翌月からは非稼動扱いとする");
    }

    @Test
    void utilizationTrend_登録日が契約開始より後でも過去月の在籍数に数える() {
        initService();
        YearMonth currentMonth = YearMonth.from(LocalDate.now());
        // データ移行・一括登録を想定: 要員1は当月に登録されたが、6ヶ月前から4ヶ月前まで契約で稼働していた。
        // 要員2も当月登録で契約は無い（過去月の在籍数には入らない）。
        EngineerCreatedAtDto e1 = createEngineerProjection(1L, LocalDate.now().atStartOfDay());
        EngineerCreatedAtDto e2 = createEngineerProjection(2L, LocalDate.now().atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1, e2));

        ContractDateRangeDto c1 = createContractRange(1L,
                currentMonth.minusMonths(6).atDay(1), currentMonth.minusMonths(4).atEndOfMonth());
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(c1));

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(7);
        assertEquals(7, result.size());

        // 契約期間中（6〜4ヶ月前）: 在籍1・稼働1・待機0・稼働率100%
        for (int i = 0; i <= 2; i++) {
            UtilizationPointDto point = result.get(i);
            assertEquals(1, point.getTotalCount(), point.getYearMonth());
            assertEquals(1, point.getActiveCount(), point.getYearMonth());
            assertEquals(0, point.getBenchCount(), point.getYearMonth());
            assertEquals(100.0, point.getUtilizationRate(), point.getYearMonth());
        }
        // 契約終了後〜前月（3〜1ヶ月前）: 在籍1・稼働0・待機1・稼働率0%
        for (int i = 3; i <= 5; i++) {
            UtilizationPointDto point = result.get(i);
            assertEquals(1, point.getTotalCount(), point.getYearMonth());
            assertEquals(0, point.getActiveCount(), point.getYearMonth());
            assertEquals(1, point.getBenchCount(), point.getYearMonth());
            assertEquals(0.0, point.getUtilizationRate(), point.getYearMonth());
        }
        // 当月: 要員2も在籍に加わり在籍2・稼働0・待機2
        UtilizationPointDto current = result.get(6);
        assertEquals(currentMonth.toString(), current.getYearMonth());
        assertEquals(2, current.getTotalCount());
        assertEquals(0, current.getActiveCount());
        assertEquals(2, current.getBenchCount());
        assertEquals(0.0, current.getUtilizationRate());
    }

    @Test
    void utilizationTrend_要員行が無い契約は稼働数が在籍数を上回らない() {
        initService();
        YearMonth currentMonth = YearMonth.from(LocalDate.now());
        EngineerCreatedAtDto e1 = createEngineerProjection(1L, currentMonth.minusMonths(6).atDay(1).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1));

        // 要員1の契約と、要員行が存在しない要員999の契約
        ContractDateRangeDto c1 = createContractRange(1L, currentMonth.minusMonths(6).atDay(1), null);
        ContractDateRangeDto orphan = createContractRange(999L, currentMonth.minusMonths(6).atDay(1), null);
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(c1, orphan));

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(3);
        for (UtilizationPointDto point : result) {
            assertEquals(1, point.getTotalCount(), point.getYearMonth());
            assertEquals(1, point.getActiveCount(), point.getYearMonth());
            assertTrue(point.getActiveCount() <= point.getTotalCount(), point.getYearMonth());
            assertEquals(100.0, point.getUtilizationRate(), point.getYearMonth());
        }
    }

    @Test
    void utilizationTrend_zeroEngineers_utilizationRateIsNullNoDivideByZero() {
        initService();
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(contractMapper.selectActiveDateRanges()).thenReturn(Collections.emptyList());

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(3);
        assertEquals(3, result.size());
        for (UtilizationPointDto point : result) {
            assertEquals(0, point.getTotalCount());
            assertEquals(0, point.getActiveCount());
            assertEquals(0, point.getBenchCount());
            assertNull(point.getUtilizationRate());
        }
    }

    @Test
    void utilizationTrend_singleFetchOfEngineersAndContracts() {
        initService();
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(Collections.emptyList());
        when(contractMapper.selectActiveDateRanges()).thenReturn(Collections.emptyList());

        analyticsService.utilizationTrend(12);

        org.mockito.Mockito.verify(engineerMapper, org.mockito.Mockito.times(1)).selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(contractMapper, org.mockito.Mockito.times(1)).selectActiveDateRanges();
    }

    @Test
    void utilizationTrend_月途中で終わる契約は当月稼働に数え準備中契約は数えない() {
        // #247: 旧独自判定は「月末時点で有効」だったため、月途中で終わる契約は
        // 当月でも非稼働になっていた。UtilizationCalcService（月内に1日でも有効）へ委ねる。
        // 準備中は将来月の見込みにだけ数え、当月の実績には数えない。
        initService();
        YearMonth currentMonth = YearMonth.from(LocalDate.now());
        EngineerCreatedAtDto e1 = createEngineerProjection(1L, currentMonth.minusMonths(6).atDay(1).atStartOfDay());
        EngineerCreatedAtDto e2 = createEngineerProjection(2L, currentMonth.minusMonths(6).atDay(1).atStartOfDay());
        EngineerCreatedAtDto e3 = createEngineerProjection(3L, currentMonth.minusMonths(6).atDay(1).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1, e2, e3));

        // 要員1: 当月の途中で終了（終了ステータス）。要員2: 準備中。要員3: 契約なし。
        ContractDateRangeDto endedMidMonth = createContractRange(1L,
                currentMonth.minusMonths(3).atDay(1), currentMonth.atDay(1), "終了");
        ContractDateRangeDto preparing = createContractRange(2L,
                currentMonth.atDay(1), currentMonth.plusMonths(2).atEndOfMonth(), "準備中");
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(endedMidMonth, preparing));

        UtilizationPointDto current = analyticsService.utilizationTrend(1).get(0);
        assertEquals(3, current.getTotalCount());
        assertEquals(1, current.getActiveCount());
        assertEquals(2, current.getBenchCount());
        assertEquals(33.3, current.getUtilizationRate());

        // 同じ母集団・契約で共通基準を直接計算した値（ダッシュボード当月値）と一致する
        List<Engineer> engineers = List.of(1L, 2L, 3L).stream().map(id -> {
            Engineer e = new Engineer();
            e.setId(id);
            return e;
        }).toList();
        java.util.Map<Long, List<Contract>> contractsByEngineer = java.util.Map.of(
                1L, List.of(createContract(1L, "終了", currentMonth.minusMonths(3).atDay(1), currentMonth.atDay(1))),
                2L, List.of(createContract(2L, "準備中", currentMonth.atDay(1),
                        currentMonth.plusMonths(2).atEndOfMonth())));
        var snapshot = new UtilizationCalcServiceImpl().calc(currentMonth, engineers, contractsByEngineer, true);
        assertEquals(snapshot.getWorkingCount(), current.getActiveCount());
        assertEquals(snapshot.getUtilizationRate(), current.getUtilizationRate());
    }

    @Test
    void utilizationTrend_自動更新契約はassumeRenew設定に従う() {
        // #247: forecast.assume-renew=true では、終了日を過ぎた自動更新契約（稼動中）は
        // 更新継続とみなして稼働に数える（ダッシュボード・FR-07と同じ）。
        initService();
        YearMonth currentMonth = YearMonth.from(LocalDate.now());
        EngineerCreatedAtDto e1 = createEngineerProjection(1L, currentMonth.minusMonths(6).atDay(1).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString())).thenReturn(List.of(e1));

        ContractDateRangeDto autoRenew = createContractRange(1L,
                currentMonth.minusMonths(6).atDay(1), currentMonth.minusMonths(1).atEndOfMonth(), "稼動中");
        autoRenew.setAutoRenew(1);
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(autoRenew));

        UtilizationPointDto current = analyticsService.utilizationTrend(1).get(0);
        assertEquals(1, current.getActiveCount());
        assertEquals(100.0, current.getUtilizationRate());
    }

    // --- benchList tests ---

    @Test
    void benchList_engineerWithPastContract_benchDaysCalculatedFromLastEndDate() {
        initService();
        LocalDate endDate = LocalDate.now().minusDays(45);
        Engineer bench1 = createEngineer(1L, "Bench Eng", "Bench", LocalDate.now().minusYears(1).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(bench1));

        Contract oldContract = createContract(1L, "終了", endDate.minusMonths(6), endDate);
        when(contractMapper.selectList(any())).thenReturn(List.of(oldContract));
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());
        lenient().when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(1, result.size());
        BenchEngineerDto dto = result.get(0);
        assertEquals(45, dto.getBenchDays());
        assertTrue(dto.getSkillNames().isEmpty());
    }

    @Test
    void benchList_engineerWithoutAnyContract_fallsBackToCreatedAt() {
        initService();
        LocalDate createdDate = LocalDate.now().minusDays(10);
        Engineer bench1 = createEngineer(2L, "New Bench Eng", "Bench", createdDate.atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(bench1));
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());
        lenient().when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(1, result.size());
        assertEquals(10, result.get(0).getBenchDays());
    }

    @Test
    void benchList_sortedByBenchDaysDescending() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "Bench", LocalDate.now().minusDays(5).atStartOfDay());
        Engineer e2 = createEngineer(2L, "Eng2", "Bench", LocalDate.now().minusDays(100).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1, e2));
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());
        lenient().when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(2, result.size());
        assertEquals(2L, result.get(0).getEngineerId());
        assertEquals(1L, result.get(1).getEngineerId());
    }

    @Test
    void benchList_initialが設定される_未設定時は氏名の先頭1文字() {
        initService();
        Engineer withInitial = createEngineer(1L, "山田太郎", "Bench", LocalDate.now().minusDays(1).atStartOfDay());
        withInitial.setInitialName("Y.T");
        Engineer withoutInitial = createEngineer(2L, "佐藤花子", "Bench", LocalDate.now().minusDays(1).atStartOfDay());
        withoutInitial.setInitialName("  ");
        when(engineerMapper.selectList(any())).thenReturn(List.of(withInitial, withoutInitial));
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());
        lenient().when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(2, result.size());
        java.util.Map<Long, String> initialById = result.stream()
                .collect(java.util.stream.Collectors.toMap(BenchEngineerDto::getEngineerId, BenchEngineerDto::getInitial));
        assertEquals("Y.T", initialById.get(1L));
        assertEquals("佐", initialById.get(2L));
    }

    @Test
    void benchList_empty_returnsEmptyList() {
        initService();
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertTrue(result.isEmpty());
    }

    @Test
    void benchList_expectedUnitPriceAndAvailableDatePropagated() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "Bench", LocalDate.now().minusDays(1).atStartOfDay());
        e1.setExpectedUnitPrice(BigDecimal.valueOf(650000));
        e1.setAvailableDate(LocalDate.of(2026, 8, 1));
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());
        lenient().when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(Collections.emptyList());

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(1, result.size());
        assertEquals(BigDecimal.valueOf(650000), result.get(0).getExpectedUnitPrice());
        assertEquals(LocalDate.of(2026, 8, 1), result.get(0).getAvailableDate());
    }

    @Test
    void benchList_primarySalesPropagated() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "Bench", LocalDate.now().minusDays(1).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));
        when(contractMapper.selectList(any())).thenReturn(Collections.emptyList());
        lenient().when(engineerSkillMapper.selectDetailByEngineerId(anyLong())).thenReturn(Collections.emptyList());

        EngineerPrimarySalesDto salesDto = new EngineerPrimarySalesDto();
        salesDto.setEngineerId(1L);
        salesDto.setSalesUserId(100L);
        salesDto.setSalesUserName("山田営業");
        when(engineerSalesMapper.selectActivePrimaryByEngineerIds(any())).thenReturn(List.of(salesDto));

        List<BenchEngineerDto> result = analyticsService.benchList();
        assertEquals(1, result.size());
        assertEquals(100L, result.get(0).getPrimarySalesUserId());
        assertEquals("山田営業", result.get(0).getPrimarySalesUserName());
    }

    // --- getAvailabilityTimeline tests ---
    @Test
    void getAvailabilityTimeline_generatesCorrectTimelineBars() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "稼動中", LocalDate.now().minusDays(10).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));

        Contract c1 = createContract(1L, "稼動中", LocalDate.now().minusDays(10), LocalDate.now().plusDays(10));
        c1.setId(100L);
        when(contractMapper.selectList(any())).thenReturn(List.of(c1));
        when(systemConfigService.getInt(any(), any(Integer.class))).thenReturn(30);

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline(YearMonth.now().minusMonths(1).toString(), YearMonth.now().plusMonths(2).toString(), null, null);
        
        assertEquals(1, result.getEngineers().size());
        com.ses.dto.analytics.EngineerTimelineDto edto = result.getEngineers().get(0);
        assertEquals(1L, edto.getId());
        assertTrue(edto.isEndingSoon(), "End date within 30 days and no next contract should be endingSoon");

        assertEquals(2, edto.getBars().size(), "Should have contracted bar and available bar");
        assertEquals("contracted", edto.getBars().get(0).getType());
        assertEquals("available", edto.getBars().get(1).getType());
        assertEquals(c1.getEndDate().plusDays(1), edto.getBars().get(1).getStart());
    }

    @Test
    void getAvailabilityTimeline_noEndDate_isNotEndingSoon() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "稼動中", LocalDate.now().minusDays(10).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));

        Contract c1 = createContract(1L, "稼動中", LocalDate.now().minusDays(10), null);
        c1.setId(100L);
        when(contractMapper.selectList(any())).thenReturn(List.of(c1));
        when(systemConfigService.getInt(any(), any(Integer.class))).thenReturn(30);

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline(YearMonth.now().minusMonths(1).toString(), YearMonth.now().plusMonths(2).toString(), null, null);
        
        com.ses.dto.analytics.EngineerTimelineDto edto = result.getEngineers().get(0);
        org.junit.jupiter.api.Assertions.assertFalse(edto.isEndingSoon(), "No end date should not trigger endingSoon");
        assertEquals(1, edto.getBars().size(), "Only contracted bar since no end date");
        assertEquals("contracted", edto.getBars().get(0).getType());
    }

    @Test
    void getAvailabilityTimeline_hasRenewedContract_isNotEndingSoon() {
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "稼動中", LocalDate.now().minusDays(10).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));

        Contract c1 = createContract(1L, "稼動中", LocalDate.now().minusDays(10), LocalDate.now().plusDays(10));
        c1.setId(100L);
        
        Contract c2 = createContract(1L, "準備中", LocalDate.now().plusDays(11), LocalDate.now().plusDays(40));
        c2.setId(101L);
        c2.setRenewedFromContractId(100L);

        when(contractMapper.selectList(any())).thenReturn(List.of(c1, c2));
        when(systemConfigService.getInt(any(), any(Integer.class))).thenReturn(30);

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline(YearMonth.now().minusMonths(1).toString(), YearMonth.now().plusMonths(2).toString(), null, null);
        
        com.ses.dto.analytics.EngineerTimelineDto edto = result.getEngineers().get(0);
        org.junit.jupiter.api.Assertions.assertFalse(edto.isEndingSoon(), "Has next contract, so not endingSoon");
    }


    @Test
    void getAvailabilityTimeline_準備中契約は稼働予定として出し今日までは空きにする() {
        // 開始日を過ぎても準備中なら当月の稼働に数えない（UtilizationCalcService と同じ）。空きと重ねない。
        initService();
        Engineer e1 = createEngineer(1L, "Eng1", "稼動中", LocalDate.now().minusDays(30).atStartOfDay());
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1));
        Contract c1 = createContract(1L, "準備中", LocalDate.now().minusDays(5), LocalDate.now().plusMonths(3));
        c1.setId(100L);
        when(contractMapper.selectList(any())).thenReturn(List.of(c1));
        when(systemConfigService.getInt(any(), any(Integer.class))).thenReturn(30);

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline(
                YearMonth.now().minusMonths(1).toString(), YearMonth.now().plusMonths(5).toString(), null, null);

        com.ses.dto.analytics.EngineerTimelineDto edto = result.getEngineers().get(0);
        assertEquals("planned", edto.getBars().get(0).getType());
        assertEquals(LocalDate.now().plusDays(1), edto.getBars().get(0).getStart());
        assertEquals("available", edto.getBars().get(1).getType());
        assertEquals(LocalDate.now(), edto.getBars().get(1).getStart());
        assertEquals(LocalDate.now(), edto.getBars().get(1).getEnd(), "空きは稼働予定の前日まで");
        assertEquals(c1.getEndDate().plusDays(1), edto.getBars().get(2).getStart(), "契約終了後は再び空き");
        // SQL側のstatus絞り込みにも準備中が含まれること（mockは絞り込みを実行しないため条件を直接見る）
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper> captor =
                org.mockito.ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        org.mockito.Mockito.verify(contractMapper).selectListForTenant(captor.capture(),
                org.mockito.ArgumentMatchers.eq("tenant-a"));
        // in() の値はCollectionとして保持される。paramNameValuePairsはsqlSegment生成時に
        // 埋まるため、先に生成してから平坦化して含まれるか見る
        captor.getValue().getSqlSegment();
        assertTrue(captor.getValue().getParamNameValuePairs().values().stream()
                        .flatMap(v -> v instanceof java.util.Collection<?> c ? c.stream()
                                : java.util.stream.Stream.of(v))
                        .anyMatch("準備中"::equals),
                "契約取得クエリのstatus条件に準備中が含まれる");
    }

    @Test
    void getAvailabilityTimeline_開始月が終了月より後は入力エラー() {
        initService();
        com.ses.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> analyticsService.getAvailabilityTimeline("2027-05", "2026-12", null, null));
        assertEquals(400, ex.getCode());
        assertEquals("error.availability.invalidPeriod", ex.getMessageKey());
    }

    @Test
    void getAvailabilityTimeline_開始月と終了月が同じ月は正常() {
        initService();
        when(engineerMapper.selectList(any())).thenReturn(Collections.emptyList());

        com.ses.dto.analytics.AvailabilityTimelineDto result =
                analyticsService.getAvailabilityTimeline("2026-12", "2026-12", null, null);
        assertTrue(result.getEngineers().isEmpty());
    }

    @Test
    void utilizationTrend_スコープ外と当月の削除済み要員は母集団に入らない() {
        initService();
        YearMonth current = YearMonth.from(LocalDate.now());
        EngineerCreatedAtDto inScope = createEngineerProjection(1L, current.minusMonths(6).atDay(1).atStartOfDay());
        EngineerCreatedAtDto outOfScope = createEngineerProjection(2L, current.minusMonths(6).atDay(1).atStartOfDay());
        EngineerCreatedAtDto deleted = createEngineerProjection(3L, current.minusMonths(6).atDay(1).atStartOfDay());
        deleted.setDeletedFlag(1);
        deleted.setUpdatedAt(LocalDateTime.now());
        when(engineerMapper.selectCreatedAtOnly(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(List.of(inScope, outOfScope, deleted));
        when(contractMapper.selectActiveDateRanges()).thenReturn(List.of(
                createContractRange(1L, current.minusMonths(3).atDay(1), null),
                createContractRange(2L, current.minusMonths(3).atDay(1), null),
                createContractRange(3L, current.minusMonths(3).atDay(1), null)));
        com.ses.service.security.DataScopeService dataScope =
                org.mockito.Mockito.mock(com.ses.service.security.DataScopeService.class);
        when(dataScope.isScoped()).thenReturn(true);
        when(dataScope.allowedEngineerIds(any())).thenReturn(java.util.Set.of(1L, 3L));
        org.springframework.test.util.ReflectionTestUtils.setField(analyticsService, "dataScopeService", dataScope);

        List<UtilizationPointDto> result = analyticsService.utilizationTrend(1);

        assertEquals(1, result.size());
        assertEquals(1, result.get(0).getTotalCount());
        assertEquals(1, result.get(0).getActiveCount());
    }
}
