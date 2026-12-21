package com.ses.common.form;

import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.config.PdfProperties;
import com.ses.dto.form.AddresseeSnapshot;
import com.ses.dto.form.IssuerSnapshot;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #823 共通レイアウト: 宛名敬称・発行者ブロック・30行2ページ・ヘッダ繰返し・ページ番号・DRAFT。 */
class FormLayoutTest {

    private IssuerSnapshot issuer() {
        return new IssuerSnapshot(1L, "株式会社発行者", "100-0001", "東京都千代田区1-1", null,
                "03-0000-0000", null, null, null, "T1234567890123",
                "〇〇銀行", "△△支店", "普通", "1234567", "カ）ハッコウシャ", null,
                null, null, null, "営業 太郎");
    }

    @Test
    void addresseeLines_担当者がいれば御中なしで様_いなければ御中() {
        List<String> withContact = FormLayout.addresseeLines(
                new AddresseeSnapshot("株式会社顧客", "経理部", "佐藤 花子", "100-0002", "東京都港区2-2"),
                Locale.JAPANESE);
        assertEquals("株式会社顧客", withContact.get(0));
        assertTrue(withContact.contains("経理部"));
        assertTrue(withContact.contains("佐藤 花子 様"));
        assertTrue(withContact.stream().noneMatch(l -> l.contains("御中")));

        List<String> companyOnly = FormLayout.addresseeLines(
                new AddresseeSnapshot("株式会社顧客", null, null, null, null), Locale.JAPANESE);
        assertEquals(List.of("株式会社顧客 御中"), companyOnly);
    }

    @Test
    void issuerLines_名称住所電話登録番号担当() {
        List<String> lines = FormLayout.issuerLines(issuer(), Locale.JAPANESE);
        assertEquals("株式会社発行者", lines.get(0));
        assertTrue(lines.contains("〒100-0001 東京都千代田区1-1"));
        assertTrue(lines.contains("TEL 03-0000-0000"));
        assertTrue(lines.contains("登録番号 T1234567890123"));
        assertTrue(lines.contains("担当: 営業 太郎"));
    }

    @Test
    void 明細30行で2ページ_ヘッダ繰返しとページ番号と文書番号再掲() throws Exception {
        byte[] pdf = render(30, false);
        PdfReader reader = new PdfReader(pdf);
        try {
            assertEquals(2, reader.getNumberOfPages());
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            String page1 = extractor.getTextFromPage(1);
            String page2 = extractor.getTextFromPage(2);
            assertTrue(page1.contains("品目・内容"), page1);
            assertTrue(page2.contains("品目・内容"), "2ページ目にも表ヘッダが繰り返されること: " + page2);
            assertTrue(page1.contains("1 / 2"), page1);
            assertTrue(page2.contains("2 / 2"), page2);
            assertTrue(page2.contains("INV-202612-0001"), "2ページ目右上に文書番号: " + page2);
            assertTrue(page1.contains("¥1,100,000-"), page1);
            assertFalse(page1.contains("DRAFT"));
        } finally {
            reader.close();
        }
    }

    @Test
    void draftは透かしが出る() throws Exception {
        byte[] pdf = render(1, true);
        PdfReader reader = new PdfReader(pdf);
        try {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("DRAFT"), text);
        } finally {
            reader.close();
        }
    }

    private byte[] render(int rows, boolean draft) throws Exception {
        BaseFont base = new com.ses.common.util.PdfFontUtils(new PdfProperties()).resolveCjkFont();
        FormLayout.Header header = new FormLayout.Header(
                "請求書", "INV-202612-0001", LocalDate.of(2026, 12, 20),
                new AddresseeSnapshot("株式会社顧客", null, null, null, null), issuer(),
                "2026年11月分 業務委託料", "ご請求金額（税込）", new BigDecimal("1100000"),
                "お支払期限:", LocalDate.of(2026, 12, 31), draft, null, Locale.JAPANESE);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        FormLayout.attach(document, baos, header, base);
        document.open();
        FormLayout.addHeader(document, header, base);
        document.add(new Paragraph(" ", FormLayout.smallFont(base)));
        PdfPTable table = FormLayout.styledTable(new float[]{1, 3, 1},
                new String[]{"No", "品目・内容", "金額"},
                FormLayout.headerFont(base), FormLayout.normalFont(base));
        for (int i = 1; i <= rows; i++) {
            table.addCell(FormLayout.centerCell(String.valueOf(i), FormLayout.normalFont(base)));
            table.addCell(FormLayout.textCell("SES業務委託料 明細行" + i, FormLayout.normalFont(base)));
            table.addCell(FormLayout.rightCell("900,000", FormLayout.normalFont(base)));
        }
        document.add(table);
        document.close();
        return baos.toByteArray();
    }

    @Test
    void フッタ開始xは総ページ桁数を見込んで中央に置く() {
        float pageWidth = 595f;
        float footerWidth = 14f;
        float digitWidth = 5f;
        float x = FormLayout.footerX(pageWidth, footerWidth, digitWidth, 1);
        // 「1 / 」+総ページ1桁のブロックがちょうど中央に来る（旧: 固定-10で左偏り）
        assertEquals(pageWidth / 2, x + (footerWidth + digitWidth) / 2, 0.001f);
        float x10 = FormLayout.footerX(pageWidth, footerWidth, digitWidth, 10);
        assertEquals(pageWidth / 2, x10 + (footerWidth + digitWidth * 2) / 2, 0.001f);
    }

    @Test
    void labelledはコロン後の空白を補う() {
        assertEquals("備考: 本文", FormLayout.labelled("備考:", "本文"));
        assertEquals("備考: 本文", FormLayout.labelled("備考: ", "本文"));
        assertEquals("Remarks: Note", FormLayout.labelled("Remarks:", "Note"));
    }

    @Test
    void issuerLines_住所1と2は別行() {
        IssuerSnapshot issuer = new IssuerSnapshot(1L, "株式会社発行者", "100-0001",
                "東京都千代田区丸の内1-1", "丸の内ビル5F", null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        List<String> lines = FormLayout.issuerLines(issuer, Locale.JAPANESE);
        assertTrue(lines.contains("〒100-0001 東京都千代田区丸の内1-1"), lines.toString());
        assertTrue(lines.contains("丸の内ビル5F"), lines.toString());
    }

    @Test
    void 行頭禁則_句読点と閉じ括弧の前で改行しない() {
        var split = FormLayout.JAPANESE_KINSOKU;
        assertFalse(split.isSplitCharacter(0, 0, 2, "あ。".toCharArray(), null));
        assertFalse(split.isSplitCharacter(0, 0, 2, "あ、".toCharArray(), null));
        assertFalse(split.isSplitCharacter(0, 0, 2, "あ）".toCharArray(), null));
        assertFalse(split.isSplitCharacter(0, 0, 2, "（あ".toCharArray(), null), "開き括弧の直後");
        assertTrue(split.isSplitCharacter(0, 0, 2, "あい".toCharArray(), null));
    }

    @Test
    void 英語金額枠で通貨と金額が同一行に収まる() throws Exception {
        BaseFont base = new com.ses.common.util.PdfFontUtils(new PdfProperties()).resolveCjkFont();
        FormLayout.Header header = new FormLayout.Header(
                "Quotation", "Q-202612-0001", LocalDate.of(2026, 12, 20),
                new AddresseeSnapshot("Customer Inc.", null, null, null, null), issuer(),
                "Subject", "Quoted Amount (Monthly, incl. tax)", new BigDecimal("1760000"),
                "Valid Until:", LocalDate.of(2026, 12, 31), false, null, Locale.ENGLISH);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        FormLayout.attach(document, baos, header, base);
        document.open();
        FormLayout.addHeader(document, header, base);
        document.close();
        PdfReader reader = new PdfReader(baos.toByteArray());
        try {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.lines().anyMatch(l -> l.contains("JPY 1,760,000-")),
                    "通貨と金額が同一行: " + text);
        } finally {
            reader.close();
        }
    }

    @Test
    void 角印は発行者ブロック横に並び縦空間を消費しない() throws Exception {
        byte[] sealPng = pngBytes(120, 120);
        float withoutSeal = headerRemaining(null);
        float withSeal = headerRemaining(sealPng);
        // 縦積みなら48pt以上減る。横並びなら発行者行数分の高さに収まり差は小さい
        assertTrue(withoutSeal - withSeal < 24,
                "角印で消費する縦空間が小さいこと: without=" + withoutSeal + " with=" + withSeal);
    }

    private float headerRemaining(byte[] sealPng) throws Exception {
        BaseFont base = new com.ses.common.util.PdfFontUtils(new PdfProperties()).resolveCjkFont();
        FormLayout.Header header = new FormLayout.Header(
                "請求書", "INV-202612-0001", LocalDate.of(2026, 12, 20),
                new AddresseeSnapshot("株式会社顧客", null, null, null, null), issuer(),
                "2026年11月分 業務委託料", "ご請求金額（税込）", new BigDecimal("1100000"),
                "お支払期限:", LocalDate.of(2026, 12, 31), false, null, Locale.JAPANESE)
                .withImages(null, sealPng);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        com.lowagie.text.pdf.PdfWriter writer = FormLayout.attach(document, baos, header, base);
        document.open();
        FormLayout.addHeader(document, header, base);
        float remaining = writer.getVerticalPosition(true);
        document.close();
        return remaining;
    }

    private static byte[] pngBytes(int width, int height) throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(
                width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
