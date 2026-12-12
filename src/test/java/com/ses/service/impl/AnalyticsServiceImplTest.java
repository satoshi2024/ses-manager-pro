package com.ses.service.impl;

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
import org.junit.jupiter.api.Test;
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
        ContractDateRangeDto dto = new ContractDateRangeDto();
        dto.setEngineerId(engineerId);
        dto.setStartDate(startDate);
        dto.setEndDate(endDate);
        return dto;
    }

    @Mock
    private com.ses.service.SystemConfigService systemConfigService;

    private void initService() {
        analyticsService = new AnalyticsServiceImpl(engineerMapper, contractMapper, engineerSkillMapper, engineerSalesMapper, systemConfigService);
    }

    // --- utilizationTrend boundary tests ---

    @Test
    void utilizationTrend_contractStartingExactlyOnMonthEnd_countedAsActiveThatMonth() {
        initService();
        // Current month reference point
        YearMonth targetMonth = YearMonth.from(LocalDate.now());
        LocalDate monthEnd = targetMonth.atEndOfMonth();

        EngineerCreatedAtDto e1 = createEngineerProjection(1L, monthEnd.minusMonths(6).atStartOfDay());
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(List.of(e1));

        // Contract starts exactly on the last day of the target month -> should count as active that month
        // (稼動中/終了ステータスの絞り込みはSQL側で行うため、このプロジェクションはstatusを持たない)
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
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(List.of(e1));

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
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(List.of(e1, e2));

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
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(List.of(e1));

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
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(Collections.emptyList());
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
        when(engineerMapper.selectCreatedAtOnly()).thenReturn(Collections.emptyList());
        when(contractMapper.selectActiveDateRanges()).thenReturn(Collections.emptyList());

        analyticsService.utilizationTrend(12);

        org.mockito.Mockito.verify(engineerMapper, org.mockito.Mockito.times(1)).selectCreatedAtOnly();
        org.mockito.Mockito.verify(contractMapper, org.mockito.Mockito.times(1)).selectActiveDateRanges();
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

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline("2026-07", "2026-12", null, null);
        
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

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline("2026-07", "2026-12", null, null);
        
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

        com.ses.dto.analytics.AvailabilityTimelineDto result = analyticsService.getAvailabilityTimeline("2026-07", "2026-12", null, null);
        
        com.ses.dto.analytics.EngineerTimelineDto edto = result.getEngineers().get(0);
        org.junit.jupiter.api.Assertions.assertFalse(edto.isEndingSoon(), "Has next contract, so not endingSoon");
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
}
