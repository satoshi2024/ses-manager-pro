package com.ses.portal;

import com.ses.config.PdfProperties;
import com.ses.dto.InvoiceDetailDto;
import com.ses.entity.Invoice;
import com.ses.entity.SalesOrder;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.SalesOrderMapper;
import com.ses.service.DocumentService;
import com.ses.service.InvoicePdfService;
import com.ses.service.InvoiceService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.impl.FormIssueHistoryService;
import com.ses.service.portal.impl.PortalCustomerServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 顧客ポータルの注文請書再発行印（PR #961 再review 中2・低1）。
 * 生成では数えないためポータル初回取得は印なし、2回目に印が付き、
 * zh/ko 文言は locale フォントで欠字なく描かれる。
 */
class PortalSalesOrderAckReissueTest {

    private final SalesOrderMapper salesOrderMapper = mock(SalesOrderMapper.class);
    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final DocumentLinkMapper documentLinkMapper = mock(DocumentLinkMapper.class);
    private final DocumentService documentService = mock(DocumentService.class);
    private final InvoicePdfService invoicePdfService = mock(InvoicePdfService.class);
    private final InvoiceService invoiceService = mock(InvoiceService.class);
    private final FormIssueHistoryService history = mock(FormIssueHistoryService.class);
    private PortalCustomerServiceImpl service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ObjectProvider<NotificationService> provider = mock(ObjectProvider.class);
        service = new PortalCustomerServiceImpl(
                mock(com.ses.mapper.QuotationMapper.class), salesOrderMapper,
                mock(com.ses.mapper.ContractMapper.class), invoiceMapper,
                documentLinkMapper, mock(com.ses.service.AcceptanceService.class),
                documentService, mock(com.ses.service.QuotationPdfService.class),
                invoicePdfService, invoiceService,
                mock(com.ses.service.cloudsign.CloudSignStatusMapper.class),
                Clock.systemDefaultZone(), provider,
                mock(com.ses.mapper.SysUserMapper.class),
                mock(com.ses.service.MenuCacheService.class));
        ObjectProvider<FormIssueHistoryService> historyProvider = mock(ObjectProvider.class);
        when(historyProvider.getIfAvailable()).thenReturn(history);
        ReflectionTestUtils.setField(service, "formIssueHistoryProvider", historyProvider);
        ReflectionTestUtils.setField(service, "pdfFontUtils",
                new com.ses.common.util.PdfFontUtils(new PdfProperties()));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void 生成後のポータル初回取得は印なし2回目はzh文言が欠字なく付く() throws Exception {
        SalesOrder order = new SalesOrder();
        order.setId(30L);
        order.setCustomerId(3L);
        order.setTenantId("default");
        order.setStatus("注文請提出");
        order.setAcknowledgementDocumentId(99L);
        when(salesOrderMapper.selectOne(any())).thenReturn(order);
        when(documentLinkMapper.findDocumentIdsByTargetForTenant(
                eq("default"), eq("SALES_ORDER"), eq(30L))).thenReturn(List.of(99L));
        byte[] original = minimalPdf();
        when(documentService.download(eq(99L), eq(null)))
                .thenAnswer(inv -> new ByteArrayInputStream(original));
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(history.recordIssue(eq("default"), eq(FormIssueHistoryService.SALES_ORDER),
                eq(30L), any(), any(), any()))
                .thenReturn(new FormIssueHistoryService.IssueState(1, first, null, null, null, true),
                        new FormIssueHistoryService.IssueState(2, first, null, null, null, true));
        LocaleContextHolder.setLocale(Locale.SIMPLIFIED_CHINESE);

        byte[] firstPdf = service.acknowledgementPdf(30L, 3L).readAllBytes();
        assertFalse(pdfText(firstPdf).contains("重新发行"), pdfText(firstPdf));

        // 低1: zh 文言「重新发行」の「发」が locale フォントで描かれること
        // （既定 ipaexg のままだと欠字で抽出できない）。
        byte[] secondPdf = service.acknowledgementPdf(30L, 3L).readAllBytes();
        assertTrue(pdfText(secondPdf).contains("重新发行"), pdfText(secondPdf));
        verify(history, org.mockito.Mockito.times(2)).recordIssue(
                eq("default"), eq(FormIssueHistoryService.SALES_ORDER), eq(30L),
                any(), any(), any());
    }

    @Test
    void ポータル請求PDFはlocaleを生成へ渡す() {
        // 低1の横断確認: locale を落とすと zh/ko でも日本語文言＋既定フォントになる。
        Invoice invoice = new Invoice();
        invoice.setId(10L);
        invoice.setCustomerId(3L);
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setId(10L);
        when(invoiceService.detail(10L)).thenReturn(detail);
        when(invoicePdfService.generate(detail, Locale.KOREAN)).thenReturn(new byte[]{1});

        service.invoicePdf(10L, 3L, Locale.KOREAN);

        verify(invoicePdfService).generate(detail, Locale.KOREAN);
    }

    private byte[] minimalPdf() throws Exception {
        com.lowagie.text.Document document = new com.lowagie.text.Document();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.open();
        document.add(new com.lowagie.text.Paragraph("Order Acknowledgement"));
        document.close();
        return out.toByteArray();
    }

    private String pdfText(byte[] pdf) throws Exception {
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        try {
            return new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        } finally {
            reader.close();
        }
    }
}
