package com.ses.report;

import com.ses.common.util.PdfFontUtils;
import com.ses.dto.report.ReportDocumentArtifact;
import com.ses.dto.dashboard.DashboardSummaryDto;
import com.ses.dto.export.MonthlyRevenueDto;
import com.ses.entity.Document;
import com.ses.entity.DocumentVersion;
import com.ses.entity.ReportRun;
import com.ses.entity.ReportSectionSnapshot;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.report.ReportSnapshotService;
import com.ses.service.report.impl.ReportDocumentServiceImpl;
import com.ses.service.billing.MonthlyRevenueCalcService;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ReportDocumentServiceImplTest {

    private ReportSnapshotService snapshotService;
    private DocumentService documentService;
    private DocumentVersionMapper documentVersionMapper;
    private PdfFontUtils pdfFontUtils;
    private ReportDocumentServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        snapshotService = mock(ReportSnapshotService.class);
        documentService = mock(DocumentService.class);
        documentVersionMapper = mock(DocumentVersionMapper.class);
        // #673: PDFの日本語表示名まで読み取って確かめるため、同梱フォントの実物を使う
        pdfFontUtils = new PdfFontUtils(new com.ses.config.PdfProperties());
        org.springframework.context.support.ResourceBundleMessageSource messages =
                new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        // 本番と同じ設定（欠落keyでkey名が返る経路も含めて確かめる）
        messages.setUseCodeAsDefaultMessage(true);
        service = new ReportDocumentServiceImpl(snapshotService, documentService, documentVersionMapper,
                pdfFontUtils, messages, new com.fasterxml.jackson.databind.ObjectMapper());

        ReportRun run = new ReportRun();
        run.setId(10L);
        run.setTenantId("default");
        run.setStatus("SUCCEEDED");
        run.setPeriodFrom(LocalDate.of(2026, 8, 1));
        run.setPeriodTo(LocalDate.of(2026, 8, 31));
        run.setCutoffKind("GENERATED_AT");
        run.setTimezoneId("Asia/Tokyo");
        run.setDataAsOfAt(LocalDateTime.of(2026, 8, 31, 23, 59));
        run.setSnapshotSchemaVersion("report-1.0");
        run.setSourcePolicyHash("policy");
        ReportSectionSnapshot section = new ReportSectionSnapshot();
        section.setSectionKey("sales");
        section.setSectionStatus("SUCCEEDED");
        section.setFactType("実績");
        section.setConfirmation("速報");
        section.setDataAsOfAt(run.getDataAsOfAt());
        section.setSnapshotHash("snapshot-hash");
        section.setValueJson("=SUM(A1:A2)");
        when(snapshotService.findRun(10L)).thenReturn(run);
        when(snapshotService.listSections(10L)).thenReturn(List.of(section));
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void rendersAllFormatsFromTheSameSectionSnapshot() throws Exception {
        byte[] csv = service.render(10L, "CSV");
        byte[] xlsx = service.render(10L, "XLSX");

        assertThat(new String(csv, java.nio.charset.StandardCharsets.UTF_8)).contains("売上", "'=SUM(A1:A2)");
        assertThat(xlsx).startsWith(new byte[]{0x50, 0x4b});
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(workbook.getSheetAt(0).getRow(4).getCell(6).getStringCellValue())
                    .isEqualTo("'=SUM(A1:A2)");
        }
    }

    @Test
    void 先頭空白の後の数式記号もCSVとExcelで無効化する() throws Exception {
        ReportSectionSnapshot section = new ReportSectionSnapshot();
        section.setSectionKey("sales");
        section.setSectionStatus("SUCCEEDED");
        section.setValueJson("  =SUM(A1:A2)");
        when(snapshotService.listSections(10L)).thenReturn(List.of(section));

        String csv = new String(service.render(10L, "CSV"), StandardCharsets.UTF_8);
        assertThat(csv).contains("'  =SUM(A1:A2)");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.render(10L, "XLSX")))) {
            assertThat(workbook.getSheetAt(0).getRow(4).getCell(6).getStringCellValue())
                    .isEqualTo("'  =SUM(A1:A2)");
        }
    }

    @Test
    void snapshot値を画面と全形式exportで同じvalueJsonとして扱う() throws Exception {
        MonthlyRevenueCalcService.MonthlyAmount canonical =
                new MonthlyRevenueCalcService.MonthlyAmount(123456L, 30000L, true);
        DashboardSummaryDto screen = DashboardSummaryDto.builder()
                .charts(DashboardSummaryDto.ChartsDto.builder()
                        .revenue(DashboardSummaryDto.RevenueChartDto.builder()
                                .labels(List.of("8月"))
                                .sales(List.of(canonical.getSales()))
                                .profit(List.of(canonical.getProfit()))
                                .isActual(List.of(canonical.isHasActual()))
                                .build())
                        .build())
                .build();
        MonthlyRevenueDto export = MonthlyRevenueDto.builder()
                .label("2026年8月").sales(canonical.getSales()).profit(canonical.getProfit())
                .isActual(canonical.isHasActual()).build();
        ReportSectionSnapshot metric = new ReportSectionSnapshot();
        metric.setSectionKey("sales");
        metric.setSectionStatus("SUCCEEDED");
        metric.setFactType("実績");
        metric.setConfirmation("速報");
        metric.setDataAsOfAt(LocalDateTime.of(2026, 8, 31, 23, 59));
        metric.setSnapshotHash("metric-hash");
        metric.setValueJson("{\"sales\":123456,\"grossProfit\":30000,\"isActual\":true}");
        when(snapshotService.listSections(10L)).thenReturn(List.of(metric));

        byte[] csv = service.render(10L, "CSV");
        byte[] xlsx = service.render(10L, "XLSX");
        byte[] pdf = service.render(10L, "PDF");
        String uiJs = new ClassPathResource("static/js/modules/management-reports.js")
                .getContentAsString(StandardCharsets.UTF_8);
        String uiHtml = new ClassPathResource("templates/management-reports/index.html")
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(screen.getCharts().getRevenue().getSales().get(0)).isEqualTo(export.getSales());
        assertThat(screen.getCharts().getRevenue().getProfit().get(0)).isEqualTo(export.getProfit());
        assertThat(screen.getCharts().getRevenue().getIsActual().get(0)).isEqualTo(export.isActual());
        assertThat(new String(csv, StandardCharsets.UTF_8)).contains("売上: 123,456", "粗利: 30,000");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            // #673: 生JSONではなく画面と同じ「項目名: 値」で出す
            assertThat(workbook.getSheetAt(0).getRow(4).getCell(6).getStringCellValue())
                    .isEqualTo("売上: 123,456\n粗利: 30,000\n実績値: はい");
        }
        try (PdfReader reader = new PdfReader(pdf)) {
            assertThat(new PdfTextExtractor(reader).getTextFromPage(1)).contains("123,456", "30,000");
        }
        assertThat(uiJs).contains("reportSectionValueHtml(s.valueJson)", "exportReportDocument");
        assertThat(uiJs).contains("openReportVersionModal", "editReportVersion", "publishReportVersion");
        assertThat(uiJs).contains("/api/management-reports/templates/${reportVersionTemplateId}/versions");
        assertThat(uiJs).contains("/api/management-reports/versions/${editingReportVersionId}");
        assertThat(uiHtml).contains("managementReport.value", "report-export-button");
        assertThat(uiHtml).contains("report-version-list", "save-report-version");
    }

    @Test
    void registerは同一businessKeyの再呼び出しでDocumentServiceの冪等経路を再利用する() {
        Document document = new Document();
        document.setId(20L);
        document.setTenantId("default");
        document.setStatus("DRAFT");
        DocumentVersion version = new DocumentVersion();
        version.setDocumentId(20L);
        version.setVersionNo(1);
        when(documentService.registerGenerated(any(), any())).thenReturn(document);
        when(documentVersionMapper.findLatestByTenantAndDocumentIdForUpdate("default", 20L)).thenReturn(version);

        ReportDocumentArtifact first = service.register(10L, "PDF");
        ReportDocumentArtifact second = service.register(10L, "PDF");

        assertThat(first.getDocument().getId()).isEqualTo(second.getDocument().getId());
        verify(documentService, times(2)).registerGenerated(
                org.mockito.ArgumentMatchers.argThat(req ->
                        "MANAGEMENT_REPORT:10:PDF".equals(req.getBusinessKey())), any());
        verify(documentService, times(2)).confirm(20L);
    }

    @Test
    void registersGeneratedDocumentAndConfirmsRetentionThroughDocumentService() {
        Document document = new Document();
        document.setId(20L);
        document.setTenantId("default");
        document.setStatus("DRAFT");
        DocumentVersion version = new DocumentVersion();
        version.setDocumentId(20L);
        version.setVersionNo(1);
        when(documentService.registerGenerated(any(), any())).thenReturn(document);
        when(documentVersionMapper.findLatestByTenantAndDocumentIdForUpdate("default", 20L)).thenReturn(version);

        ReportDocumentArtifact artifact = service.register(10L, "CSV");

        assertThat(artifact.getContentHash()).hasSize(64);
        assertThat(artifact.getVersion().getVersionNo()).isEqualTo(1);
        verify(documentService).confirm(20L);
        // #550: 別transactionでcommitされた版を外枠のsnapshotで見落とさないよう、current readで読む
        verify(documentVersionMapper, org.mockito.Mockito.never()).findLatestByTenantAndDocumentId(any(), any());
    }

    /** #673: PDF・Excel・CSVの見出し・集計基準・項目名・状態・値が表示名で、内部コード・生JSONが出ない。 */
    @Test
    void 全形式の出力に内部コードと生JSONを出さない() throws Exception {
        ReportSectionSnapshot section = new ReportSectionSnapshot();
        section.setSectionKey("gross-profit");
        section.setSectionStatus("SUCCEEDED");
        section.setFactType("実績");
        section.setConfirmation("速報");
        section.setDataAsOfAt(LocalDateTime.of(2026, 8, 31, 23, 59));
        section.setSnapshotHash("abc123");
        section.setValueJson("{\"month\":\"2026-10\",\"sales\":125806267,\"grossProfit\":38943607,"
                + "\"isActual\":true,\"rows\":[{\"organizationName\":\"技術部\",\"revenue\":1000}],"
                + "\"futureMetric\":7}");
        when(snapshotService.listSections(10L)).thenReturn(List.of(section));

        String csv = new String(service.render(10L, "CSV"), StandardCharsets.UTF_8);
        StringBuilder xlsx = new StringBuilder();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.render(10L, "XLSX")))) {
            workbook.getSheetAt(0).forEach(row -> row.forEach(cell -> xlsx.append(cell).append(' ')));
        }
        String pdf;
        try (PdfReader reader = new PdfReader(service.render(10L, "PDF"))) {
            pdf = new PdfTextExtractor(reader).getTextFromPage(1);
        }
        for (String out : List.of(csv, xlsx.toString(), pdf)) {
            assertThat(out).contains("粗利", "速報（生成時点）", "対象月: 2026-10", "売上: 125,806,267",
                    "粗利: 38,943,607", "実績値: はい", "内訳 / 1 / 組織名: 技術部");
            assertThat(out).doesNotContain("cutoff", "dataAsOf", "valueJson", "snapshotHash", "snapshot schema",
                    "GENERATED_AT", "SUCCEEDED", "gross-profit", "grossProfit", "factType", "confirmation",
                    "{\"month\"", "report-1.0");
            // 未知の項目はデータを失わないよう項目名のまま展開する（生JSONにはしない。画面と同じ）
            assertThat(out).contains("futureMetric: 7");
        }
        assertThat(csv).contains("集計基準", "データ基準日時", "タイムゾーン", "項目", "状態", "生成完了",
                "実績・予測", "確定・速報", "検証コード", "2026-08-31 23:59");

        // 画面の表示言語が英語なら出力も英語（要求の文脈が無い配布経路は上の日本語のまま）
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        String english = new String(service.render(10L, "CSV"), StandardCharsets.UTF_8);
        assertThat(english).contains("Gross profit", "Preliminary (at generation)", "Month: 2026-10",
                "Sales: 125,806,267", "Succeeded", "Verification code");
        assertThat(english).doesNotContain("grossProfit", "GENERATED_AT", "valueJson");
    }

    /** #747: 突合の scoped は表示名で出し、小数表記の金額にも桁区切りを付ける（率はそのまま）。 */
    @Test
    void 突合の絞り込み表示名と小数表記金額の桁区切りを全形式で出す() throws Exception {
        ReportSectionSnapshot section = new ReportSectionSnapshot();
        section.setSectionKey("cash-flow");
        section.setSectionStatus("SUCCEEDED");
        section.setFactType("予測");
        section.setConfirmation("速報");
        section.setDataAsOfAt(LocalDateTime.of(2026, 8, 31, 23, 59));
        section.setSnapshotHash("cashflow-hash");
        // 管理会計の金額は 1.95E+6 のような小数表記で保存される。稼働率は小数部を持つ率。
        section.setValueJson("{\"totalRevenue\":1.95E+6,\"totalCost\":1540000.0,"
                + "\"revenueVariance\":-4.1E5,\"rows\":[{\"revenue\":8.0E5}],"
                + "\"utilizationRate\":22.2,"
                + "\"reconciliation\":{\"month\":\"2026-11\",\"kpiSales\":1950000,"
                + "\"invoicedSubtotal\":1950000,\"difference\":0,\"scoped\":false}}");
        when(snapshotService.listSections(10L)).thenReturn(List.of(section));

        String csv = new String(service.render(10L, "CSV"), StandardCharsets.UTF_8);
        String xlsx;
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(service.render(10L, "XLSX")))) {
            xlsx = workbook.getSheetAt(0).getRow(4).getCell(6).getStringCellValue();
        }
        String pdf;
        try (PdfReader reader = new PdfReader(service.render(10L, "PDF"))) {
            pdf = new PdfTextExtractor(reader).getTextFromPage(1);
        }
        for (String out : List.of(csv, xlsx, pdf)) {
            assertThat(out).contains("売上合計: 1,950,000", "原価合計: 1,540,000",
                    "売上予実差: -410,000", "内訳 / 1 / 売上: 800,000",
                    "稼働率: 22.2", "突合 / 閲覧範囲で絞り込み: いいえ");
            assertThat(out).doesNotContain("scoped", "1950000", "1540000");
        }
        // 画面側の項目名表にも同じ対応がある（画面だけ内部名が残らない）
        String uiJs = new ClassPathResource("static/js/modules/management-reports.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(uiJs).contains("scoped: 'managementReport.valueKey.scoped'");

        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        String english = new String(service.render(10L, "CSV"), StandardCharsets.UTF_8);
        assertThat(english).contains("Reconciliation / Limited to viewing scope: No",
                "Total revenue: 1,950,000");
        assertThat(english).doesNotContain("scoped");
    }

    /** #1338: zh/ko PDFは言語別フォントで描き、簡体字・ハングルが欠字にならない。 */
    @Test
    void zhKoのPDFは言語別フォントを埋め込み見出しが欠落しない() throws Exception {
        assertZhKoPdf(java.util.Locale.SIMPLIFIED_CHINESE, "月度管理报表", "CJKsc");
        assertZhKoPdf(java.util.Locale.KOREAN, "월간 관리 보고서", "CJKkr");
    }

    private void assertZhKoPdf(java.util.Locale locale, String expectedTitle,
                               String expectedFontName) throws Exception {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
        byte[] pdf = service.render(10L, "PDF");
        try (PdfReader reader = new PdfReader(pdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertThat(text).contains(expectedTitle);
        }
        // 抽出はToUnicode経由で読めても描画が空白になり得る（#996）ため、
        // 言語別フォントが実際に埋め込まれていることも固定する。
        try (org.apache.pdfbox.pdmodel.PDDocument document =
                     org.apache.pdfbox.Loader.loadPDF(pdf)) {
            java.util.List<String> fontNames = new java.util.ArrayList<>();
            for (org.apache.pdfbox.cos.COSName name :
                    document.getPage(0).getResources().getFontNames()) {
                fontNames.add(document.getPage(0).getResources().getFont(name).getName());
            }
            assertThat(fontNames).anyMatch(name -> name.contains(expectedFontName));
        }
    }

    @Test
    void 共有される登録文書は非日本語の文脈でも日本語で直接出力だけ閲覧者言語に従う() throws Exception {
        Document document = new Document();
        document.setId(20L);
        document.setTenantId("default");
        document.setStatus("CONFIRMED");
        DocumentVersion version = new DocumentVersion();
        version.setDocumentId(20L);
        version.setVersionNo(1);
        java.util.concurrent.atomic.AtomicReference<byte[]> registered =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(documentService.registerGenerated(any(), any())).thenAnswer(invocation -> {
            registered.set(((java.io.InputStream) invocation.getArgument(1)).readAllBytes());
            return document;
        });
        when(documentVersionMapper.findLatestByTenantAndDocumentIdForUpdate("default", 20L)).thenReturn(version);
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.KOREAN);

        service.register(10L, "CSV");

        String shared = new String(registered.get(), StandardCharsets.UTF_8);
        assertThat(shared).contains("項目", "売上").doesNotContain("항목", "매출");
        assertThat(new String(service.render(10L, "CSV"), StandardCharsets.UTF_8))
                .contains("항목", "매출");
    }
}
