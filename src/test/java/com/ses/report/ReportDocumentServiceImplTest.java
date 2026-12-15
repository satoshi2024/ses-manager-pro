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
        pdfFontUtils = mock(PdfFontUtils.class);
        service = new ReportDocumentServiceImpl(snapshotService, documentService, documentVersionMapper, pdfFontUtils);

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
    }

    @Test
    void rendersAllFormatsFromTheSameSectionSnapshot() throws Exception {
        byte[] csv = service.render(10L, "CSV");
        byte[] xlsx = service.render(10L, "XLSX");

        assertThat(new String(csv, java.nio.charset.StandardCharsets.UTF_8)).contains("sales", "'=SUM(A1:A2)");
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
        assertThat(new String(csv, StandardCharsets.UTF_8)).contains("123456", "30000");
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(workbook.getSheetAt(0).getRow(4).getCell(6).getStringCellValue())
                    .isEqualTo(metric.getValueJson());
        }
        try (PdfReader reader = new PdfReader(pdf)) {
            assertThat(new PdfTextExtractor(reader).getTextFromPage(1)).contains("123456", "30000");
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
}
