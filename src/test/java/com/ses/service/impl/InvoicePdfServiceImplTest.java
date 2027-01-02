package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.dto.InvoiceDetailDto;
import com.ses.entity.Customer;
import com.ses.entity.InvoiceItem;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 請求書PDF生成サービスのテスト（P8フォローアップ・提案12）。
 * 生成されたバイト列が実際に読み戻し可能なPDFであることをOpenPDFのPdfReaderで検証する。
 *
 * PDF生成には日本語(CJK)フォントの埋め込みが必須のため、環境にフォントが
 * 存在するかどうかで実行するテストを切り替える（Assumptionsでスキップ）:
 *  - フォントあり → 正常系(有効なPDFを返す)を検証
 *  - フォントなし(CI等) → フォント未検出でBusinessExceptionになることを検証
 * どちらの環境でもエラーにならず、片方が実行・片方がスキップされる。
 */
class InvoicePdfServiceImplTest {

    private SystemConfigService systemConfigService() {
        SystemConfigService s = Mockito.mock(SystemConfigService.class);
        when(s.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        return s;
    }

    private InvoiceDetailDto sampleDetail() {
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setInvoiceNo("INV-202607-0001");
        detail.setBillingMonth("2026-07");
        detail.setIssuedDate(LocalDate.of(2026, 7, 31));
        detail.setSubtotal(new BigDecimal("1000000"));
        detail.setTax(new BigDecimal("100000"));
        detail.setTotal(new BigDecimal("1100000"));

        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        detail.setCustomer(customer);

        InvoiceItem item = new InvoiceItem();
        item.setDescription("【山田太郎】金融システム開発");
        item.setAmount(new BigDecimal("1000000"));
        detail.setItems(List.of(item));

        return detail;
    }

    @Test
    void generate_有効なPDFバイト列を返し日本語テキストが抽出できること() throws Exception {
        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(systemConfigService(), pdfFontUtils, provider);

        byte[] bytes = service.generate(sampleDetail());

        assertTrue(bytes.length > 0);
        assertEquals("%PDF", new String(bytes, 0, 4));

        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(1, reader.getNumberOfPages());
            com.lowagie.text.pdf.parser.PdfTextExtractor extractor = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            String text = extractor.getTextFromPage(1);
            assertTrue(text.contains("請求書"), "抽出テキストに '請求書' が含まれていません");
            assertTrue(text.contains("株式会社テスト商事"), "抽出テキストに '株式会社テスト商事' が含まれていません");
        } finally {
            reader.close();
        }
    }

    @Test
    void generate_langZhでも見出しが中国語になり法定文言は日本語併記されること() throws Exception {
        // #997: ?lang=zh（地域なし）では messages_zh_CN が候補に入らず、
        // 題名・列名・合計などが日本語のままだった
        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(systemConfigService(), pdfFontUtils, provider);
        org.springframework.context.support.ReloadableResourceBundleMessageSource messageSource =
                new org.springframework.context.support.ReloadableResourceBundleMessageSource();
        messageSource.setBasename("classpath:messages");
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "messageSource", messageSource);

        byte[] bytes = service.generate(sampleDetail(), java.util.Locale.forLanguageTag("zh"));

        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("发票（請求書）"), "題名は中国語＋法定日本語併記: " + text);
            assertTrue(text.contains("应收金额（含税）"), "金額見出しが中国語: " + text);
            assertTrue(text.contains("合计（含税）"), "合計が中国語: " + text);
            assertFalse(text.contains("ご請求金額"), "日本語見出しが残らない: " + text);
            assertFalse(text.contains("お支払期限"), "日本語見出しが残らない: " + text);
        } finally {
            reader.close();
        }
    }

    private InvoiceItem newItem(int lineNo, String lineType, String itemName, String qty,
                                String unit, String unitPrice, String amount, String taxCategory) {
        InvoiceItem item = new InvoiceItem();
        item.setLineNo(lineNo);
        item.setLineType(lineType);
        item.setItemName(itemName);
        item.setQuantity(qty == null ? null : new BigDecimal(qty));
        item.setUnit(unit);
        item.setUnitPrice(unitPrice == null ? null : new BigDecimal(unitPrice));
        item.setAmount(new BigDecimal(amount));
        item.setTaxCategory(taxCategory);
        item.setEngineerDisplayName("Y.T");
        return item;
    }

    @Test
    void generate_新形式明細と税率別集計と備考と振込先が出て原価やフルネームが出ないこと() throws Exception {
        InvoiceDetailDto detail = sampleDetail();
        detail.setId(10L);
        detail.setCustomerId(1L);
        detail.setSubject("2026年11月分 SES業務委託料");
        detail.setDueDate(LocalDate.of(2026, 12, 31));
        detail.setRemarks("振込手数料は貴社にてご負担ください。");
        detail.setTaxable10(new BigDecimal("950000"));
        detail.setTax10(new BigDecimal("95000"));
        detail.setExemptAmount(new BigDecimal("12000"));
        detail.setSubtotal(new BigDecimal("962000"));
        detail.setTax(new BigDecimal("95000"));
        detail.setTotal(new BigDecimal("1057000"));
        InvoiceItem base = newItem(1, "BASE", "SES業務委託料（基本）", "1", "式", "900000", "900000", "10");
        base.setDetailText("案件: 基幹刷新");
        base.setWorkPeriodFrom(LocalDate.of(2026, 11, 1));
        base.setWorkPeriodTo(LocalDate.of(2026, 11, 30));
        base.setActualHours(new BigDecimal("190"));
        base.setSettlementMin(new BigDecimal("140"));
        base.setSettlementMax(new BigDecimal("180"));
        detail.setItems(List.of(base,
                newItem(2, "OVER", "超過精算", "10", "h", "5000", "50000", "10"),
                newItem(3, "EXPENSE", "立替交通費", "1", "式", "12000", "12000", "EXEMPT")));

        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        when(provider.getIfAvailable()).thenReturn(docService);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(systemConfigService(), pdfFontUtils, provider);

        byte[] bytes = service.generate(detail);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("¥1,057,000-"), text);
            assertTrue(text.contains("SES業務委託料（基本）"), text);
            assertTrue(text.contains("Y.T"), text);
            assertTrue(text.contains("190.00h"), text);
            assertTrue(text.contains("超過精算"), text);
            assertTrue(text.contains("対象外"), text);
            assertTrue(text.contains("10%対象"), text);
            assertTrue(text.contains("振込手数料は貴社にてご負担ください"), text);
            assertFalse(text.contains("山田太郎"), "要員フルネームが出ないこと: " + text);
            assertFalse(text.contains("原価"), text);
            assertFalse(text.contains("BP"), text);
        } finally {
            reader.close();
        }
        // 文書台帳の検索3項目
        org.mockito.ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        Mockito.verify(docService).registerGeneratedRevision(captor.capture(), any(), any());
        assertEquals(new BigDecimal("1057000"), captor.getValue().getAmount());
        assertEquals(LocalDate.of(2026, 7, 31), captor.getValue().getTransactionDate());
        assertEquals(1L, captor.getValue().getCounterpartyId());
        assertEquals("株式会社テスト商事", captor.getValue().getCounterpartyNameSnapshot());
    }

    /** #1879: 送付前の確認で開いたPDFは台帳へ残さず、直して送付した内容だけを残す。 */
    @Test
    @SuppressWarnings("unchecked")
    void 未送付の請求書のPDFは文書台帳へ登録せず送付した内容だけを登録すること() {
        com.ses.service.DocumentService docService = Mockito.mock(com.ses.service.DocumentService.class);
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        Mockito.when(provider.getIfAvailable()).thenReturn(docService);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(systemConfigService(),
                new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);

        InvoiceDetailDto detail = sampleDetail();
        detail.setStatus("未送付");
        service.generate(detail);
        Mockito.verifyNoInteractions(docService);

        String before = InvoicePdfServiceImpl.contentFingerprint(detail);
        detail.setStatus("送付済");
        assertEquals(before, InvoicePdfServiceImpl.contentFingerprint(detail), "状態だけの変化は内容の変更ではない");
        detail.getItems().get(0).setAmount(new BigDecimal("1234000"));
        detail.setTotal(new BigDecimal("1357400"));
        detail.setEffectiveTotal(new BigDecimal("1357400"));
        service.archiveSent(detail);

        org.mockito.ArgumentCaptor<com.ses.dto.document.DocumentRegisterRequest> request =
                org.mockito.ArgumentCaptor.forClass(com.ses.dto.document.DocumentRegisterRequest.class);
        org.mockito.ArgumentCaptor<String> fingerprint = org.mockito.ArgumentCaptor.forClass(String.class);
        Mockito.verify(docService).registerGeneratedRevision(request.capture(), fingerprint.capture(), any());
        assertEquals(0, new BigDecimal("1357400").compareTo(request.getValue().getAmount()));
        org.junit.jupiter.api.Assertions.assertNotEquals(before, fingerprint.getValue());
    }

    @Test
    void generate_明細40行で2ページになりヘッダとページ番号が繰り返されること() throws Exception {
        InvoiceDetailDto detail = sampleDetail();
        java.util.List<InvoiceItem> items = new java.util.ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            items.add(newItem(i, "BASE", "SES業務委託料 明細" + i, "1", "式", "100000", "100000", "10"));
        }
        detail.setItems(items);
        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        byte[] bytes = new InvoicePdfServiceImpl(systemConfigService(), pdfFontUtils, provider).generate(detail);
        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(2, reader.getNumberOfPages());
            com.lowagie.text.pdf.parser.PdfTextExtractor extractor =
                    new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            assertTrue(extractor.getTextFromPage(2).contains("品目・内容"));
            String page2 = extractor.getTextFromPage(2);
            assertTrue(page2.matches("(?s).*2\\s*/\\s*\\d+.*"), page2);
        } finally {
            reader.close();
        }
    }

    @Test
    void generate_issuerSnapshot優先で現在の設定値に引きずられないこと() throws Exception {
        InvoiceDetailDto detail = sampleDetail();
        detail.setIssuerSnapshotJson("{\"legalName\":\"株式会社スナップショット\"}");
        com.ses.dto.form.IssuerSnapshot snapshot = new com.ses.dto.form.IssuerSnapshot(
                1L, "株式会社スナップショット", "100-0001", "東京都千代田区9-9", null,
                "03-1111-1111", null, null, null, "T9999999999999",
                "〇〇銀行", "△△支店", "普通", "1234567", "カ）スナップ", null,
                null, null, null, null);
        com.ses.service.IssuerProfileService issuerSvc = Mockito.mock(com.ses.service.IssuerProfileService.class);
        when(issuerSvc.resolveForDocument(anyString(), any(), anyString())).thenReturn(snapshot);
        org.springframework.beans.factory.ObjectProvider<com.ses.service.IssuerProfileService> issuerProvider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(issuerProvider.getIfAvailable()).thenReturn(issuerSvc);

        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(cfg.getString("company.name", "SES Manager Pro")).thenReturn("株式会社現在の設定");

        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(cfg, pdfFontUtils, provider);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "issuerProfileServiceProvider", issuerProvider);

        byte[] bytes = service.generate(detail);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("株式会社スナップショット"), text);
            assertTrue(text.contains("T9999999999999"), text);
            assertFalse(text.contains("株式会社現在の設定"), text);
        } finally {
            reader.close();
        }
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    /** #863: 埋込み済み旧データ（item_name/detail_text＋専用列）でも各要素1回だけ。 */
    private InvoiceDetailDto embeddedDetail() {
        InvoiceDetailDto detail = sampleDetail();
        InvoiceItem base = newItem(1, "BASE", "SES業務委託料（基本） K.Y 様", "1", "式", "900000", "900000", "10");
        base.setEngineerDisplayName("K.Y");
        base.setDetailText("案件: 基幹刷新 / 期間 2026/11/1〜2026/11/30 / 実績 190.25h（精算幅 140.00h〜180.00h）");
        base.setWorkPeriodFrom(LocalDate.of(2026, 11, 1));
        base.setWorkPeriodTo(LocalDate.of(2026, 11, 30));
        base.setActualHours(new BigDecimal("190.25"));
        base.setSettlementMin(new BigDecimal("140"));
        base.setSettlementMax(new BigDecimal("180"));
        InvoiceItem over = newItem(2, "OVER", "超過精算 K.Y 様", "10.25", "h", "5000", "51250", "10");
        over.setEngineerDisplayName("K.Y");
        over.setDetailText("実績 190.25h − 上限 180.00h");
        over.setWorkPeriodFrom(LocalDate.of(2026, 11, 1));
        over.setWorkPeriodTo(LocalDate.of(2026, 11, 30));
        over.setActualHours(new BigDecimal("190.25"));
        over.setSettlementMin(new BigDecimal("140"));
        over.setSettlementMax(new BigDecimal("180"));
        detail.setItems(List.of(base, over));
        return detail;
    }

    @Test
    void buildModel_埋込み済み旧明細でも要員名と期間実績精算幅が重複しないこと() {
        var model = InvoicePdfServiceImpl.buildModel(embeddedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.JAPANESE),
                java.util.Locale.JAPANESE);

        String base = model.rows().get(0).content();
        assertEquals(1, occurrences(base, "K.Y 様"), base);
        assertEquals(1, occurrences(base, "実績"), base);
        assertEquals(1, occurrences(base, "精算幅"), base);
        assertEquals(1, occurrences(base, "2026/11/1"), base);
        assertFalse(base.contains("2026年11月1日"), base);
        String over = model.rows().get(1).content();
        assertEquals(1, occurrences(over, "K.Y 様"), over);
        assertEquals(1, occurrences(over, "実績"), over);
        assertEquals(1, occurrences(over, "精算幅"), over);
        assertEquals(1, occurrences(over, "2026年11月1日"), over);
    }

    /** #1252: 埋込み済み旧明細を英語で出すと定型語が英語になり、開き括弧「（」が消えない。 */
    @Test
    void buildModel_埋込み済み旧明細の英語でも開き括弧と定型語が保たれること() {
        var model = InvoicePdfServiceImpl.buildModel(embeddedDetail(), null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.ENGLISH),
                java.util.Locale.ENGLISH);

        String base = model.rows().get(0).content();
        assertTrue(base.contains("SES Service Fee (Base) K.Y"), base);
        assertTrue(base.contains("Project: 基幹刷新 / Period 2026/11/1〜2026/11/30"
                + " / Actual 190.25h（Settlement range 140.00h〜180.00h）"), base);
        assertFalse(base.contains("190.25hSettlement"), base);
        assertEquals("lot", model.rows().get(0).unit());
        String over = model.rows().get(1).content();
        assertTrue(over.contains("Overtime Adjustment K.Y"), over);
        assertTrue(over.contains("Actual 190.25h − Upper limit 180.00h"), over);
    }

    /** 中1: 新規detail「案件: {案件名}」に期間・実績・精算幅の語を含んでも専用列を消さない。 */
    @Test
    void buildModel_案件名に期間実績精算幅を含んでも専用列が出ること() {
        InvoiceDetailDto detail = sampleDetail();
        InvoiceItem base = newItem(1, "BASE", "SES業務委託料（基本）", "1", "式", "900000", "900000", "10");
        base.setEngineerDisplayName("K.Y");
        base.setDetailText("案件: 実績管理と期間限定の精算幅見直し");
        base.setWorkPeriodFrom(LocalDate.of(2026, 11, 1));
        base.setWorkPeriodTo(LocalDate.of(2026, 11, 30));
        base.setActualHours(new BigDecimal("190.25"));
        base.setSettlementMin(new BigDecimal("140"));
        base.setSettlementMax(new BigDecimal("180"));
        detail.setItems(List.of(base));

        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.JAPANESE),
                java.util.Locale.JAPANESE);

        String content = model.rows().get(0).content();
        assertTrue(content.contains("2026年11月1日"), content);
        assertTrue(content.contains("実績 190.25h"), content);
        assertTrue(content.contains("精算幅 140h〜180h"), content);
        // 旧形式の厳密判定（超過・控除行の書式も埋込みとして扱う）
        assertTrue(InvoicePdfServiceImpl.hasEmbeddedActual("実績 190.25h − 上限 180.00h"));
        assertTrue(InvoicePdfServiceImpl.hasEmbeddedActual("下限 140.00h − 実績 130.00h"));
        assertFalse(InvoicePdfServiceImpl.hasEmbeddedPeriod("案件: 期間限定キャンペーン"));
        assertFalse(InvoicePdfServiceImpl.hasEmbeddedActual("案件: 実績管理システム刷新"));
        assertFalse(InvoicePdfServiceImpl.hasEmbeddedRange("案件: 精算幅見直し対応"));
    }

    @Test
    void generate_埋込み済み旧明細のPDFテキストでも重複しないこと() throws Exception {
        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        byte[] bytes = new InvoicePdfServiceImpl(systemConfigService(), pdfFontUtils, provider)
                .generate(embeddedDetail());
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            // 基本行＋超過行で要員名は2回（行ごと1回）。旧不具合では4回になる。
            assertEquals(2, occurrences(text, "K.Y"), text);
            assertEquals(2, occurrences(text, "実績"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void buildModel_返還請求書は元請求書番号と元取引年月日を持つ() {
        InvoiceDetailDto detail = sampleDetail();
        detail.setInvoiceType("RETURN");
        detail.setOriginalInvoiceNo("INV-202607-0001");
        detail.setOriginalTransactionDate(LocalDate.of(2026, 7, 31));

        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.JAPANESE),
                java.util.Locale.JAPANESE);

        assertTrue(model.originalInfo().contains("元請求書番号: INV-202607-0001"), model.originalInfo());
        assertTrue(model.originalInfo().contains("元取引年月日: 2026年7月31日"), model.originalInfo());
    }

    @Test
    void buildModel_税額0の区分は出さず返還は返還金額で期限と振込先を持たない() {
        InvoiceDetailDto detail = sampleDetail();
        detail.setInvoiceType("RETURN");
        detail.setDueDate(LocalDate.of(2026, 8, 31));
        detail.setTaxable10(new BigDecimal("-1000000"));
        detail.setTax10(new BigDecimal("-100000"));
        detail.setTaxable8(BigDecimal.ZERO);
        detail.setTax8(BigDecimal.ZERO);
        detail.setExemptAmount(BigDecimal.ZERO);

        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, "検証銀行 普通 1234567",
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.JAPANESE),
                java.util.Locale.JAPANESE);

        assertTrue(model.totalLines().stream().noneMatch(line -> line.contains("8%対象")),
                model.totalLines().toString());
        assertEquals("返還金額（税込）", model.header().amountLabel());
        assertNull(model.header().dueDate());
        assertNull(model.bankLine());
    }

    @Test
    void generate_発行法人の口座が無ければ他法人のcompanyBankInfoを印字しない() throws Exception {
        InvoiceDetailDto detail = sampleDetail();
        detail.setCompanyBankInfo("");
        com.ses.dto.form.IssuerSnapshot snapshot = new com.ses.dto.form.IssuerSnapshot(
                1L, "株式会社発行法人", null, "東京都千代田区1-1", null,
                null, null, null, null, null,
                null, null, null, null, null, null,
                null, null, null, null);
        com.ses.service.IssuerProfileService issuerSvc = Mockito.mock(com.ses.service.IssuerProfileService.class);
        when(issuerSvc.resolveForDocument(any(), any(), anyString())).thenReturn(snapshot);
        org.springframework.beans.factory.ObjectProvider<com.ses.service.IssuerProfileService> issuerProvider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(issuerProvider.getIfAvailable()).thenReturn(issuerSvc);

        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        when(cfg.getString("company.bank-info", "")).thenReturn("他法人銀行 普通 9999999");

        com.ses.common.util.PdfFontUtils pdfFontUtils = new com.ses.common.util.PdfFontUtils(new PdfProperties());
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(cfg, pdfFontUtils, provider);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "issuerProfileServiceProvider", issuerProvider);

        byte[] bytes = service.generate(detail);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertFalse(text.contains("他法人銀行"), text);
        } finally {
            reader.close();
        }
    }

    /** #1252: 英語PDFでは定型品目・単位・精算説明・定型件名も英語になる（自由入力は原文）。 */
    @Test
    void buildModel_英語では定型品目と単位と精算説明と件名が英語になること() {
        InvoiceDetailDto detail = sampleDetail();
        detail.setSubject("2026年11月分 SES業務委託料");
        detail.setTaxable10(new BigDecimal("950000"));
        detail.setTax10(new BigDecimal("95000"));
        InvoiceItem base = newItem(1, "BASE", "SES業務委託料（基本）", "1", "式", "900000", "900000", "10");
        base.setDetailText("案件: 基幹刷新");
        base.setWorkPeriodFrom(LocalDate.of(2026, 11, 1));
        base.setWorkPeriodTo(LocalDate.of(2026, 11, 30));
        base.setActualHours(new BigDecimal("190"));
        base.setSettlementMin(new BigDecimal("140"));
        base.setSettlementMax(new BigDecimal("180"));
        InvoiceItem over = newItem(2, "OVER", "超過精算", "10", "h", "5000", "50000", "10");
        over.setDetailText("実績 190.00h − 上限 180.00h");
        InvoiceItem under = newItem(3, "UNDER", "控除精算", "10", "h", "-5000", "-50000", "10");
        under.setDetailText("下限 140.00h − 実績 130.00h");
        InvoiceItem manual = newItem(4, "EXPENSE", "自由入力品目", "1", "回", "12000", "12000", "EXEMPT");
        manual.setDetailText("自由な補足");
        detail.setItems(List.of(base, over, under, manual));

        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.ENGLISH),
                java.util.Locale.ENGLISH);

        assertEquals("2026-11 SES Service Fee", model.header().subject());
        String baseContent = model.rows().get(0).content();
        assertTrue(baseContent.contains("SES Service Fee (Base)"), baseContent);
        assertTrue(baseContent.contains("Project: 基幹刷新"), baseContent);
        assertTrue(baseContent.contains("Actual 190.00h"), baseContent);
        assertTrue(baseContent.contains("Settlement range 140h〜180h"), baseContent);
        assertEquals("lot", model.rows().get(0).unit());
        String overContent = model.rows().get(1).content();
        assertTrue(overContent.contains("Overtime Adjustment"), overContent);
        assertTrue(overContent.contains("Actual 190.00h − Upper limit 180.00h"), overContent);
        String underContent = model.rows().get(2).content();
        assertTrue(underContent.contains("Deduction Adjustment"), underContent);
        assertTrue(underContent.contains("Lower limit 140.00h − Actual 130.00h"), underContent);
        // 自由入力の品目・補足・単位は勝手に翻訳しない
        assertTrue(model.rows().get(3).content().contains("自由入力品目"), model.rows().get(3).content());
        assertTrue(model.rows().get(3).content().contains("自由な補足"), model.rows().get(3).content());
        assertEquals("回", model.rows().get(3).unit());
        // 法定文言の日本語併記は1回だけ
        assertTrue(model.totalLines().stream().anyMatch(line -> line.contains("Tax（消費税）")),
                model.totalLines().toString());
        assertTrue(model.totalLines().stream().noneMatch(line -> line.contains("消費税（消費税）")),
                model.totalLines().toString());
    }

    /** #1252: 未対応言語（fr）は一貫して日本語へ倒れ、税行が「消費税（消費税）」にならない。 */
    @Test
    void buildModel_未対応言語frでは日本語に倒れて税行が二重にならないこと() {
        InvoiceDetailDto detail = sampleDetail();
        detail.setSubject("2026年11月分 SES業務委託料");
        detail.setTaxable10(new BigDecimal("900000"));
        detail.setTax10(new BigDecimal("90000"));
        detail.setExemptAmount(new BigDecimal("12000"));
        InvoiceItem base = newItem(1, "BASE", "SES業務委託料（基本）", "1", "式", "900000", "900000", "10");
        base.setDetailText("案件: 基幹刷新");
        InvoiceItem over = newItem(2, "OVER", "超過精算", "10", "h", "5000", "50000", "10");
        over.setDetailText("実績 190.00h − 上限 180.00h");
        detail.setItems(List.of(base, over));

        java.util.Locale fr = java.util.Locale.forLanguageTag("fr");
        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(fr), fr);

        assertEquals("2026年11月分 SES業務委託料", model.header().subject());
        assertTrue(model.rows().get(0).content().contains("SES業務委託料（基本）"),
                model.rows().get(0).content());
        assertTrue(model.rows().get(0).content().contains("案件: 基幹刷新"),
                model.rows().get(0).content());
        assertEquals("式", model.rows().get(0).unit());
        assertTrue(model.rows().get(1).content().contains("実績 190.00h − 上限 180.00h"),
                model.rows().get(1).content());
        assertTrue(model.totalLines().stream().anyMatch(line -> line.contains("消費税:")),
                model.totalLines().toString());
        assertTrue(model.totalLines().stream().noneMatch(line -> line.contains("消費税（消費税）")),
                model.totalLines().toString());
        assertTrue(model.totalLines().stream().noneMatch(line -> line.contains("対象外（対象外）")),
                model.totalLines().toString());
    }

    /**
     * #1252: legacy明細の品目「定型品目名 要員名 様 / 案件名」
     * （システム生成 description の書式）は英語でも定型部分だけ変換され、
     * 要員名・案件名は原文のまま。自由入力品目は変換しない。
     */
    @Test
    void buildModel_legacy明細の要員名と案件名付き定型品目は定型部分だけ英語になること() {
        InvoiceDetailDto detail = sampleDetail();
        InvoiceItem base = new InvoiceItem();
        base.setDescription("SES業務委託料（基本） K.Y 様 / 基幹刷新");
        base.setAmount(new BigDecimal("900000"));
        InvoiceItem over = new InvoiceItem();
        over.setDescription("超過精算 K.Y 様 / 基幹刷新");
        over.setAmount(new BigDecimal("51250"));
        InvoiceItem dispatch = new InvoiceItem();
        dispatch.setDescription("派遣料金（基本） K.Y 様");
        dispatch.setAmount(new BigDecimal("800000"));
        InvoiceItem manual = new InvoiceItem();
        manual.setDescription("自由入力品目 山田 様 / 基幹刷新");
        manual.setAmount(new BigDecimal("12000"));
        detail.setItems(List.of(base, over, dispatch, manual));

        var model = InvoicePdfServiceImpl.buildModel(detail, null, null, null,
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.ENGLISH),
                java.util.Locale.ENGLISH);

        assertEquals("SES Service Fee (Base) K.Y / 基幹刷新", model.rows().get(0).content());
        assertEquals("Overtime Adjustment K.Y / 基幹刷新", model.rows().get(1).content());
        assertEquals("Staff Dispatch Fee (Base) K.Y", model.rows().get(2).content());
        assertEquals("自由入力品目 山田 様 / 基幹刷新", model.rows().get(3).content());
    }

    /** #1252: 未対応言語（fr）は変換関数を直接呼んでも原文のまま（様落ち・返還の二重付けなし）。 */
    @Test
    void localize_未対応言語frでは件名品目補足単位とも原文のままであること() {
        java.util.Locale fr = java.util.Locale.forLanguageTag("fr");
        assertEquals("2026年11月分 業務委託料（返還）",
                InvoicePdfServiceImpl.localizeSubject("2026年11月分 業務委託料（返還）", fr));
        assertEquals("SES業務委託料（基本） K.Y 様 / 基幹刷新",
                InvoicePdfServiceImpl.localizeItemName("SES業務委託料（基本） K.Y 様 / 基幹刷新", fr));
        assertEquals("実績 190.25h（精算幅 140.00h〜180.00h）",
                InvoicePdfServiceImpl.localizeDetail("実績 190.25h（精算幅 140.00h〜180.00h）",
                        InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.ENGLISH), fr));
        assertEquals("式", InvoicePdfServiceImpl.localizeUnit("式",
                InvoicePdfServiceImpl.Labels.defaults(java.util.Locale.ENGLISH), fr));
    }
}
