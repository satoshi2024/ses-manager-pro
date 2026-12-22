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
        Customer c = new Customer();
        c.setCompanyName("株式会社テスト商事");
        SalesOrderLine line = new SalesOrderLine();
        line.setId(10L);
        line.setLineNo(1);
        line.setEngineerId(2L);
        line.setProjectId(3L);
        line.setUnitPrice(new BigDecimal("600000"));
        line.setAmount(new BigDecimal("600000"));
        return service(c, line, null);
    }

    private SalesOrderPdfServiceImpl service(Customer customer, SalesOrderLine line,
                                             com.ses.service.DocumentService docService) {
        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(cfg.getString("legal_entity.500.address", "")).thenReturn("東京都千代田区1-2-3");
        when(cfg.getString("legal_entity.500.invoice-registration-number", "")).thenReturn("T1234567890123");

        CustomerMapper cm = Mockito.mock(CustomerMapper.class);
        when(cm.selectById(1L)).thenReturn(customer);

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
        when(lm.selectList(any())).thenReturn(List.of(line));

        MessageSource messageSource = Mockito.mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), Mockito.isNull(), anyString(), any(Locale.class)))
                .thenAnswer(inv -> inv.getArgument(2));

        PdfProperties pdfProps = new PdfProperties();
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        com.ses.service.DocumentService mockDocService = docService != null ? docService
                : Mockito.mock(com.ses.service.DocumentService.class);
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
            // 金額枠は月額・税込（税抜600,000 + 消費税10%60,000）
            assertTrue(text.contains("¥660,000-"), "金額書式: " + text);
            assertTrue(text.contains("消費税"), text);
            assertTrue(text.contains("¥60,000"), text);
            assertTrue(text.contains("PO-100"), text);
            assertFalse(text.contains("600000.00"), text);
            assertTrue(text.contains("Y.T"), text);
            assertFalse(text.contains("山田太郎"), "要員フルネームが出ないこと: " + text);
            assertFalse(text.contains("原価"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void generate_生成では数えずsnapshot固定のみで正本に再発行印を焼き込まない() throws Exception {
        // PR #961 再review 中2: 生成で数えるとポータル初回取得が必ず
        // 再発行になる。BP注文書（高2）と統一し、生成は snapshot 固定のみ。
        // 既に交付履歴があっても台帳正本自体には印を焼き込まない
        // （印は交付時に写しへ重ねる）。
        SalesOrderPdfServiceImpl service = service();
        com.ses.service.impl.FormIssueHistoryService history =
                Mockito.mock(com.ses.service.impl.FormIssueHistoryService.class);
        when(history.peek(any(), any(), any(), any(), any(), any())).thenReturn(
                new com.ses.service.impl.FormIssueHistoryService.IssueState(
                        1, java.time.LocalDateTime.of(2026, 12, 1, 10, 0),
                        "担当 花子", "業務委託基本契約", LocalDate.of(2026, 4, 1), true));
        org.springframework.beans.factory.ObjectProvider<
                com.ses.service.impl.FormIssueHistoryService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(history);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "formIssueHistoryProvider", provider);

        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setOrderNo("O-202608-0001");
        order.setCustomerId(1L);
        order.setLegalEntityId(500L);
        order.setTenantId("default");
        order.setOrderDate(LocalDate.of(2026, 8, 5));
        order.setTotalAmountSnapshot(new BigDecimal("600000"));

        byte[] bytes = service.generate(order).pdf();

        Mockito.verify(history).captureSnapshot(Mockito.eq("default"),
                Mockito.eq(com.ses.service.impl.FormIssueHistoryService.SALES_ORDER),
                Mockito.eq(1L), Mockito.eq("担当 花子"),
                Mockito.eq("業務委託基本契約"), Mockito.eq(LocalDate.of(2026, 4, 1)));
        Mockito.verify(history, Mockito.never())
                .recordIssue(any(), any(), any(), any(), any(), any());
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertFalse(text.contains("再発行"), text);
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

    @Test
    void buildModel_税込合計とPO書き出しと基本契約備考と請書日() {
        SalesOrder order = new SalesOrder();
        order.setOrderNo("SO-2026-0105");
        order.setCustomerPoNo("PO-88123");
        order.setCustomerPoDate(LocalDate.of(2026, 12, 18));
        order.setOrderDate(LocalDate.of(2026, 12, 19));
        order.setAcknowledgedDate(LocalDate.of(2026, 12, 20));
        order.setStartDate(LocalDate.of(2027, 1, 1));
        order.setEndDate(LocalDate.of(2027, 3, 31));
        order.setTotalAmountSnapshot(new BigDecimal("1600000")); // 税抜のまま
        order.setWorkLocation("東京都千代田区（リモート併用）");
        order.setContractType("準委任契約");
        order.setPaymentTermsSnapshot("月末締め 翌月末払い");
        Customer customer = new Customer();
        customer.setCompanyName("株式会社△△");
        customer.setBasicContractName("業務委託基本契約");
        customer.setBasicContractDate(LocalDate.of(2026, 4, 1));
        SalesOrderPdfServiceImpl.Labels labels = new SalesOrderPdfServiceImpl.Labels(
                "注文請書", "ご注文金額（月額・税込）", "顧客PO番号:", "期間:", "合計（税込）:",
                "支払条件:", "上記のとおり注文を請け負います。", "No", "作業者", "案件・作業内容",
                "月額単価（税抜）", "金額");
        List<SalesOrderPdfServiceImpl.Row> rows = List.of(new SalesOrderPdfServiceImpl.Row(
                "1", "Y.T", "〇〇基幹刷新 詳細設計", "900,000", "900,000",
                "2027/01/01〜2027/03/31", "140h〜180h / 上下割\n超過 5,000円/h・控除 6,428円/h"));

        SalesOrderPdfServiceImpl.Model model = SalesOrderPdfServiceImpl.buildModel(
                order, customer, rows, new BigDecimal("1600000"), null, labels, Locale.JAPANESE);

        assertEquals(LocalDate.of(2026, 12, 20), model.header().issueDate(), "請書日がheaderに入る");
        assertEquals("SO-2026-0105", model.header().documentNo());
        assertEquals(0, new BigDecimal("1600000").compareTo(model.subtotal()));
        assertEquals(0, new BigDecimal("160000").compareTo(model.taxAmount()));
        assertEquals(0, new BigDecimal("1760000").compareTo(model.totalInclTax()));
        assertEquals(0, new BigDecimal("1760000").compareTo(model.header().amount()));
        assertTrue(model.infoLines().get(0).contains("PO-88123"), model.infoLines().toString());
        assertTrue(model.infoLines().get(0).contains("2026年12月18日"), model.infoLines().toString());
        assertTrue(model.terms().stream().anyMatch(t -> t.contains("東京都千代田区")), model.terms().toString());
        assertTrue(model.terms().stream().anyMatch(t -> t.contains("準委任契約")), model.terms().toString());
        assertTrue(model.terms().stream().anyMatch(t -> t.contains("月末締め 翌月末払い")), model.terms().toString());
        assertEquals("本請書は貴社との業務委託基本契約（2026年4月1日付）に基づきます。",
                model.basicContractNote());
        assertEquals("2027/01/01〜2027/03/31", model.rows().get(0).period());
        assertTrue(model.rows().get(0).settlementText().contains("超過 5,000円/h"));
    }

    @Test
    void generate_行期間と精算条件と基本契約備考と宛名snapshotと台帳税込() throws Exception {
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        customer.setBasicContractName("業務委託基本契約");
        customer.setBasicContractDate(LocalDate.of(2026, 4, 1));
        SalesOrderLine line = new SalesOrderLine();
        line.setId(10L);
        line.setLineNo(1);
        line.setEngineerId(2L);
        line.setProjectId(3L);
        line.setUnitPrice(new BigDecimal("900000"));
        line.setAmount(new BigDecimal("900000"));
        line.setSettlementMin(new BigDecimal("140"));
        line.setSettlementMax(new BigDecimal("180"));
        line.setWorkDescription("詳細設計");
        line.setPeriodFrom(LocalDate.of(2027, 1, 1));
        line.setPeriodTo(LocalDate.of(2027, 3, 31));
        line.setOverUnitPrice(new BigDecimal("5000"));
        line.setUnderUnitPrice(new BigDecimal("6428"));
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        com.ses.entity.Document dummyDoc = new com.ses.entity.Document();
        dummyDoc.setId(100L);
        when(docService.registerGenerated(any(), any())).thenReturn(dummyDoc);

        SalesOrder order = new SalesOrder();
        order.setId(1L);
        order.setOrderNo("O-202612-0001");
        order.setCustomerPoNo("PO-88123");
        order.setCustomerPoDate(LocalDate.of(2026, 12, 18));
        order.setCustomerId(1L);
        order.setLegalEntityId(500L);
        order.setOrderDate(LocalDate.of(2026, 12, 19));
        order.setAcknowledgedDate(LocalDate.of(2026, 12, 20));
        order.setTotalAmountSnapshot(new BigDecimal("900000"));
        order.setWorkLocation("東京都千代田区");
        order.setContractType("準委任契約");
        order.setCustomerContactSnapshotJson(
                "{\"companyName\":\"株式会社テスト商事\",\"department\":\"情報システム部\","
                        + "\"contactName\":\"佐藤花子\",\"postalCode\":null,\"address\":null}");

        byte[] bytes = service(customer, line, docService).generate(order).pdf();
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("佐藤花子"), "宛名snapshot優先: " + text);
            assertTrue(text.contains("PO-88123"), text);
            assertTrue(text.contains("詳細設計"), text);
            assertTrue(text.contains("2027/01/01"), text);
            assertTrue(text.contains("140h"), text);
            assertTrue(text.contains("5,000"), text);
            assertTrue(text.contains("6,428"), text);
            assertTrue(text.contains("業務委託基本契約"), text);
            assertTrue(text.contains("¥990,000-"), "税込金額枠: " + text);
            assertFalse(text.contains("山田太郎"), "フルネーム非表示: " + text);
            assertFalse(text.contains("原価"), text);
            assertFalse(text.contains("BP"), text);
        } finally {
            reader.close();
        }
        org.mockito.ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> cap =
                org.mockito.ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        Mockito.verify(docService).registerGenerated(cap.capture(), any());
        assertEquals(0, new BigDecimal("990000").compareTo(cap.getValue().getAmount()),
                "台帳金額は税込合計");
        assertEquals(LocalDate.of(2026, 12, 20), cap.getValue().getTransactionDate(),
                "台帳取引日は請書日優先");
    }
}
