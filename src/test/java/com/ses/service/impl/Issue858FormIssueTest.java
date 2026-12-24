package com.ses.service.impl;

import com.lowagie.text.pdf.PdfReader;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormLayout;
import com.ses.config.PdfProperties;
import com.ses.entity.Customer;
import com.ses.entity.FormIssueHistory;
import com.ses.entity.InvoiceItem;
import com.ses.entity.WorkRecord;
import com.ses.dto.InvoiceDetailDto;
import com.ses.mapper.FormIssueHistoryMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.ResourceBundleMessageSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #858 項目3・4・5・8・9: 再発行判定と発行時snapshot、ロゴ・角印の検証、
 * 作業報告書の当社承認者、請求書PDFの多言語化。
 */
class Issue858FormIssueTest {

    // ---- 項目4・5: 発行履歴 ----

    private FormIssueHistory row(int count, LocalDateTime first, String staff) {
        FormIssueHistory row = new FormIssueHistory();
        row.setIssueCount(count);
        row.setFirstIssuedAt(first);
        row.setStaffNameSnapshot(staff);
        row.setSnapshotCaptured(1);
        return row;
    }

    @Test
    void issue_初回は再発行表示なしで成功後にだけ数える() {
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(mapper.selectByForm(eq("default"), eq("INVOICE"), eq(1L)))
                .thenReturn(null, row(1, first, "担当A"));
        FormIssueHistoryService service = new FormIssueHistoryService(mapper);
        AtomicReference<FormIssueHistoryService.IssueState> seen = new AtomicReference<>();

        String result = service.issue("default", "INVOICE", 1L, "担当A", null, null,
                state -> {
                    seen.set(state);
                    return "pdf";
                });

        assertEquals("pdf", result);
        assertEquals(1, seen.get().issueCount());
        assertFalse(seen.get().reissue());
        verify(mapper).claimIssue(eq("default"), eq("INVOICE"), eq(1L), any(),
                eq("担当A"), eq(null), eq(null));
    }

    @Test
    void issue_生成失敗では数えない() {
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        when(mapper.selectByForm(any(), any(), any())).thenReturn(null);
        FormIssueHistoryService service = new FormIssueHistoryService(mapper);

        assertThrows(IllegalStateException.class, () ->
                service.issue("default", "INVOICE", 1L, "担当A", null, null,
                        state -> {
                            throw new IllegalStateException("生成失敗");
                        }));
        verify(mapper, never()).claimIssue(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void issue_2回目は初回snapshotの担当者名と再発行日を使う() {
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        FormIssueHistory existing = row(1, first, "旧担当");
        existing.setBasicContractNameSnapshot("旧基本契約");
        existing.setBasicContractDateSnapshot(LocalDate.of(2025, 4, 1));
        when(mapper.selectByForm(eq("default"), eq("SALES_ORDER"), eq(7L)))
                .thenReturn(existing, row(2, first, "旧担当"));
        FormIssueHistoryService service = new FormIssueHistoryService(mapper);
        AtomicReference<FormIssueHistoryService.IssueState> seen = new AtomicReference<>();

        service.issue("default", "SALES_ORDER", 7L, "新担当", "新基本契約",
                LocalDate.of(2026, 4, 1), state -> {
                    seen.set(state);
                    return "pdf";
                });

        assertEquals(2, seen.get().issueCount());
        assertTrue(seen.get().reissue());
        assertEquals(LocalDate.of(2026, 12, 1), seen.get().reissueDate());
        assertEquals("旧担当", seen.get().staffName());
        assertEquals("旧基本契約", seen.get().basicContractName());
        assertEquals(LocalDate.of(2025, 4, 1), seen.get().basicContractDate());
    }

    @Test
    void issue_並行発行で回数がずれたら実数で描き直す() {
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        // peek時は未発行だが、claim時点で並行発行が先に1回記録していた
        when(mapper.selectByForm(eq("default"), eq("INVOICE"), eq(1L)))
                .thenReturn(null, row(2, first, "担当A"));
        FormIssueHistoryService service = new FormIssueHistoryService(mapper);
        AtomicInteger renders = new AtomicInteger();

        String result = service.issue("default", "INVOICE", 1L, "担当A", null, null,
                state -> "render" + renders.incrementAndGet() + ":" + state.issueCount());

        assertEquals("render2:2", result);
    }

    // ---- 項目3: ロゴ・角印の検証 ----

    private byte[] image(String format) throws Exception {
        BufferedImage img = new BufferedImage(4, 4,
                "png".equals(format) ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    @Test
    void validateImage_PNGとJPEGを通し偽装と超過を拒否する() throws Exception {
        assertEquals("png", IssuerProfileServiceImpl.validateImage(
                "logo.png", "image/png", image("png")));
        assertEquals("jpg", IssuerProfileServiceImpl.validateImage(
                "seal.jpeg", "image/jpeg", image("jpg")));
        // PNG実体にjpg拡張子（マジックバイト不一致）
        assertThrows(BusinessException.class, () -> IssuerProfileServiceImpl.validateImage(
                "logo.jpg", "image/jpeg", image("png")));
        // GIFは対象外
        assertThrows(BusinessException.class, () -> IssuerProfileServiceImpl.validateImage(
                "logo.gif", "image/gif", image("gif")));
        // 2MB超過
        byte[] big = new byte[IssuerProfileServiceImpl.MAX_IMAGE_BYTES + 1];
        System.arraycopy(image("png"), 0, big, 0, image("png").length);
        assertThrows(BusinessException.class, () -> IssuerProfileServiceImpl.validateImage(
                "logo.png", "image/png", big));
        assertThrows(BusinessException.class, () -> IssuerProfileServiceImpl.validateImage(
                "logo.png", "image/png", new byte[0]));
    }

    // ---- 項目4: 再発行表示の文言と写しへの印 ----

    @Test
    void reissueText_4言語とも再発行と初回発行日を含む() {
        LocalDate first = LocalDate.of(2026, 12, 1);
        assertTrue(FormLayout.reissueText(first, Locale.JAPANESE).contains("再発行（初回発行日: 2026年12月1日）"));
        assertTrue(FormLayout.reissueText(first, Locale.ENGLISH).contains("Reissued"));
        assertTrue(FormLayout.reissueText(first, Locale.ENGLISH).contains("再発行"));
        assertTrue(FormLayout.reissueText(first, Locale.SIMPLIFIED_CHINESE).contains("重新发行"));
        assertTrue(FormLayout.reissueText(first, Locale.KOREAN).contains("재발행"));
    }

    @Test
    void stampReissue_台帳正本の写しに再発行印が入る() throws Exception {
        InvoicePdfServiceImpl service = invoiceService(null);
        byte[] original = service.generate(sampleDetail());
        com.ses.common.util.PdfFontUtils fonts =
                new com.ses.common.util.PdfFontUtils(new PdfProperties());
        byte[] stamped = FormLayout.stampReissue(original, LocalDate.of(2026, 12, 1),
                Locale.JAPANESE, fonts.resolveCjkFont());
        PdfReader reader = new PdfReader(stamped);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("再発行"), text);
            assertTrue(text.contains("2026年12月1日"), text);
        } finally {
            reader.close();
        }
    }

    /**
     * #1228 / PR #1110 review 中3: zh/ko の再発行印が実際に描画されること。
     * 真因は印文中の ASCII コロンで、同梱 Noto Sans CJK サブセット
     * （CIDキー付きCFF）の埋め込みが生成経路によらず壊れ、漢字・
     * ハングルが □ になっていた（全角コロンで回避）。正本は PdfWriter の
     * 取り込みページとして写し、印は直接描く。テキスト抽出は ToUnicode
     * 経由で正しく読めるため、抽出ではなく描画画素と埋め込みフォントの
     * 有無で固定する。本番の順序（請求書等を通常生成してキャッシュ
     * フォントを使った後に注文請書へ印を重ねる）も再現する。
     */
    @Test
    void stampReissue_zhKoの再発行印が実際に描画される() throws Exception {
        com.ses.common.util.PdfFontUtils fonts =
                new com.ses.common.util.PdfFontUtils(new PdfProperties());
        byte[] original = originalPdf(fonts.resolveCjkFont());
        // 先に zh/ko フォントを通常生成（PdfWriter）で使っておく
        renderWithFont(fonts.resolveCjkFont(Locale.SIMPLIFIED_CHINESE), "发票作业报告书");
        renderWithFont(fonts.resolveCjkFont(Locale.KOREAN), "청구서작업보고서");

        assertStampRendered(original, Locale.SIMPLIFIED_CHINESE, fonts,
                "重新发行", "CJKsc");
        assertStampRendered(original, Locale.KOREAN, fonts, "재발행", "CJKkr");
    }

    /**
     * PR #1110 review 中3: PdfWriter 取り込み方式でも複数ページ・文書情報・
     * 回転ページの表示を保ち、印は1ページ目だけに入ること。
     */
    @Test
    void stampReissue_複数ページと文書情報を保ち印は1ページ目だけに入る() throws Exception {
        com.ses.common.util.PdfFontUtils fonts =
                new com.ses.common.util.PdfFontUtils(new PdfProperties());
        com.lowagie.text.pdf.BaseFont base = fonts.resolveCjkFont();
        com.lowagie.text.Document document = FormLayout.newDocument();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.addTitle("注文請書");
        document.addAuthor("自社株式会社");
        document.open();
        document.add(new com.lowagie.text.Paragraph("注文請書 1ページ目",
                new com.lowagie.text.Font(base, 18, com.lowagie.text.Font.BOLD)));
        document.newPage();
        document.add(new com.lowagie.text.Paragraph("注文請書 2ページ目",
                new com.lowagie.text.Font(base, 18, com.lowagie.text.Font.BOLD)));
        document.close();

        byte[] stamped = FormLayout.stampReissue(out.toByteArray(), LocalDate.of(2026, 12, 1),
                Locale.JAPANESE, base);
        try (PdfReader reader = new PdfReader(stamped)) {
            assertEquals(2, reader.getNumberOfPages());
            assertEquals("注文請書", reader.getInfo().get("Title"));
            assertEquals("自社株式会社", reader.getInfo().get("Author"));
            String page1 = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader)
                    .getTextFromPage(1);
            String page2 = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader)
                    .getTextFromPage(2);
            assertTrue(page1.contains("再発行"), page1);
            assertTrue(page1.contains("1ページ目"), page1);
            assertTrue(page2.contains("2ページ目"), page2);
            assertFalse(page2.contains("再発行"), page2);
        }
    }

    /** PR #1110 review 中3: 回転した正本ページも表示向きを保って取り込むこと。 */
    @Test
    void stampReissue_回転ページの表示向きを保つ() throws Exception {
        com.ses.common.util.PdfFontUtils fonts =
                new com.ses.common.util.PdfFontUtils(new PdfProperties());
        byte[] original = originalPdf(fonts.resolveCjkFont());
        // 正本1ページ目を90度回転させる（表示は横向きになる）
        byte[] rotated;
        try (PdfReader reader = new PdfReader(original)) {
            reader.getPageN(1).put(com.lowagie.text.pdf.PdfName.ROTATE,
                    new com.lowagie.text.pdf.PdfNumber(90));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            com.lowagie.text.pdf.PdfStamper stamper =
                    new com.lowagie.text.pdf.PdfStamper(reader, out);
            stamper.close();
            rotated = out.toByteArray();
        }

        byte[] stamped = FormLayout.stampReissue(rotated, LocalDate.of(2026, 12, 1),
                Locale.JAPANESE, fonts.resolveCjkFont());
        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                     org.apache.pdfbox.Loader.loadPDF(stamped)) {
            assertEquals(1, pdf.getNumberOfPages());
            // 表示サイズは横向き（幅 > 高さ）で、正本の文字と印の両方が描画される
            assertTrue(pdf.getPage(0).getCropBox().getWidth()
                    > pdf.getPage(0).getCropBox().getHeight());
            BufferedImage image = new org.apache.pdfbox.rendering.PDFRenderer(pdf)
                    .renderImageWithDPI(0, 150);
            long dark = darkPixels(image, 0, image.getHeight(), 0);
            assertTrue(dark > 1500, "回転ページの正本と印が描画されていない: dark=" + dark);
        }
        try (PdfReader reader = new PdfReader(stamped)) {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader)
                    .getTextFromPage(1);
            assertTrue(text.contains("注文請書"), text);
            assertTrue(text.contains("再発行"), text);
        }
    }

    private void assertStampRendered(byte[] original, Locale locale,
                                     com.ses.common.util.PdfFontUtils fonts,
                                     String expectedText, String expectedFontName)
            throws Exception {
        byte[] stamped = FormLayout.stampReissue(original, LocalDate.of(2026, 12, 24),
                locale, fonts.resolveCjkFont(locale));

        // 抽出でも読めること（必要条件。描画の代わりにはならない）
        try (PdfReader reader = new PdfReader(stamped)) {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader)
                    .getTextFromPage(1);
            assertTrue(text.contains(expectedText), text);
            assertTrue(text.contains("再発行"), text);
        }

        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                     org.apache.pdfbox.Loader.loadPDF(stamped)) {
            // 印のフォントが埋め込まれていること（ページ直下と Form XObject 内）
            java.util.Map<String, Boolean> embeddedFonts = new java.util.HashMap<>();
            collectEmbeddedFonts(pdf.getPage(0).getResources(), embeddedFonts);
            assertTrue(embeddedFonts.entrySet().stream().anyMatch(e ->
                            e.getKey().contains(expectedFontName) && e.getValue()),
                    locale + " 印フォントが埋め込まれていない: " + embeddedFonts);

            BufferedImage image = new org.apache.pdfbox.rendering.PDFRenderer(pdf)
                    .renderImageWithDPI(0, 150);
            // 印は1ページ目右上（上端から約20〜35pt）。数字だけ描画される
            // 壊れ方ではこの帯の暗画素が数百に留まり、漢字・ハングルまで
            // 描画されればその倍以上になる。
            long stampDark = darkPixels(image, 0, 90, image.getWidth() / 2);
            assertTrue(stampDark > 900,
                    locale + " 再発行印の漢字・ハングルが描画されていない: dark="
                            + stampDark);
            // 正本側の文字も消えていないこと（フォント資源の衝突防止）
            long originalDark = darkPixels(image, 100, 220, 0);
            assertTrue(originalDark > 500,
                    locale + " 正本の文字が描画されていない: dark=" + originalDark);
        }
    }

    private void collectEmbeddedFonts(org.apache.pdfbox.pdmodel.PDResources resources,
                                      java.util.Map<String, Boolean> embeddedFonts)
            throws Exception {
        if (resources == null) {
            return;
        }
        for (org.apache.pdfbox.cos.COSName name : resources.getFontNames()) {
            org.apache.pdfbox.pdmodel.font.PDFont font = resources.getFont(name);
            if (font != null) {
                embeddedFonts.put(font.getName(), font.isEmbedded());
            }
        }
        for (org.apache.pdfbox.cos.COSName name : resources.getXObjectNames()) {
            org.apache.pdfbox.pdmodel.graphics.PDXObject xObject =
                    resources.getXObject(name);
            if (xObject instanceof org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject form) {
                collectEmbeddedFonts(form.getResources(), embeddedFonts);
            }
        }
    }

    private long darkPixels(BufferedImage image, int yFrom, int yTo, int xFrom) {
        long dark = 0;
        for (int y = yFrom; y < Math.min(yTo, image.getHeight()); y++) {
            for (int x = xFrom; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0xFFFFFF) < 0x808080) {
                    dark++;
                }
            }
        }
        return dark;
    }

    /** 日本語フォントで生成した注文請書相当の正本（1ページ）。 */
    private byte[] originalPdf(com.lowagie.text.pdf.BaseFont base) throws Exception {
        com.lowagie.text.Document document = FormLayout.newDocument();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.open();
        document.add(new com.lowagie.text.Paragraph("注文請書",
                new com.lowagie.text.Font(base, 18, com.lowagie.text.Font.BOLD)));
        document.add(new com.lowagie.text.Paragraph("株式会社テスト商事 御中",
                new com.lowagie.text.Font(base, 10)));
        document.close();
        return out.toByteArray();
    }

    private void renderWithFont(com.lowagie.text.pdf.BaseFont base, String text)
            throws Exception {
        com.lowagie.text.Document document = new com.lowagie.text.Document();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter.getInstance(document, out);
        document.open();
        document.add(new com.lowagie.text.Paragraph(text,
                new com.lowagie.text.Font(base, 24)));
        document.close();
    }

    // ---- 項目8: 作業報告書の当社承認者 ----

    @Test
    void timesheet_確定者名と確定日が承認欄モデルに入る() {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setWorkMonth("2026-11");
        record.setStatus("確定");
        record.setActualHours(new BigDecimal("160"));
        record.setConfirmedBy(9L);
        record.setConfirmedByName("承認 太郎");
        record.setConfirmedAt(LocalDateTime.of(2026, 12, 5, 15, 0));
        TimesheetPdfServiceImpl.Labels labels = new TimesheetPdfServiceImpl.Labels(
                "契約番号", "作業者", "案件名", "作業場所", "作業期間", "精算幅",
                "当社社員", "協力会社", "稼働日数 {0}日 合計 {1} 差 {2}",
                "超過", "不足", "範囲内", "丸める前 {0}", "特記事項");
        TimesheetPdfServiceImpl.Model model = TimesheetPdfServiceImpl.buildModel(
                record, null, null, null, null, List.of(), null, java.util.Map.of(),
                null, LocalDate.of(2026, 12, 10), "作業報告書", labels, Locale.JAPANESE);
        assertEquals("承認 太郎", model.approval().companyApprover());
        assertEquals("2026年12月5日", model.approval().companyDate());
        assertTrue(model.approval().companySystemApproved());
    }

    @Test
    void timesheet_移行前に確定した行は承認者名を出さない() {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setWorkMonth("2026-11");
        record.setStatus("確定");
        record.setActualHours(new BigDecimal("160"));
        TimesheetPdfServiceImpl.Labels labels = new TimesheetPdfServiceImpl.Labels(
                "契約番号", "作業者", "案件名", "作業場所", "作業期間", "精算幅",
                "当社社員", "協力会社", "稼働日数 {0}日 合計 {1} 差 {2}",
                "超過", "不足", "範囲内", "丸める前 {0}", "特記事項");
        TimesheetPdfServiceImpl.Model model = TimesheetPdfServiceImpl.buildModel(
                record, null, null, null, null, List.of(), null, java.util.Map.of(),
                null, LocalDate.of(2026, 12, 10), "作業報告書", labels, Locale.JAPANESE);
        assertEquals("", model.approval().companyApprover());
        assertEquals(null, model.approval().companyDate());
    }

    // ---- 項目9: 請求書PDFの多言語化と法定文言の日本語併記 ----

    private InvoiceDetailDto sampleDetail() {
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setId(10L);
        detail.setInvoiceNo("INV-202612-0001");
        detail.setBillingMonth("2026-12");
        detail.setIssuedDate(LocalDate.of(2026, 12, 31));
        detail.setDueDate(LocalDate.of(2027, 1, 31));
        detail.setSubtotal(new BigDecimal("1000000"));
        detail.setTax(new BigDecimal("100000"));
        detail.setTotal(new BigDecimal("1100000"));
        detail.setTaxable10(new BigDecimal("1000000"));
        detail.setTax10(new BigDecimal("100000"));
        Customer customer = new Customer();
        customer.setCompanyName("株式会社テスト商事");
        customer.setTenantId("default");
        detail.setCustomer(customer);
        InvoiceItem item = new InvoiceItem();
        item.setLineNo(1);
        item.setLineType("BASE");
        item.setItemName("SES業務委託料");
        item.setQuantity(BigDecimal.ONE);
        item.setUnit("式");
        item.setUnitPrice(new BigDecimal("1000000"));
        item.setAmount(new BigDecimal("1000000"));
        item.setTaxCategory("10");
        detail.setItems(List.of(item));
        return detail;
    }

    private InvoicePdfServiceImpl invoiceService(FormIssueHistoryService history) throws Exception {
        com.ses.service.SystemConfigService cfg = Mockito.mock(com.ses.service.SystemConfigService.class);
        when(cfg.getString(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        ObjectProvider<com.ses.service.DocumentService> provider = Mockito.mock(ObjectProvider.class);
        InvoicePdfServiceImpl service = new InvoicePdfServiceImpl(cfg,
                new com.ses.common.util.PdfFontUtils(new PdfProperties()), provider);
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        setField(service, "messageSource", messages);
        if (history != null) {
            ObjectProvider<FormIssueHistoryService> historyProvider = Mockito.mock(ObjectProvider.class);
            when(historyProvider.getIfAvailable()).thenReturn(history);
            setField(service, "formIssueHistoryProvider", historyProvider);
        }
        return service;
    }

    private void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void invoicePdf_英語でも法定文言は日本語併記される() throws Exception {
        byte[] bytes = invoiceService(null).generate(sampleDetail(), Locale.ENGLISH);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("Invoice"), text);
            assertTrue(text.contains("請求書"), text);
            assertTrue(text.contains("Tax"), text);
            assertTrue(text.contains("消費税"), text);
        } finally {
            reader.close();
        }
    }

    @Test
    void invoicePdf_未送付の確認ダウンロードは数えず送付後の初回に印が付かない()
            throws Exception {
        // PR #961 中1: 未送付の間は history.issue を通さない。
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(mapper.selectByForm(eq("default"), eq("INVOICE"), eq(10L)))
                .thenReturn(null, row(1, first, null));
        InvoicePdfServiceImpl service = invoiceService(new FormIssueHistoryService(mapper));

        InvoiceDetailDto unsent = sampleDetail();
        unsent.setStatus("未送付");
        byte[] preview = service.generate(unsent, Locale.JAPANESE);
        verify(mapper, never()).claimIssue(any(), any(), any(), any(), any(), any(), any());
        PdfReader previewReader = new PdfReader(preview);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(previewReader)
                    .getTextFromPage(1);
            assertFalse(text.contains("再発行"), text);
        } finally {
            previewReader.close();
        }

        // 送付後の初回ダウンロードが1回目で、再発行印は付かない。
        InvoiceDetailDto sent = sampleDetail();
        sent.setStatus("送付済");
        byte[] firstPdf = service.generate(sent, Locale.JAPANESE);
        verify(mapper, Mockito.times(1)).claimIssue(eq("default"), eq("INVOICE"), eq(10L),
                any(), any(), any(), any());
        PdfReader firstReader = new PdfReader(firstPdf);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(firstReader)
                    .getTextFromPage(1);
            assertFalse(text.contains("再発行"), text);
        } finally {
            firstReader.close();
        }
    }

    @Test
    void invoicePdf_2回目の出力に再発行と初回発行日が出る() throws Exception {
        FormIssueHistoryMapper mapper = Mockito.mock(FormIssueHistoryMapper.class);
        LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);
        when(mapper.selectByForm(eq("default"), eq("INVOICE"), eq(10L)))
                .thenReturn(row(1, first, null), row(2, first, null));
        InvoicePdfServiceImpl service = invoiceService(new FormIssueHistoryService(mapper));
        byte[] bytes = service.generate(sampleDetail(), Locale.JAPANESE);
        PdfReader reader = new PdfReader(bytes);
        try {
            String text = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("再発行（初回発行日: 2026年12月1日）"), text);
        } finally {
            reader.close();
        }
    }
}
