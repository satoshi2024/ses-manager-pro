package com.ses.service.export;

import com.ses.dto.export.ContractExportDto;
import com.ses.dto.export.MonthlyRevenueDto;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.entity.Engineer;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ExcelExportService の単体テスト。
 * Spring コンテキストは不要(純粋な変換処理のため new で直接インスタンス化する)。
 */
class ExcelExportServiceTest {

    private final ExcelExportService service = new ExcelExportService();

    @Test
    void exportEngineers_writesHeaderAndRows() throws IOException {
        Engineer e1 = new Engineer();
        e1.setFullName("山田 太郎");
        e1.setFullNameKana("ヤマダ タロウ");
        e1.setStatus("稼動中");
        e1.setEmploymentType("正社員");
        e1.setExperienceYears(5);
        e1.setExpectedUnitPrice(new BigDecimal("800000"));
        e1.setAvailableDate(LocalDate.of(2026, 4, 1));
        e1.setResignedAt(LocalDate.of(2026, 12, 1));

        Engineer e2 = new Engineer();
        e2.setFullName("鈴木 花子");
        e2.setFullNameKana("スズキ ハナコ");
        e2.setStatus("Bench");
        e2.setEmploymentType("BP");
        e2.setExperienceYears(3);
        e2.setExpectedUnitPrice(new BigDecimal("650000"));
        e2.setAvailableDate(null);

        byte[] bytes = service.exportEngineers(List.of(e1, e2));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);

            Row header = sheet.getRow(0);
            assertEquals("氏名", header.getCell(0).getStringCellValue());
            assertEquals("フリガナ", header.getCell(1).getStringCellValue());
            assertEquals("稼働状態", header.getCell(2).getStringCellValue());
            assertEquals("雇用形態", header.getCell(3).getStringCellValue());
            assertEquals("経験年数", header.getCell(4).getStringCellValue());
            assertEquals("希望単価", header.getCell(5).getStringCellValue());
            assertEquals("稼働可能日", header.getCell(6).getStringCellValue());
            assertEquals("退社日", header.getCell(7).getStringCellValue());
            assertEquals(LocalDate.of(2026, 12, 1),
                    sheet.getRow(1).getCell(7).getLocalDateTimeCellValue().toLocalDate());

            // header + 2 rows
            assertEquals(3, sheet.getPhysicalNumberOfRows());

            Row row1 = sheet.getRow(1);
            assertEquals("山田 太郎", row1.getCell(0).getStringCellValue());
            assertEquals(800000.0, row1.getCell(5).getNumericCellValue());

            Row row2 = sheet.getRow(2);
            assertEquals("鈴木 花子", row2.getCell(0).getStringCellValue());
            assertEquals("待機", row2.getCell(2).getStringCellValue());
            assertEquals("稼働中", row1.getCell(2).getStringCellValue());
        }
    }

    @Test
    void streamEngineers_writesMultipleBatchesToOneWorkbook() throws IOException {
        List<Engineer> first = engineers(1, 500);
        List<Engineer> second = engineers(501, 500);
        List<Engineer> last = engineers(1001, 201);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        service.streamEngineers(List.of(first, second, last), output);

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(output.toByteArray()))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertEquals(1202, sheet.getPhysicalNumberOfRows());
            assertEquals("E-1", sheet.getRow(1).getCell(0).getStringCellValue());
            assertEquals("E-500", sheet.getRow(500).getCell(0).getStringCellValue());
            assertEquals("E-501", sheet.getRow(501).getCell(0).getStringCellValue());
            assertEquals("E-1201", sheet.getRow(1201).getCell(0).getStringCellValue());
        }
    }

    private List<Engineer> engineers(int start, int count) {
        return IntStream.range(start, start + count).mapToObj(i -> {
            Engineer engineer = new Engineer();
            engineer.setId((long) i);
            engineer.setFullName("E-" + i);
            return engineer;
        }).toList();
    }

    @Test
    void exportContracts_writesHeaderAndRows() throws IOException {
        ContractExportDto d1 = ContractExportDto.builder()
                .contractNo("C-202604-0001")
                .engineerName("山田 太郎")
                .projectName("大手金融基盤刷新")
                .customerName("株式会社サンプル")
                .contractType("準委任")
                .startDate(LocalDate.of(2026, 4, 1))
                .endDate(LocalDate.of(2026, 9, 30))
                .sellingPrice(new BigDecimal("800000"))
                .costPrice(new BigDecimal("600000"))
                .status("稼動中")
                .build();

        ContractExportDto d2 = ContractExportDto.builder()
                .contractNo("C-202604-0002")
                .engineerName("鈴木 花子")
                .projectName("ECサイト保守")
                .customerName("テスト商事")
                .contractType("派遣")
                .startDate(LocalDate.of(2026, 1, 1))
                .endDate(null)
                .sellingPrice(new BigDecimal("700000"))
                .costPrice(new BigDecimal("500000"))
                .status("稼動中")
                .build();

        byte[] bytes = service.exportContracts(List.of(d1, d2));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);

            Row header = sheet.getRow(0);
            assertEquals("契約番号", header.getCell(0).getStringCellValue());
            assertEquals("要員名", header.getCell(1).getStringCellValue());
            assertEquals("案件名", header.getCell(2).getStringCellValue());
            assertEquals("顧客名", header.getCell(3).getStringCellValue());
            assertEquals("契約形態", header.getCell(4).getStringCellValue());
            assertEquals("契約開始日", header.getCell(5).getStringCellValue());
            assertEquals("契約終了日", header.getCell(6).getStringCellValue());
            assertEquals("売上単価", header.getCell(7).getStringCellValue());
            assertEquals("原価", header.getCell(8).getStringCellValue());
            assertEquals("ステータス", header.getCell(9).getStringCellValue());

            assertEquals(3, sheet.getPhysicalNumberOfRows());

            Row row1 = sheet.getRow(1);
            assertEquals("C-202604-0001", row1.getCell(0).getStringCellValue());
            assertEquals(800000.0, row1.getCell(7).getNumericCellValue());
            assertEquals(600000.0, row1.getCell(8).getNumericCellValue());
            assertEquals("稼働中", row1.getCell(9).getStringCellValue());

            Row row2 = sheet.getRow(2);
            assertEquals("鈴木 花子", row2.getCell(1).getStringCellValue());
            Cell endDateCell = row2.getCell(6);
            assertTrue(endDateCell == null || endDateCell.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK);
        }
    }

    /** 年に桁区切り（「2,026年度」）を付けず、合計の見出しは表示言語で出す（PR #1015 review）。 */
    @Test
    void exportMonthlyRevenue_年に桁区切りを付けず合計は表示言語で出す() throws IOException {
        org.springframework.context.support.ResourceBundleMessageSource messages =
                new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        ExcelExportService localized = new ExcelExportService();
        org.springframework.test.util.ReflectionTestUtils.setField(localized, "messageSource", messages);
        List<MonthlyRevenueDto> rows = List.of(MonthlyRevenueDto.builder()
                .label("x").sales(1L).profit(1L).isActual(true).build());
        java.util.Map<java.util.Locale, String> totals = java.util.Map.of(
                java.util.Locale.JAPANESE, "合計", java.util.Locale.ENGLISH, "Total",
                java.util.Locale.SIMPLIFIED_CHINESE, "合计", java.util.Locale.KOREAN, "합계");
        try {
            for (var expected : totals.entrySet()) {
                org.springframework.context.i18n.LocaleContextHolder.setLocale(expected.getKey());
                try (XSSFWorkbook workbook = new XSSFWorkbook(
                        new ByteArrayInputStream(localized.exportMonthlyRevenue(2026, rows)))) {
                    Sheet sheet = workbook.getSheetAt(0);
                    assertTrue(sheet.getSheetName().contains("2026"), sheet.getSheetName());
                    assertEquals(expected.getValue(), sheet.getRow(2).getCell(0).getStringCellValue());
                }
            }
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void exportMonthlyRevenue_marksActualAndForecastCorrectly() throws IOException {
        MonthlyRevenueDto actualMonth = MonthlyRevenueDto.builder()
                .label("2026年4月")
                .sales(1000000L)
                .profit(300000L)
                .isActual(true)
                .build();

        MonthlyRevenueDto forecastMonth = MonthlyRevenueDto.builder()
                .label("2026年5月")
                .sales(900000L)
                .profit(250000L)
                .isActual(false)
                .build();

        byte[] bytes = service.exportMonthlyRevenue(2026, List.of(actualMonth, forecastMonth));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);

            Row header = sheet.getRow(0);
            assertEquals("対象月", header.getCell(0).getStringCellValue());
            assertEquals("売上", header.getCell(1).getStringCellValue());
            assertEquals("粗利", header.getCell(2).getStringCellValue());
            assertEquals("区分", header.getCell(3).getStringCellValue());

            // ヘッダー + 2ヶ月 + 合計行（#1013）
            assertEquals(4, sheet.getPhysicalNumberOfRows());

            Row row1 = sheet.getRow(1);
            assertEquals("2026年4月", row1.getCell(0).getStringCellValue());
            assertEquals(1000000.0, row1.getCell(1).getNumericCellValue());
            assertEquals(300000.0, row1.getCell(2).getNumericCellValue());
            assertEquals("実績", row1.getCell(3).getStringCellValue());

            Row row2 = sheet.getRow(2);
            assertEquals("2026年5月", row2.getCell(0).getStringCellValue());
            assertEquals("見込み", row2.getCell(3).getStringCellValue());

            // #1013: 合計行は各月の売上・粗利の合計と一致し、区分は空欄。
            Row total = sheet.getRow(3);
            assertEquals("合計", total.getCell(0).getStringCellValue());
            assertEquals(1900000.0, total.getCell(1).getNumericCellValue());
            assertEquals(550000.0, total.getCell(2).getNumericCellValue());
            Cell totalKind = total.getCell(3);
            assertTrue(totalKind == null
                    || totalKind.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK);
        }
    }

    // #1013: 12ヶ月分でも合計が各行の和と一致する（負の粗利を含む）。
    @Test
    void exportMonthlyRevenue_合計行は12ヶ月の和と一致する() throws IOException {
        java.util.List<MonthlyRevenueDto> rows = new java.util.ArrayList<>();
        long salesSum = 0;
        long profitSum = 0;
        for (int i = 0; i < 12; i++) {
            long sales = (i + 1) * 100000L;
            long profit = (i - 3) * 10000L;
            salesSum += sales;
            profitSum += profit;
            rows.add(MonthlyRevenueDto.builder()
                    .label("対象月" + (i + 1)).sales(sales).profit(profit).isActual(i < 6).build());
        }

        byte[] bytes = service.exportMonthlyRevenue(2026, rows);

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertEquals(14, sheet.getPhysicalNumberOfRows());
            Row total = sheet.getRow(13);
            assertEquals("合計", total.getCell(0).getStringCellValue());
            assertEquals((double) salesSum, total.getCell(1).getNumericCellValue());
            assertEquals((double) profitSum, total.getCell(2).getNumericCellValue());
        }
    }

    // #1013/#626: 粗利が空欄の行がある場合、合計粗利も空欄（部分合計を全体と読ませない）。
    @Test
    void exportMonthlyRevenue_粗利空欄行があると合計粗利も空欄() throws IOException {
        byte[] bytes = service.exportMonthlyRevenue(2026, List.of(
                MonthlyRevenueDto.builder().label("2026年4月").sales(1000000L)
                        .profit(300000L).isActual(true).build(),
                MonthlyRevenueDto.builder().label("2026年5月").sales(900000L)
                        .profit(null).isActual(false).build()));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Row total = workbook.getSheetAt(0).getRow(3);
            assertEquals("合計", total.getCell(0).getStringCellValue());
            assertEquals(1900000.0, total.getCell(1).getNumericCellValue());
            Cell totalProfit = total.getCell(2);
            assertTrue(totalProfit == null
                    || totalProfit.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK);
        }
    }

    // #255: unsent 列は未送付請求書の合計なので、列名も「未送付」であること。
    @Test
    void exportAging_unsent列の見出しは未送付で金額が入る() throws IOException {
        AgingReportDto report = new AgingReportDto();
        AgingReportDto.Row row = new AgingReportDto.Row();
        row.setCustomerName("検証顧客");
        row.add("unsent", new BigDecimal("123000"));
        report.setRows(List.of(row));
        report.setTotal(row);

        byte[] bytes = service.exportAging(report);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            assertEquals("未送付", sheet.getRow(0).getCell(1).getStringCellValue());
            assertEquals(123000d, sheet.getRow(1).getCell(1).getNumericCellValue(), 0.001);
        }
    }

    @Test
    void exportMonthlyRevenue_粗利nullは0円ではなく空欄() throws IOException {
        // #626: 原価を見られない利用者の出力
        byte[] bytes = service.exportMonthlyRevenue(2026, List.of(MonthlyRevenueDto.builder()
                .label("2026年4月").sales(1000000L).profit(null).isActual(true).build()));

        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Row row = workbook.getSheetAt(0).getRow(1);
            assertEquals(1000000.0, row.getCell(1).getNumericCellValue());
            Cell profit = row.getCell(2);
            org.junit.jupiter.api.Assertions.assertTrue(
                    profit == null || profit.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK);

            Row total = workbook.getSheetAt(0).getRow(2);
            assertEquals("合計", total.getCell(0).getStringCellValue());
            assertEquals(1000000.0, total.getCell(1).getNumericCellValue());
            Cell totalProfit = total.getCell(2);
            org.junit.jupiter.api.Assertions.assertTrue(
                    totalProfit == null
                            || totalProfit.getCellType() == org.apache.poi.ss.usermodel.CellType.BLANK);
        }
    }
}
