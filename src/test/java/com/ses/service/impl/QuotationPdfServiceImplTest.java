package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.config.PdfProperties;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.Quotation;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 見積書PDFのテスト。
 *
 * <p>以前はOS側のCJKフォント（{@code /usr/share/fonts/...}）の有無でスキップしていたが、
 * {@link com.ses.common.util.PdfFontUtils} は同梱フォント {@code resources/fonts/ipaexg.ttf} を
 * 最優先で読み込むため、OSのフォント構成に関係なくPDFを生成できる。判定はLinuxのパス限定だったので
 * Windowsでは常時スキップ、CI(ubuntu)でもフォント未導入のためスキップされ、事実上どこでも
 * 実行されない「見せかけの緑」になっていた。請求書PDFテストと同様に無条件で検証する。
 */
class QuotationPdfServiceImplTest {

    private QuotationPdfServiceImpl service() {
        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));

        CustomerMapper cm = Mockito.mock(CustomerMapper.class);
        Customer c = new Customer();
        c.setCompanyName("株式会社テスト商事");
        when(cm.selectById(1L)).thenReturn(c);
        EngineerMapper em = Mockito.mock(EngineerMapper.class);
        Engineer e = new Engineer();
        e.setFullName("山田太郎");
        e.setInitialName("Y.T");
        when(em.selectById(2L)).thenReturn(e);

        PdfProperties pdfProps = new PdfProperties();
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        return new QuotationPdfServiceImpl(cfg, cm, em, new com.ses.common.util.PdfFontUtils(pdfProps), provider);
    }

    @Test
    void generate_有効なPDFバイト列を返す() throws Exception {
        Quotation q = new Quotation(); q.setId(1L); q.setQuotationNo("Q-202607-0001"); q.setTitle("金融システム開発"); q.setUnitPrice(new java.math.BigDecimal("700000")); q.setCustomerId(1L); q.setEngineerId(2L);
        byte[] bytes = service().generate(q);
        assertTrue(bytes.length > 0);
        assertEquals("%PDF", new String(bytes, 0, 4));
        PdfReader reader = new PdfReader(bytes);
        try {
            assertEquals(1, reader.getNumberOfPages());
        } finally {
            reader.close();
        }
    }

    @Test
    void generate_下書きはDRAFT透かし_金額書式とイニシャルのみ() throws Exception {
        Quotation q = new Quotation(); q.setId(1L); q.setQuotationNo("Q-202607-0001");
        q.setTitle("金融システム開発"); q.setUnitPrice(new java.math.BigDecimal("700000"));
        q.setCustomerId(1L); q.setEngineerId(2L); q.setStatus("下書き");
        q.setCreatedAt(java.time.LocalDateTime.of(2026, 7, 1, 10, 0));
        q.setValidUntil(java.time.LocalDate.of(2026, 7, 31));
        byte[] bytes = service().generate(q);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("DRAFT"), text);
            assertTrue(text.contains("¥770,000-"), "金額枠は月額・税込: " + text);
            assertTrue(text.contains("Y.T"), text);
            assertFalse(text.contains("山田太郎"), "要員フルネームが出ないこと: " + text);
            assertFalse(text.contains("原価"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void buildModel_提出済はDRAFTでない() {
        Quotation q = new Quotation(); q.setStatus("提出済");
        q.setUnitPrice(new java.math.BigDecimal("700000"));
        var model = QuotationPdfServiceImpl.buildModel(q, null, null, null,
                new QuotationPdfServiceImpl.Labels("見積書", "お見積金額（税抜）", "有効期限:",
                        "備考: ", "税抜", "要員", "件名", "単価", "精算幅"),
                java.util.Locale.JAPANESE);
        assertFalse(model.header().draft());
    }

    private QuotationPdfServiceImpl.Labels labels() {
        return new QuotationPdfServiceImpl.Labels("見積書", "お見積金額（月額・税込）", "有効期限:",
                "備考: ", "税抜", "作業者", "作業内容", "月額単価(税抜)", "精算条件");
    }

    private com.ses.entity.QuotationLine pdfLine(Long engineerId, String unitPrice) {
        com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
        line.setEngineerId(engineerId);
        line.setWorkDescription("基幹システム刷新の詳細設計・製造");
        line.setSkillSummary("Java / Spring / Oracle");
        line.setUnitPrice(new java.math.BigDecimal(unitPrice));
        line.setSettlementMin(new java.math.BigDecimal("140"));
        line.setSettlementMax(new java.math.BigDecimal("180"));
        return line;
    }

    @Test
    void buildModel_複数行の税込合計と期間全体額と取引条件() {
        Quotation q = new Quotation();
        q.setQuotationNo("Q-202612-0042");
        q.setTitle("基幹刷新 Java エンジニア 2名");
        q.setStatus("提出済");
        q.setIssuedDate(java.time.LocalDate.of(2026, 12, 20));
        q.setContractType("準委任契約（SES）");
        q.setWorkPeriodFrom(java.time.LocalDate.of(2027, 1, 1));
        q.setWorkPeriodTo(java.time.LocalDate.of(2027, 3, 31));
        q.setRenewalNote("以降3か月ごと更新");
        q.setWorkLocation("東京都千代田区");
        q.setRemoteNote("週2日リモート可");
        q.setSettlementUnitMinutes(15);
        q.setPaymentTerms("月末締め 翌月末払い（銀行振込）");
        q.setShowPeriodTotal(1);
        Engineer e1 = new Engineer(); e1.setInitialName("Y.T");
        Engineer e2 = new Engineer(); e2.setInitialName("S.K");

        var model = QuotationPdfServiceImpl.buildModel(q, null,
                java.util.List.of(pdfLine(2L, "900000"), pdfLine(3L, "800000")),
                java.util.Map.of(2L, e1, 3L, e2), null, null, labels(),
                java.util.Locale.JAPANESE, new java.math.BigDecimal("0.10"),
                java.math.RoundingMode.DOWN);

        assertEquals(2, model.lines().size());
        assertEquals(new java.math.BigDecimal("1700000"), model.subtotal());
        assertEquals(new java.math.BigDecimal("170000"), model.taxAmount());
        assertEquals(new java.math.BigDecimal("1870000"), model.totalInclTax());
        assertEquals(new java.math.BigDecimal("1870000"), model.header().amount());
        assertEquals(3, model.periodMonths());
        assertEquals(new java.math.BigDecimal("5610000"), model.periodTotal());
        assertEquals(java.time.LocalDate.of(2026, 12, 20), model.header().issueDate());
        String terms = String.join("\n", model.terms());
        assertTrue(terms.contains("準委任契約（SES）"), terms);
        assertTrue(terms.contains("以降3か月ごと更新"), terms);
        assertTrue(terms.contains("週2日リモート可"), terms);
        assertTrue(terms.contains("15分単位"), terms);
        assertTrue(terms.contains("月末締め 翌月末払い"), terms);
    }

    @Test
    void buildModel_超過控除単価はSettlementCalculatorと一致する() {
        Quotation q = new Quotation();
        q.setStatus("提出済");
        Engineer e = new Engineer(); e.setInitialName("Y.T");
        var model = QuotationPdfServiceImpl.buildModel(q, null,
                java.util.List.of(pdfLine(2L, "900000")), java.util.Map.of(2L, e),
                null, null, labels(), java.util.Locale.JAPANESE,
                new java.math.BigDecimal("0.10"), java.math.RoundingMode.DOWN);
        String settlement = model.lines().get(0).settlementText();
        assertTrue(settlement.contains("140h〜180h / 上下割"), settlement);
        assertTrue(settlement.contains("超過 "
                + com.ses.common.form.FormFormats.yenPlain(
                        com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                                new java.math.BigDecimal("900000"), new java.math.BigDecimal("180")))
                + "円/h"), settlement);
        assertTrue(settlement.contains("控除 6,428円/h"), settlement);
    }

    @Test
    void buildModel_年齢性別はoptInのときだけ発行日時点で出す() {
        Engineer e = new Engineer();
        e.setFullName("山田太郎");
        e.setInitialName("Y.T");
        e.setBirthDate(java.time.LocalDate.of(1994, 12, 21));
        e.setGender("男性");

        Quotation hidden = new Quotation();
        hidden.setIssuedDate(java.time.LocalDate.of(2026, 12, 20));
        var hiddenModel = QuotationPdfServiceImpl.buildModel(hidden, null,
                java.util.List.of(pdfLine(2L, "900000")), java.util.Map.of(2L, e),
                null, null, labels(), java.util.Locale.JAPANESE,
                new java.math.BigDecimal("0.10"), java.math.RoundingMode.DOWN);
        assertEquals("Y.T", hiddenModel.lines().get(0).engineerLabel());

        Quotation shown = new Quotation();
        shown.setIssuedDate(java.time.LocalDate.of(2026, 12, 20));
        shown.setShowAgeGender(1);
        var shownModel = QuotationPdfServiceImpl.buildModel(shown, null,
                java.util.List.of(pdfLine(2L, "900000")), java.util.Map.of(2L, e),
                null, null, labels(), java.util.Locale.JAPANESE,
                new java.math.BigDecimal("0.10"), java.math.RoundingMode.DOWN);
        // 発行日2026-12-20時点では誕生日前日のため31歳。
        assertEquals("Y.T\n31歳 男性", shownModel.lines().get(0).engineerLabel());
        assertFalse(shownModel.lines().get(0).engineerLabel().contains("山田太郎"));
    }

    @Test
    void generate_発行日は固定値を保ち未設定なら当日を入れる() throws Exception {
        Quotation fixed = new Quotation();
        fixed.setId(1L); fixed.setQuotationNo("Q-202612-0001"); fixed.setTitle("金融システム開発");
        fixed.setUnitPrice(new java.math.BigDecimal("700000"));
        fixed.setCustomerId(1L); fixed.setEngineerId(2L); fixed.setStatus("提出済");
        fixed.setIssuedDate(java.time.LocalDate.of(2026, 12, 20));
        fixed.setCreatedAt(java.time.LocalDateTime.of(2026, 7, 1, 10, 0));
        byte[] bytes = service().generate(fixed);
        assertEquals(java.time.LocalDate.of(2026, 12, 20), fixed.getIssuedDate());
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("2026年12月20日"), text);
            assertFalse(text.contains("山田太郎"), text);
        } finally {
            reader.close();
        }

        Quotation draft = new Quotation();
        draft.setId(2L); draft.setQuotationNo("Q-202612-0002"); draft.setTitle("金融システム開発");
        draft.setUnitPrice(new java.math.BigDecimal("700000"));
        draft.setCustomerId(1L); draft.setEngineerId(2L); draft.setStatus("下書き");
        service().generate(draft);
        assertEquals(java.time.LocalDate.now(), draft.getIssuedDate());
    }

    @Test
    void initialOf_イニシャル未設定はカナ1文字フォールバックになること() {
        // #864: 「-」表示にせず全帳票共通規則へ統一する。
        Engineer engineer = new Engineer();
        engineer.setFullName("小林 七海");
        engineer.setFullNameKana("コバヤシ ナナミ");
        assertEquals("コ.", QuotationPdfServiceImpl.initialOf(engineer));
        assertEquals("-", QuotationPdfServiceImpl.initialOf(null));
    }

    @Test
    void 期間全体額の月数表記は4言語とも自言語で日本語が混入しない() {
        java.util.Map<java.util.Locale, String> expected = java.util.Map.of(
                java.util.Locale.JAPANESE, "（3か月）",
                java.util.Locale.ENGLISH, " (3 months)",
                java.util.Locale.KOREAN, " (3개월)",
                java.util.Locale.SIMPLIFIED_CHINESE, "（3个月）");
        expected.forEach((locale, text) -> {
            java.util.ResourceBundle bundle = java.util.ResourceBundle.getBundle("messages", locale);
            String pattern = bundle.getString("quotation.pdf.periodMonths");
            assertEquals(text, java.text.MessageFormat.format(pattern, 3), locale.toString());
            if (locale == java.util.Locale.ENGLISH) {
                assertFalse(pattern.matches(".*[\\u3040-\\u30ff].*"), "ENに日本語混入: " + pattern);
                assertFalse(pattern.contains("・"), "ENに中黒混入: " + pattern);
            }
        });
    }

    @Test
    void 下書きは台帳へ登録せず提出済は内容の指紋付きで登録する() {
        SystemConfigService cfg = Mockito.mock(SystemConfigService.class);
        when(cfg.getString(anyString(), any())).thenAnswer(inv -> inv.getArgument(1));
        com.ses.service.DocumentService documents = Mockito.mock(com.ses.service.DocumentService.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.service.DocumentService> provider =
                Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(documents);
        QuotationPdfServiceImpl service = new QuotationPdfServiceImpl(cfg, Mockito.mock(CustomerMapper.class),
                Mockito.mock(EngineerMapper.class), new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);
        Quotation q = new Quotation(); q.setId(1L); q.setQuotationNo("Q-1"); q.setTitle("件名");
        q.setUnitPrice(new java.math.BigDecimal("800000")); q.setStatus("下書き");
        service.generate(q);
        Mockito.verifyNoInteractions(documents);

        q.setStatus("提出済");
        service.generate(q);
        q.setUnitPrice(new java.math.BigDecimal("880000"));
        service.generate(q);
        org.mockito.ArgumentCaptor<String> fingerprint = org.mockito.ArgumentCaptor.forClass(String.class);
        Mockito.verify(documents, Mockito.times(2)).registerGeneratedRevision(any(), fingerprint.capture(), any());
        assertNotEquals(fingerprint.getAllValues().get(0), fingerprint.getAllValues().get(1));
    }
}
