package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.billing.CashFlowForecastDto;
import com.ses.entity.Asset;
import com.ses.entity.Engineer;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetEventService;
import com.ses.service.AssetLostIncidentService;
import com.ses.service.AssetScopeService;
import com.ses.service.AssetService;
import com.ses.service.EngineerService;
import com.ses.service.billing.CashFlowForecastService;
import com.ses.service.csv.impl.EngineerCsvServiceImpl;
import com.ses.service.export.ExcelExportService;
import jakarta.validation.Validation;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1010: 要員・契約・資産等の出力が日本語の画面と同じ表示名で出ること（言語は日本語に固定。#1031）。 */
class ExportDisplayNameIssue1010Test {

    private final ResourceBundleMessageSource messageSource = messageSource();

    private static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private void inject(Object target) {
        ReflectionTestUtils.setField(target, "messageSource", messageSource);
    }

    @Test
    void engineerExcelUsesJapaneseScreenLabelsEvenInEnglish() throws Exception {
        ExcelExportService service = new ExcelExportService();
        inject(service);
        Engineer engineer = new Engineer();
        engineer.setFullName("Yamada");
        engineer.setStatus("稼動中");
        engineer.setEmploymentType("正社員");
        Engineer bench = new Engineer();
        bench.setFullName("Suzuki");
        bench.setStatus("Bench");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try (XSSFWorkbook workbook = new XSSFWorkbook(
                new ByteArrayInputStream(service.exportEngineers(List.of(engineer, bench))))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(2).getStringCellValue())
                    .isEqualTo("稼働状態");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("稼働中");
            assertThat(sheet.getRow(2).getCell(2).getStringCellValue()).isEqualTo("待機");
        }
    }

    @Test
    void assetCsvUsesScreenStatusLabels() throws Exception {
        AssetService assetService = mock(AssetService.class);
        Asset assigned = new Asset();
        assigned.setAssetTag("PC-1");
        assigned.setAssetName("ThinkPad");
        assigned.setCategory("PC");
        assigned.setStatus("ASSIGNED");
        Asset lost = new Asset();
        lost.setAssetTag("PC-2");
        lost.setCategory("MONITOR");
        lost.setStatus("LOST");
        Asset stock = new Asset();
        stock.setAssetTag("PC-3");
        stock.setCategory("OTHER");
        stock.setStatus("IN_STOCK");
        Page<Asset> page = new Page<>(1, 10000, 3);
        page.setRecords(List.of(assigned, lost, stock));
        when(assetService.searchAssetsScoped(anyInt(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(page);
        AssetApiController controller = new AssetApiController(assetService,
                mock(AssetEventService.class), mock(AssetAssignmentService.class),
                mock(AssetLostIncidentService.class), mock(AssetScopeService.class));
        inject(controller);

        LocaleContextHolder.setLocale(Locale.JAPANESE);
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.exportCsv(null, null, null, null, response);
        String ja = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(ja).contains("資産タグ,資産名称,区分,シリアルNo,ステータス,保管場所",
                        "貸与中", "紛失", "保管中 (貸出可)", "ディスプレイ")
                .doesNotContain("ASSIGNED", "LOST", "IN_STOCK", "MONITOR");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        MockHttpServletResponse enResponse = new MockHttpServletResponse();
        controller.exportCsv(null, null, null, null, enResponse);
        String en = enResponse.getContentAsString(StandardCharsets.UTF_8);
        assertThat(en).as("英語の画面でも日本語（#1031）").isEqualTo(ja);
    }

    @Test
    void engineerCsvExportDisplayNamesRoundTripThroughImport() {
        EngineerService engineerService = mock(EngineerService.class);
        when(engineerService.save(any(Engineer.class))).thenReturn(true);
        EngineerCsvServiceImpl service = new EngineerCsvServiceImpl(engineerService,
                Validation.buildDefaultValidatorFactory().getValidator());
        inject(service);
        com.ses.service.security.LegalEntityContextService legal =
                mock(com.ses.service.security.LegalEntityContextService.class);
        when(legal.requireCurrentLegalEntityId()).thenReturn(1L);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legal);

        Engineer engineer = new Engineer();
        engineer.setFullName("山田太郎");
        engineer.setGender("男性");
        engineer.setEmploymentType("正社員");
        engineer.setStatus("稼動中");
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        String ja = new String(service.exportCsv(List.of(engineer)), StandardCharsets.UTF_8);
        assertThat(ja).contains("稼働状態", "稼働中").doesNotContain("稼動中", "Bench");

        // 出力した表示名のまま再取込でき、DB値へ戻ること。
        var result = service.importCsv(new ByteArrayInputStream(ja.getBytes(StandardCharsets.UTF_8)));
        assertThat(result.getSuccessCount()).isEqualTo(1);
        ArgumentCaptor<Engineer> captor = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("稼動中");
        assertThat(captor.getValue().getGender()).isEqualTo("男性");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        String en = new String(service.exportCsv(List.of(engineer)), StandardCharsets.UTF_8);
        assertThat(en).as("英語の画面でも日本語（#1031）").isEqualTo(ja);

        // 日本語固定より前に英語で出力したCSVも、今までどおり取り込める。
        String oldEnglish = "Name,Name (Kana),Initials,Gender,Employment Type,Status\n"
                + "山田太郎,,,Male,,Active\n";
        var enResult = service.importCsv(new ByteArrayInputStream(oldEnglish.getBytes(StandardCharsets.UTF_8)));
        assertThat(enResult.getSuccessCount()).isEqualTo(1);
    }

    @Test
    void cashFlowCsvHeadersAreJapaneseEvenInEnglish() throws Exception {
        CashFlowForecastService forecastService = mock(CashFlowForecastService.class);
        CashFlowForecastDto dto = new CashFlowForecastDto();
        CashFlowForecastDto.CashFlowMonthDto month = new CashFlowForecastDto.CashFlowMonthDto();
        month.setMonth("2026-04");
        month.setInflow(BigDecimal.TEN);
        month.setBpPaymentTotal(BigDecimal.ONE);
        month.setPayrollTotal(BigDecimal.ONE);
        month.setFixedCost(BigDecimal.ONE);
        month.setOutflow(BigDecimal.valueOf(3));
        month.setNet(BigDecimal.valueOf(7));
        month.setBalance(BigDecimal.valueOf(100));
        dto.setMonths(List.of(month));
        when(forecastService.forecast(any(), anyInt(), any())).thenReturn(dto);
        CashFlowApiController controller = new CashFlowApiController(forecastService);
        inject(controller);

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.export(null, 6, null, response);
        String en = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(en).contains("年月", "ネットキャッシュ").doesNotContain("Month", "Net Cash");
    }

    @Test
    void chineseAndKoreanNewKeysResolve() {
        for (Locale locale : List.of(Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            for (String key : List.of("export.revenue.category", "export.aging.sheet",
                    "asset.csv.warrantyExpiry", "dashboard.cashflow.csv.netCash",
                    "attendance.csv.clockIn")) {
                assertThat(messageSource.getMessage(key, null, locale)).isNotEqualTo(key);
            }
        }
    }
}
