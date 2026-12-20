package com.ses.order;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.SalesOrder;
import com.ses.entity.SalesOrderLine;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SalesOrderLineMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.impl.SalesOrderPdfServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.MessageSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * T056対象限定テスト: 注文請書PDF生成（L1）。同梱フォント(ipaexg.ttf)で無条件に検証する。
 */
class SalesOrderPdfServiceImplTest {

    private SalesOrderPdfServiceImpl service() {
        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(cfg.getString("legal_entity.500.address", "")).thenReturn("東京都千代田区1-2-3");
        when(cfg.getString("legal_entity.500.invoice-registration-number", "")).thenReturn("T1234567890123");

        CustomerMapper cm = Mockito.mock(CustomerMapper.class);
        Customer c = new Customer();
        c.setCompanyName("株式会社テスト商事");
        when(cm.selectById(1L)).thenReturn(c);

        EngineerMapper em = Mockito.mock(EngineerMapper.class);
        Engineer e = new Engineer();
        e.setFullName("山田太郎");
        e.setInitialName("Y.T");
        when(em.selectById(2L)).thenReturn(e);

        ProjectMapper pm = Mockito.mock(ProjectMapper.class);
        Project p = new Project();
        p.setProjectName("金融システム開発");
        when(pm.selectById(3L)).thenReturn(p);

        SalesOrderLineMapper lm = Mockito.mock(SalesOrderLineMapper.class);
        SalesOrderLine line = new SalesOrderLine();
        line.setId(10L);
        line.setLineNo(1);
        line.setEngineerId(2L);
        line.setProjectId(3L);
        line.setUnitPrice(new BigDecimal("600000"));
        line.setAmount(new BigDecimal("600000"));
        when(lm.selectList(any())).thenReturn(List.of(line));

        MessageSource messageSource = Mockito.mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), Mockito.isNull(), anyString(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(2));

        PdfProperties pdfProps = new PdfProperties();
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        com.ses.service.DocumentService mockDocService = Mockito.mock(com.ses.service.DocumentService.class);
        com.ses.entity.Document dummyDoc = new com.ses.entity.Document();
        dummyDoc.setId(100L);
        when(mockDocService.registerGenerated(any(), any())).thenReturn(dummyDoc);
        when(provider.getIfAvailable()).thenReturn(mockDocService);
        org.springframework.beans.factory.ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeProvider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        com.ses.service.security.OrganizationScopeService organizationScopeService =
                Mockito.mock(com.ses.service.security.OrganizationScopeService.class);
        com.ses.entity.OrganizationUnit legalEntity = new com.ses.entity.OrganizationUnit();
        legalEntity.setId(501L);
        legalEntity.setLegalEntityId(500L);
        legalEntity.setName("株式会社発行法人");
        when(organizationScopeService.listVisibleOrganizations(Mockito.eq(500L), any())).thenReturn(List.of(legalEntity));
        when(organizationScopeProvider.getIfAvailable()).thenReturn(organizationScopeService);
        return new SalesOrderPdfServiceImpl(cfg, cm, em, pm, lm,
                new com.ses.common.util.PdfFontUtils(pdfProps), provider,
                organizationScopeProvider, messageSource);
    }

    @Test
    void generate_有効な注文請書PDFを返す() throws Exception {
        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setOrderNo("O-202608-0001");
        order.setCustomerPoNo("PO-100");
        order.setCustomerId(1L);
        order.setLegalEntityId(500L);
        order.setOrderDate(LocalDate.of(2026, 8, 5));
        order.setStartDate(LocalDate.of(2026, 9, 1));
        order.setEndDate(LocalDate.of(2027, 8, 31));
        order.setTotalAmountSnapshot(new BigDecimal("600000"));
        order.setPaymentTermsSnapshot("翌月末払い");

        com.ses.service.SalesOrderPdfService.GeneratedPdf generated = service().generate(order);
        byte[] bytes = generated.pdf();
        // #239: 登録したdocumentIdを生成結果で直接返す（呼び出し側の引き直し不要）
        assertEquals(100L, generated.documentId());
        assertTrue(bytes.length > 0);
        assertEquals("%PDF", new String(bytes, 0, 4));
        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(1, reader.getNumberOfPages());
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("株式会社発行法人"));
            assertTrue(text.contains("東京都千代田区1-2-3"));
            assertTrue(text.contains("T1234567890123"));
            assertTrue(text.contains("¥600,000-"), "金額書式: " + text);
            assertFalse(text.contains("600000.00"), text);
            assertTrue(text.contains("Y.T"), text);
            assertFalse(text.contains("山田太郎"), "要員フルネームが出ないこと: " + text);
            assertFalse(text.contains("原価"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void generate_legalEntityが解決できない場合はglobal法人へfallbackしない() {
        SalesOrder order = new SalesOrder();
        order.setId(2L);
        order.setOrderNo("O-202608-0002");
        order.setCustomerId(1L);
        order.setOrderDate(LocalDate.of(2026, 8, 5));

        com.ses.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class, () -> service().generate(order));
        assertEquals(400, ex.getCode());
        assertEquals("error.order.legalEntityRequired", ex.getMessageKey());
    }

    @Test
    void generate_下書きはDRAFT透かし() throws Exception {
        SalesOrder order = new SalesOrder();
        order.setId(3L);
        order.setOrderNo("O-202608-0003");
        order.setCustomerId(1L);
        order.setLegalEntityId(500L);
        order.setOrderDate(LocalDate.of(2026, 8, 5));
        order.setStatus("下書き");
        order.setTotalAmountSnapshot(new BigDecimal("600000"));
        byte[] bytes = service().generate(order).pdf();
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("DRAFT"), text);
        } finally {
            reader.close();
        }
    }
}
