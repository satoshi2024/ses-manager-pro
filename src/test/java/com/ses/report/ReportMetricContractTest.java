package com.ses.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.dashboard.DashboardSummaryDto;
import com.ses.dto.export.MonthlyRevenueDto;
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
import com.ses.service.billing.CashFlowForecastService;
import com.ses.service.billing.MonthlyRevenueCalcService;
import com.ses.service.report.ReportRecipientPreviewService;
import com.ses.service.report.impl.ReportSnapshotServiceImpl;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Dashboard/export/report snapshotが同一chart抽出層を通ることを固定する。 */
class ReportMetricContractTest {

    @Test
    void dashboardSummaryとexportとreportSectionが同一月次売上を返す() throws Exception {
        MonthlyRevenueCalcService.MonthlyAmount canonical =
                new MonthlyRevenueCalcService.MonthlyAmount(123456L, 30000L, true);
        DashboardSummaryDto summary = dashboardFixture(canonical);
        MonthlyRevenueDto export = MonthlyRevenueDto.builder()
                .label("2026年8月").sales(canonical.getSales()).profit(canonical.getProfit())
                .isActual(canonical.isHasActual()).build();

        ReportSnapshotServiceImpl service = snapshotService();
        JsonNode value = dashboardMonthValue(service, summary, YearMonth.of(2026, 8), false);

        // 年度chart（4月始まり）では8月は index 4。
        assertThat(summary.getCharts().getRevenue().getSales().get(4)).isEqualTo(export.getSales());
        assertThat(summary.getCharts().getRevenue().getProfit().get(4)).isEqualTo(export.getProfit());
        assertThat(summary.getCharts().getRevenue().getIsActual().get(4)).isEqualTo(export.isActual());
        assertThat(value.path("sales").asLong()).isEqualTo(export.getSales());
        assertThat(value.path("grossProfit").asLong()).isEqualTo(export.getProfit());
        assertThat(value.path("isActual").asBoolean()).isEqualTo(export.isActual());
    }

    @Test
    void forecast列はforecastフラグでdashboardChart系列を参照する() throws Exception {
        List<YearMonth> fiscalMonths = fiscalMonths();
        DashboardSummaryDto summary = DashboardSummaryDto.builder()
                .charts(DashboardSummaryDto.ChartsDto.builder()
                        .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                .labels(fiscalMonths.stream().map(ym -> ym.getMonthValue() + "月").toList())
                                .yearMonths(fiscalMonths.stream().map(YearMonth::toString).toList())
                                .sales(fiscalMonths.stream().map(ym -> 0L).toList())
                                .profit(fiscalMonths.stream().map(ym -> 0L).toList())
                                .isActual(fiscalMonths.stream().map(ym -> false).toList())
                                .forecast(fiscalMonths.stream().map(ym -> ym.getMonthValue() == 8 ? 555L : 0L).toList())
                                .build())
                        .build())
                .build();
        ReportSnapshotServiceImpl service = snapshotService();
        JsonNode value = dashboardMonthValue(service, summary, YearMonth.of(2026, 8), true);
        assertThat(value.path("forecast").asLong()).isEqualTo(555L);
    }

    /**
     * #1214: 表示言語が英語・韓国語（定期実行はJVM既定言語）でも、対象月は年月で引ける。
     * ラベル（Dec / 12월）で探していた頃は売上・粗利・売上予測が必ず SECTION_GENERATION_FAILED になっていた。
     * 1〜3月は翌年の年月（2027-02）で引くことも併せて固定する。
     */
    @Test
    void 英語韓国語ラベルでも年月で対象月を引ける() throws Exception {
        List<YearMonth> fiscalMonths = fiscalMonths();
        for (List<String> labels : List.of(
                List.of("Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec", "Jan", "Feb", "Mar"),
                List.of("4월", "5월", "6월", "7월", "8월", "9월", "10월", "11월", "12월", "1월", "2월", "3월"))) {
            DashboardSummaryDto summary = DashboardSummaryDto.builder()
                    .charts(DashboardSummaryDto.ChartsDto.builder()
                            .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                    .labels(labels)
                                    .yearMonths(fiscalMonths.stream().map(YearMonth::toString).toList())
                                    .sales(fiscalMonths.stream()
                                            .map(ym -> ym.equals(YearMonth.of(2026, 12)) ? 777L
                                                    : ym.equals(YearMonth.of(2027, 2)) ? 888L : 0L).toList())
                                    .profit(fiscalMonths.stream().map(ym -> 0L).toList())
                                    .isActual(fiscalMonths.stream().map(ym -> true).toList())
                                    .forecast(fiscalMonths.stream()
                                            .map(ym -> ym.equals(YearMonth.of(2026, 12)) ? 999L : 0L).toList())
                                    .build())
                            .build())
                    .build();
            ReportSnapshotServiceImpl service = snapshotService();
            assertThat(dashboardMonthValue(service, summary, YearMonth.of(2026, 12), false)
                    .path("sales").asLong()).isEqualTo(777L);
            assertThat(dashboardMonthValue(service, summary, YearMonth.of(2026, 12), true)
                    .path("forecast").asLong()).isEqualTo(999L);
            assertThat(dashboardMonthValue(service, summary, YearMonth.of(2027, 2), false)
                    .path("sales").asLong()).isEqualTo(888L);
        }
    }

    /** #1214: yearMonths の無い旧いchartでも、年度chartの位置（4月始まり）で対象月を引く。 */
    @Test
    void yearMonthsが無くても年度chartの位置で対象月を引ける() throws Exception {
        List<YearMonth> fiscalMonths = fiscalMonths();
        DashboardSummaryDto summary = DashboardSummaryDto.builder()
                .charts(DashboardSummaryDto.ChartsDto.builder()
                        .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                .labels(List.of("Apr", "May", "Jun", "Jul", "Aug", "Sep",
                                        "Oct", "Nov", "Dec", "Jan", "Feb", "Mar"))
                                .sales(fiscalMonths.stream()
                                        .map(ym -> ym.equals(YearMonth.of(2026, 12)) ? 777L
                                                : ym.equals(YearMonth.of(2027, 3)) ? 333L : 0L).toList())
                                .profit(fiscalMonths.stream().map(ym -> 0L).toList())
                                .isActual(fiscalMonths.stream().map(ym -> true).toList())
                                .build())
                        .build())
                .build();
        ReportSnapshotServiceImpl service = snapshotService();
        assertThat(dashboardMonthValue(service, summary, YearMonth.of(2026, 12), false)
                .path("sales").asLong()).isEqualTo(777L);
        assertThat(dashboardMonthValue(service, summary, YearMonth.of(2027, 3), false)
                .path("sales").asLong()).isEqualTo(333L);
    }

    /** #1214: yearMonths に対象月が無ければ、別の月の値を黙って返さず失敗にする。 */
    @Test
    void yearMonthsに対象月が無ければ失敗する() {
        List<YearMonth> fiscalMonths = fiscalMonths();
        DashboardSummaryDto summary = DashboardSummaryDto.builder()
                .charts(DashboardSummaryDto.ChartsDto.builder()
                        .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                .labels(fiscalMonths.stream().map(ym -> ym.getMonthValue() + "月").toList())
                                .yearMonths(fiscalMonths.stream().map(YearMonth::toString).toList())
                                .sales(fiscalMonths.stream().map(ym -> 0L).toList())
                                .profit(fiscalMonths.stream().map(ym -> 0L).toList())
                                .isActual(fiscalMonths.stream().map(ym -> true).toList())
                                .build())
                        .build())
                .build();
        ReportSnapshotServiceImpl service = snapshotService();
        assertThatThrownBy(() -> dashboardMonthValue(service, summary, YearMonth.of(2027, 4), false))
                .hasRootCauseInstanceOf(com.ses.common.exception.BusinessException.class);
    }

    /** dashboardの年度chart（2026年度 = 2026-04〜2027-03）。 */
    private List<YearMonth> fiscalMonths() {
        return IntStream.range(0, 12).mapToObj(i -> YearMonth.of(2026, 4).plusMonths(i)).toList();
    }

    private JsonNode dashboardMonthValue(ReportSnapshotServiceImpl service, DashboardSummaryDto summary,
                                         YearMonth target, boolean forecast) throws Exception {
        JsonNode source = new ObjectMapper().valueToTree(summary);
        var method = ReportSnapshotServiceImpl.class.getDeclaredMethod(
                "dashboardMonthValue", JsonNode.class, YearMonth.class, boolean.class);
        method.setAccessible(true);
        return (JsonNode) method.invoke(service, source, target, forecast);
    }

    private ReportSnapshotServiceImpl snapshotService() {
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("default")).thenReturn(java.time.ZoneId.of("Asia/Tokyo"));
        return new ReportSnapshotServiceImpl(mock(ReportTemplateVersionMapper.class), mock(ReportRunMapper.class),
                mock(ReportSectionAttemptMapper.class), mock(ReportSectionSnapshotMapper.class),
                mock(SysUserMapper.class), mock(OrganizationScopeService.class), mock(MonthlyClosingService.class),
                mock(DashboardService.class), mock(UtilizationCalcService.class), mock(UtilizationForecastService.class),
                mock(EngineerMapper.class), mock(ContractMapper.class), mock(SystemConfigService.class),
                mock(CashFlowForecastService.class), mock(ManagementAccountingService.class), mock(InvoiceService.class),
                new ObjectMapper(), mock(ReportRecipientPreviewService.class), timezoneResolver);
    }

    private DashboardSummaryDto dashboardFixture(MonthlyRevenueCalcService.MonthlyAmount canonical) {
        List<YearMonth> fiscalMonths = fiscalMonths();
        List<Long> sales = fiscalMonths.stream()
                .map(ym -> ym.getMonthValue() == 8 ? canonical.getSales() : 0L).toList();
        List<Long> profit = fiscalMonths.stream()
                .map(ym -> ym.getMonthValue() == 8 ? canonical.getProfit() : 0L).toList();
        List<Boolean> actual = fiscalMonths.stream().map(ym -> ym.isBefore(YearMonth.of(2026, 9))).toList();
        return DashboardSummaryDto.builder()
                .charts(DashboardSummaryDto.ChartsDto.builder()
                        .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                .labels(fiscalMonths.stream().map(ym -> ym.getMonthValue() + "月").toList())
                                .yearMonths(fiscalMonths.stream().map(YearMonth::toString).toList())
                                .sales(sales).profit(profit).isActual(actual).build())
                        .build())
                .build();
    }
}
