package com.ses.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.dashboard.DashboardSummaryDto;
import com.ses.dto.dashboard.UtilizationForecastDto;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.dto.report.ReportGenerationCommand;
import com.ses.dto.report.ReportGenerationResult;
import com.ses.dto.report.ReportRecipientPreviewResult;
import com.ses.entity.ReportRun;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.ReportSectionAttempt;
import com.ses.entity.ReportSectionSnapshot;
import com.ses.entity.ReportTemplateVersion;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ReportRunMapper;
import com.ses.mapper.ReportSectionAttemptMapper;
import com.ses.mapper.ReportSectionSnapshotMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DashboardService;
import com.ses.service.InvoiceService;
import com.ses.service.ManagementAccountingService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.SystemConfigService;
import com.ses.service.UtilizationCalcService;
import com.ses.service.UtilizationForecastService;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.billing.CashFlowForecastService;
import com.ses.service.report.ReportRecipientPreviewService;
import com.ses.service.report.impl.ReportSnapshotServiceImpl;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** run×section冪等性、月末境界、速報/確定ゲートを固定する。 */
class ReportSnapshotServiceImplTest {

    private ReportTemplateVersionMapper templateVersionMapper;
    private ReportRunMapper runMapper;
    private ReportSectionAttemptMapper sectionAttemptMapper;
    private ReportSectionSnapshotMapper sectionMapper;
    private DashboardService dashboardService;
    private MonthlyClosingService monthlyClosingService;
    private ReportRecipientPreviewService recipientPreviewService;
    private OrganizationScopeService scopeService;
    private SysUserMapper userMapper;
    private UtilizationCalcService utilizationCalcService;
    private UtilizationForecastService utilizationService;
    private EngineerMapper engineerMapper;
    private ContractMapper contractMapper;
    private SystemConfigService systemConfigService;
    private AccountingTimezoneResolver timezoneResolver;
    private ReportSnapshotServiceImpl service;
    private ReportRun currentRun;
    private final Map<String, ReportSectionSnapshot> snapshots = new HashMap<>();

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        templateVersionMapper = mock(ReportTemplateVersionMapper.class);
        runMapper = mock(ReportRunMapper.class);
        sectionAttemptMapper = mock(ReportSectionAttemptMapper.class);
        sectionMapper = mock(ReportSectionSnapshotMapper.class);
        userMapper = mock(SysUserMapper.class);
        scopeService = mock(OrganizationScopeService.class);
        monthlyClosingService = mock(MonthlyClosingService.class);
        dashboardService = mock(DashboardService.class);
        utilizationCalcService = mock(UtilizationCalcService.class);
        utilizationService = mock(UtilizationForecastService.class);
        engineerMapper = mock(EngineerMapper.class);
        contractMapper = mock(ContractMapper.class);
        systemConfigService = mock(SystemConfigService.class);
        timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("default")).thenReturn(java.time.ZoneId.of("Asia/Tokyo"));
        when(timezoneResolver.now("default")).thenReturn(java.time.LocalDateTime.of(2026, 8, 31, 12, 0));
        CashFlowForecastService cashFlowService = mock(CashFlowForecastService.class);
        ManagementAccountingService accountingService = mock(ManagementAccountingService.class);
        InvoiceService invoiceService = mock(InvoiceService.class);
        recipientPreviewService = mock(ReportRecipientPreviewService.class);

        service = new ReportSnapshotServiceImpl(templateVersionMapper, runMapper, sectionAttemptMapper, sectionMapper,
                userMapper, scopeService, monthlyClosingService, dashboardService, utilizationCalcService,
                utilizationService, engineerMapper, contractMapper, systemConfigService, cashFlowService,
                accountingService, invoiceService, new ObjectMapper(), recipientPreviewService, timezoneResolver);

        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setTemplateId(2L);
        version.setStatus("PUBLISHED");
        version.setSectionConfigJson("{\"sections\":[\"sales\"]}");
        when(templateVersionMapper.selectOne(any())).thenReturn(version);
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(false);
        when(recipientPreviewService.preview(3L, YearMonth.of(2026, 8)))
                .thenReturn(new ReportRecipientPreviewResult("preview-1", "APPROVED_SCOPE_CHECKED",
                        null, List.of()));
        DashboardSummaryDto.KpiDto kpi = DashboardSummaryDto.KpiDto.builder()
                .revenue(123_456L).profitMargin(25.0).build();
        // 実物のdashboardは4月始まりの年度chartで、機械可読なyearMonthsを併せて返す（#1214）。
        java.util.List<YearMonth> fiscalMonths = IntStream.range(0, 12)
                .mapToObj(i -> YearMonth.of(2026, 4).plusMonths(i)).toList();
        DashboardSummaryDto.RevenueChartDto revenue = DashboardSummaryDto.RevenueChartDto.builder()
                .labels(fiscalMonths.stream().map(ym -> ym.getMonthValue() + "月").toList())
                .yearMonths(fiscalMonths.stream().map(YearMonth::toString).toList())
                .sales(fiscalMonths.stream().map(ym -> ym.getMonthValue() == 8 ? 123_456L : 0L).toList())
                .profit(fiscalMonths.stream().map(ym -> ym.getMonthValue() == 8 ? 30_000L : 0L).toList())
                .isActual(fiscalMonths.stream().map(ym -> ym.isBefore(YearMonth.of(2026, 9))).toList())
                .forecast(fiscalMonths.stream().map(ym -> ym.getMonthValue() == 8 ? 123_456L : 0L).toList())
                .build();
        when(dashboardService.getSummary(anyInt())).thenReturn(
                DashboardSummaryDto.builder().kpi(kpi)
                        .charts(DashboardSummaryDto.ChartsDto.builder().revenue(revenue).build()).build());

        when(runMapper.selectOne(any())).thenAnswer(invocation -> currentRun);
        doAnswer(invocation -> {
            currentRun = invocation.getArgument(0);
            currentRun.setId(10L);
            return 1;
        }).when(runMapper).insert(any(ReportRun.class));
        when(runMapper.update(any(ReportRun.class), any())).thenReturn(1);
        when(sectionMapper.selectOne(any())).thenAnswer(invocation -> snapshots.values().stream()
                .findFirst().orElse(null));
        doAnswer(invocation -> {
            ReportSectionSnapshot snapshot = invocation.getArgument(0);
            snapshot.setId((long) snapshots.size() + 1);
            snapshots.put(snapshot.getSectionKey(), snapshot);
            return 1;
        }).when(sectionMapper).insert(any(ReportSectionSnapshot.class));
        when(sectionMapper.update(any(ReportSectionSnapshot.class), any())).thenReturn(1);
        when(sectionMapper.selectList(any())).thenAnswer(invocation -> new ArrayList<>(snapshots.values()));

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("1", "N/A",
                        List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 月末runは対象期間とAsiaTokyoを保存し同一retryでsnapshotを重複生成しない() {
        ReportGenerationCommand command = ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1");

        ReportGenerationResult first = service.generate(command);
        ReportGenerationResult retry = service.generate(command);

        assertThat(first.getRun().getPeriodFrom()).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(first.getRun().getPeriodTo()).isEqualTo(LocalDate.of(2026, 8, 31));
        assertThat(first.getRun().getTimezoneId()).isEqualTo("Asia/Tokyo");
        assertThat(first.getRun().getCutoffKind()).isEqualTo("GENERATED_AT");
        assertThat(first.getSections()).singleElement().satisfies(section -> {
            assertThat(section.getConfirmation()).isEqualTo("速報");
            assertThat(section.getValueJson()).contains("123456");
            assertThat(section.getSnapshotHash()).isNotBlank();
        });
        assertThat(retry.isReused()).isTrue();
        verify(sectionMapper).insert(any(ReportSectionSnapshot.class));
    }

    @Test
    void 定期runは同一schedule対象月で最初のcutoffを固定し締め後の引き継ぎでも確定runを作らない() {
        authorizeSystemPrincipalAdmin();

        ReportGenerationResult first = generateScheduled("速報");
        // 速報を配布した後、completion前に月次締めが確定し、引き継ぎ/retryは「確定」を要求する。
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(true);
        ReportGenerationResult takeover = generateScheduled("確定");

        assertThat(first.getRun().getCutoffKind()).isEqualTo("GENERATED_AT");
        assertThat(takeover.isReused()).as("同じ論理runの速報runを再利用する").isTrue();
        assertThat(takeover.getRun().getId()).isEqualTo(first.getRun().getId());
        assertThat(takeover.getRun().getCutoffKind()).isEqualTo("GENERATED_AT");
        assertThat(takeover.getRun().getRunKey()).isEqualTo(first.getRun().getRunKey());
        verify(runMapper, times(1)).insert(any(ReportRun.class));

        // 定期runのキーはscheduleに属し、同じtemplate版・対象月・cutoff・scopeの手動生成とは共有しない。
        currentRun = null;
        snapshots.clear();
        ReportGenerationResult manual = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1"));
        assertThat(manual.getRun().getRunKey()).startsWith("report:2026-08:")
                .isNotEqualTo(first.getRun().getRunKey());
    }

    @Test
    void 定期runの未完了runを締め後にretryしても固定した速報cutoffでsectionを作り直す() {
        authorizeSystemPrincipalAdmin();
        DashboardSummaryDto summary = dashboardService.getSummary(2026);
        when(dashboardService.getSummary(anyInt()))
                .thenThrow(new IllegalStateException("source failure"))
                .thenReturn(summary);

        ReportGenerationResult partial = generateScheduled("速報");
        // mockのrunMapperは同じrun objectを返すため、retry前に状態を確認する。
        assertThat(partial.getRun().getStatus()).isEqualTo("PARTIAL");
        Long partialRunId = partial.getRun().getId();
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(true);
        ReportGenerationResult retried = generateScheduled("確定");

        assertThat(retried.isReused()).isFalse();
        assertThat(retried.getRun().getId()).isEqualTo(partialRunId);
        assertThat(retried.getRun().getStatus()).isEqualTo("SUCCEEDED");
        assertThat(retried.getRun().getCutoffKind()).isEqualTo("GENERATED_AT");
        assertThat(retried.getSections()).singleElement().satisfies(section -> {
            assertThat(section.getSectionStatus()).isEqualTo("SUCCEEDED");
            assertThat(section.getConfirmation()).as("要求cutoff（確定）ではなく固定cutoffで作る").isEqualTo("速報");
        });
        verify(runMapper, times(1)).insert(any(ReportRun.class));
    }

    /** schedulerと同じsystem主体（principal=管理者id 1）で定期runを生成する。 */
    private ReportGenerationResult generateScheduled(String cutoff) {
        return ExecutionActorContext.runAsSystem("report-cutoff-pin-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), cutoff, 5L, 1L)));
    }

    private void authorizeSystemPrincipalAdmin() {
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setRole("管理者");
        admin.setStatus(1);
        when(userMapper.selectByIdAndTenant(1L, "default")).thenReturn(admin);
    }

    @Test
    void 確定版は月次締め未完了なら生成しない() {
        assertThatThrownBy(() -> service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "確定", "preview-1")))
                .hasMessageContaining("error.managementReport.closingRequired");
    }

    @Test
    void section失敗はpartialになり配布可能な成功runにしない() {
        ReportTemplateVersion version = templateVersionMapper.selectOne(any());
        version.setSectionConfigJson("{\"sections\":[\"sales\",\"gross-profit\"]}");
        reset(dashboardService);
        when(dashboardService.getSummary(anyInt())).thenThrow(new IllegalStateException("source failure"));
        // この呼出は新規runの初回生成なので、全sectionが未作成であることを明示する。
        when(sectionMapper.selectOne(any())).thenReturn(null);

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1"));

        assertThat(result.getRun().getStatus()).isEqualTo("PARTIAL");
        assertThat(result.getSections()).hasSize(2)
                .allSatisfy(section -> assertThat(section.getSectionStatus()).isEqualTo("FAILED"));
        assertThat(result.getRun().getFailureCode()).isEqualTo("SECTION_FAILED");
    }

    @Test
    void section再試行は現在行を更新しても過去attemptを追記保持する() {
        when(dashboardService.getSummary(anyInt())).thenThrow(new IllegalStateException("source failure"));

        ReportGenerationCommand command = ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1");
        service.generate(command);
        service.generate(command);

        ArgumentCaptor<ReportSectionAttempt> captor = ArgumentCaptor.forClass(ReportSectionAttempt.class);
        verify(sectionAttemptMapper, times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(ReportSectionAttempt::getAttemptNo)
                .containsExactly(1, 2);
        assertThat(captor.getAllValues()).extracting(ReportSectionAttempt::getSectionStatus)
                .containsOnly("FAILED");
    }

    @Test
    void 明示再生成は元runと別runになり親runを記録する() {
        currentRun = null;
        when(runMapper.selectOne(any())).thenReturn(null);
        ReportRun previous = new ReportRun();
        previous.setSnapshotVersion(1);
        when(runMapper.selectList(any())).thenReturn(List.of(previous));
        when(sectionMapper.selectOne(any())).thenReturn(null);

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                        3L, YearMonth.of(2026, 8), "速報", "preview-1").forRegenerationOf(99L));

        assertThat(result.isReused()).isFalse();
        assertThat(result.getRun().getRegenerationOfRunId()).isEqualTo(99L);
        assertThat(result.getRun().getSnapshotVersion()).isEqualTo(2);
        assertThat(result.getRun().getRunKey()).startsWith("report:2026-08:");
    }

    @Test
    void managerRunFreezesOrganizationScopeAndRejectsDownloadAfterScopeChange() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("7", "N/A",
                        List.of(new SimpleGrantedAuthority("ROLE_マネージャー"))));
        when(scopeService.allowedOrganizationIds(any())).thenReturn(Set.of(10L));
        when(scopeService.allowedDirectUserIds(any())).thenReturn(Set.of(20L));
        when(scopeService.allowedEngineerIds(any())).thenReturn(Set.of(30L));
        when(scopeService.allowedContractIds(any())).thenReturn(Set.of(40L));
        when(scopeService.allowedInvoiceIds(any())).thenReturn(Set.of(50L));

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1"));

        assertThat(result.getRun().getScopeOwnerType()).isEqualTo("ORGANIZATION");
        assertThat(result.getRun().getScopeOwnerId()).isEqualTo(7L);
        assertThat(result.getRun().getOrganizationScopeJson()).contains("\"contractIds\":[40]");
        service.assertAccessible(result.getRun());

        when(scopeService.allowedOrganizationIds(any())).thenReturn(Set.of(11L));
        assertThatThrownBy(() -> service.assertAccessible(result.getRun()))
                .hasMessageContaining("error.managementReport.scopeChanged");
    }

    @Test
    void scheduledRunはschedule作成時のentity集合ではなくprincipalの現在scopeを再解決する() {
        com.ses.entity.SysUser manager = new com.ses.entity.SysUser();
        manager.setId(7L);
        manager.setRole("マネージャー");
        manager.setStatus(1);
        when(userMapper.selectByIdAndTenant(7L, "default")).thenReturn(manager);
        when(scopeService.allowedOrganizationIds(any())).thenReturn(Set.of(20L));
        when(scopeService.allowedDirectUserIds(any())).thenReturn(Set.of(21L));
        when(scopeService.allowedEngineerIds(any())).thenReturn(Set.of(22L));
        when(scopeService.allowedContractIds(any())).thenReturn(Set.of(23L));
        when(scopeService.allowedInvoiceIds(any())).thenReturn(Set.of(24L));

        ReportGenerationResult result = ExecutionActorContext.runAsSystem(
                "report-principal-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), "速報", 5L, 7L)));

        assertThat(result.getRun().getScopeOwnerId()).isEqualTo(7L);
        assertThat(result.getRun().getOrganizationScopeJson()).contains("\"organizationIds\":[20]");
        assertThat(result.getRun().getOrganizationScopeJson()).contains("\"engineerIds\":[22]");
        assertThat(result.getRun().getOrganizationScopeJson()).doesNotContain("30", "40", "50");
    }

    @Test
    void scheduledRunはprincipalがnullならadminへ昇格せず拒否する() {
        assertThatThrownBy(() -> ExecutionActorContext.runAsSystem(
                "report-null-principal-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), "速報", 5L, null))))
                .hasMessageContaining("error.managementReport.principalDenied");
    }

    @Test
    void scheduledRunは存在しないprincipalを拒否する() {
        when(userMapper.selectById(999L)).thenReturn(null);

        assertThatThrownBy(() -> ExecutionActorContext.runAsSystem(
                "report-invalid-principal-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), "速報", 5L, 999L))))
                .hasMessageContaining("error.managementReport.principalDenied");
    }

    @Test
    void scheduledRunは無効化されたprincipalを拒否する() {
        SysUser disabled = new SysUser();
        disabled.setId(1000L);
        disabled.setRole("管理者");
        disabled.setStatus(0);
        when(userMapper.selectById(1000L)).thenReturn(disabled);

        assertThatThrownBy(() -> ExecutionActorContext.runAsSystem(
                "report-disabled-principal-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), "速報", 5L, 1000L))))
                .hasMessageContaining("error.managementReport.principalDenied");
    }

    @Test
    void scheduledRunは許可されないroleのprincipalを拒否する() {
        SysUser sales = new SysUser();
        sales.setId(1001L);
        sales.setRole("営業");
        sales.setStatus(1);
        when(userMapper.selectById(1001L)).thenReturn(sales);

        assertThatThrownBy(() -> ExecutionActorContext.runAsSystem(
                "report-disallowed-role-test", "SCHEDULER_POLL",
                () -> service.generate(ReportGenerationCommand.scheduled(
                        3L, YearMonth.of(2026, 8), "速報", 5L, 1001L))))
                .hasMessageContaining("error.managementReport.principalDenied");
    }

    @Test
    void 確定runの稼働率sectionはUtilizationCalcServiceの実績の集計基準を使う() {
        ReportTemplateVersion version = templateVersionMapper.selectOne(any());
        version.setSectionConfigJson("{\"sections\":[\"utilization\"]}");
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(true);
        when(scopeService.hasFullAccess()).thenReturn(true);
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setTenantId("default");
        when(engineerMapper.selectPopulationForTenant(eq("default"), any(), any(), any(), any(), any()))
                .thenReturn(List.of(engineer));
        when(contractMapper.selectListForTenant(any(), eq("default")))
                .thenReturn(List.of(new Contract() {{ setEngineerId(1L); }}));
        when(systemConfigService.getString(any(), any())).thenReturn("true");
        when(utilizationCalcService.calc(any(), any(), any(), any(Boolean.class)))
                .thenReturn(new UtilizationCalcService.UtilizationSnapshot(8, 2, 10, 80.0));

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "確定", "preview-1"));

        assertThat(result.getSections()).singleElement().satisfies(section -> {
            assertThat(section.getFactType()).isEqualTo("実績");
            assertThat(section.getCanonicalService()).isEqualTo("UtilizationCalcService");
            assertThat(section.getValueJson()).contains("80.0", "\"workingCount\":8");
        });
        verify(engineerMapper).selectPopulationForTenant(eq("default"), any(), any(), any(), any(), any());
        verify(engineerMapper, never()).selectList(any());
    }

    /** #748: 速報の待機者は利用率と同じ月次予測を出さず、確定側と同様に待機人数・在籍人数へ絞る。 */
    @Test
    void 速報の待機者sectionは月と待機人数と在籍人数だけに絞る() {
        ReportTemplateVersion version = templateVersionMapper.selectOne(any());
        version.setSectionConfigJson("{\"sections\":[\"utilization\",\"bench\"]}");
        when(sectionMapper.selectOne(any())).thenReturn(null);
        UtilizationForecastDto forecast = new UtilizationForecastDto();
        forecast.setMonthlyForecasts(List.of(
                UtilizationForecastDto.MonthlyForecastDto.builder()
                        .month("2026/08").yearMonth("2026-08")
                        .workingCount(2).benchCount(7).totalCount(9).utilizationRate(22.2).build(),
                UtilizationForecastDto.MonthlyForecastDto.builder()
                        .month("2026/09").yearMonth("2026-09")
                        .workingCount(3).benchCount(6).totalCount(9).utilizationRate(33.3).build()));
        forecast.setRolloffEngineers(List.of());
        when(utilizationService.getForecast(YearMonth.of(2026, 8), 1)).thenReturn(forecast);

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "速報", "preview-1"));

        assertThat(result.getSections()).hasSize(2);
        ReportSectionSnapshot utilization = result.getSections().stream()
                .filter(section -> "utilization".equals(section.getSectionKey())).findFirst().orElseThrow();
        ReportSectionSnapshot bench = result.getSections().stream()
                .filter(section -> "bench".equals(section.getSectionKey())).findFirst().orElseThrow();
        assertThat(utilization.getValueJson()).contains("\"workingCount\":2", "\"utilizationRate\":22.2");
        assertThat(bench.getValueJson()).isEqualTo(
                "[{\"month\":\"2026/08\",\"yearMonth\":\"2026-08\",\"benchCount\":7,\"totalCount\":9},"
                        + "{\"month\":\"2026/09\",\"yearMonth\":\"2026-09\",\"benchCount\":6,\"totalCount\":9}]");
        assertThat(bench.getValueJson()).doesNotContain("workingCount", "utilizationRate");
        assertThat(bench.getConfirmation()).isEqualTo("速報");
        assertThat(bench.getSnapshotHash()).isNotEqualTo(utilization.getSnapshotHash());
    }

    @Test
    void utilization母集はtenant境界のEngineerMapperだけを使う() {
        ReportTemplateVersion version = templateVersionMapper.selectOne(any());
        version.setSectionConfigJson("{\"sections\":[\"utilization\"]}");
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(true);
        when(scopeService.hasFullAccess()).thenReturn(true);
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setTenantId("default");
        when(engineerMapper.selectPopulationForTenant(eq("default"), any(), any(), any(), any(), any()))
                .thenReturn(List.of(engineer));
        when(contractMapper.selectListForTenant(any(), eq("default"))).thenReturn(List.of());
        when(systemConfigService.getString(any(), any())).thenReturn("true");
        when(utilizationCalcService.calc(any(), any(), any(), any(Boolean.class)))
                .thenReturn(new UtilizationCalcService.UtilizationSnapshot(0, 1, 1, 0.0));

        service.generate(ReportGenerationCommand.manual(3L, YearMonth.of(2026, 8), "確定", "preview-1"));

        verify(engineerMapper).selectPopulationForTenant(eq("default"), any(), any(), any(), any(), any());
        verify(engineerMapper, never()).selectList(any());
    }

    @Test
    void arAgingはInvoiceServiceのagingへ委譲しtenant無し全表経路を使わない() {
        InvoiceService invoiceService = mock(InvoiceService.class);
        service = new ReportSnapshotServiceImpl(templateVersionMapper, runMapper, sectionAttemptMapper, sectionMapper,
                userMapper, scopeService, monthlyClosingService, dashboardService, utilizationCalcService,
                mock(UtilizationForecastService.class), engineerMapper, contractMapper, systemConfigService,
                mock(CashFlowForecastService.class), mock(ManagementAccountingService.class),
                invoiceService, new ObjectMapper().findAndRegisterModules(), recipientPreviewService, timezoneResolver);
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setTemplateId(2L);
        version.setStatus("PUBLISHED");
        version.setSectionConfigJson("{\"sections\":[\"ar-aging\"]}");
        when(templateVersionMapper.selectOne(any())).thenReturn(version);
        when(monthlyClosingService.isClosed("2026-08")).thenReturn(true);
        AgingReportDto aging = new AgingReportDto();
        aging.setAsOf(LocalDate.of(2026, 8, 31));
        aging.setRows(List.of());
        AgingReportDto.Row total = new AgingReportDto.Row();
        aging.setTotal(total);
        when(invoiceService.aging(any())).thenReturn(aging);

        ReportGenerationResult result = service.generate(ReportGenerationCommand.manual(
                3L, YearMonth.of(2026, 8), "確定", "preview-1"));

        verify(invoiceService).aging(LocalDate.of(2026, 8, 31));
        assertThat(result.getSections()).isNotEmpty();
        assertThat(result.getSections().get(0).getSectionStatus()).isEqualTo("SUCCEEDED");
        assertThat(result.getSections().get(0).getCanonicalService()).isEqualTo("InvoiceService");
    }
}
