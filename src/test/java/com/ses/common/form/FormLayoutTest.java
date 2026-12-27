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

    @Test
    void 顧客名と件名と明細に𠮷を含んでも消えずに出力される_1515() throws Exception {
        BaseFont base = new com.ses.common.util.PdfFontUtils(new PdfProperties()).resolveCjkFont();
        FormLayout.Header header = new FormLayout.Header(
                "請求書", "INV-202612-1515", LocalDate.of(2026, 12, 27),
                new AddresseeSnapshot("𠮷野商事株式会社", null, "𠮷田 花子", null, null), issuer(),
                "𠮷野様向け 業務委託料", "ご請求金額（税込）", new BigDecimal("1100000"),
                "お支払期限:", LocalDate.of(2027, 1, 31), false, null, Locale.JAPANESE);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        FormLayout.attach(document, baos, header, base);
        document.open();
        FormLayout.addHeader(document, header, base);
        PdfPTable table = FormLayout.styledTable(new float[]{1, 3, 1},
                new String[]{"No", "品目・内容", "金額"},
                FormLayout.headerFont(base), FormLayout.normalFont(base));
        table.addCell(FormLayout.centerCell("1", FormLayout.normalFont(base)));
        table.addCell(FormLayout.textCell("作業者: 𠮷野 花", FormLayout.normalFont(base)));
        table.addCell(FormLayout.rightCell("1,000,000", FormLayout.normalFont(base)));
        document.add(table);
        document.close();
        try (PdfReader reader = new PdfReader(baos.toByteArray())) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertTrue(text.contains("𠮷野商事株式会社"), text);
            assertTrue(text.contains("𠮷田 花子 様"), text);
            assertTrue(text.contains("𠮷野様向け"), text);
            assertTrue(text.contains("作業者: 𠮷野 花"), text);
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
    void normalizeLocale_地域なしzhはzh_CNへ寄せ対応言語は変えず未対応言語はjaへ寄せる() {
        // #997: 文言束は messages_zh_CN だけのため、lang=zh のままでは
        // MessageSource が基底（日本語）へ落ち、見出しだけ日本語になっていた
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                FormLayout.normalizeLocale(Locale.forLanguageTag("zh")));
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                FormLayout.normalizeLocale(Locale.forLanguageTag("zh-TW")));
        assertEquals(Locale.SIMPLIFIED_CHINESE,
                FormLayout.normalizeLocale(Locale.SIMPLIFIED_CHINESE));
        assertEquals(Locale.KOREAN, FormLayout.normalizeLocale(Locale.KOREAN));
        assertEquals(Locale.US, FormLayout.normalizeLocale(Locale.US));
        assertEquals(Locale.JAPANESE, FormLayout.normalizeLocale(Locale.JAPANESE));
        assertEquals(Locale.JAPANESE, FormLayout.normalizeLocale(null));
        // #1252: 対応言語以外は日本語へ寄せる（束だけ日本語へ落ちて
        // 「消費税（消費税）」と併記が重なる食い違いを防ぐ）
        assertEquals(Locale.JAPANESE,
                FormLayout.normalizeLocale(Locale.forLanguageTag("fr")));
        assertEquals(Locale.JAPANESE,
                FormLayout.normalizeLocale(Locale.forLanguageTag("de-DE")));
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

    @Test
    void ロゴと角印が発行日行に重ならない() throws Exception {
        // #995: ロゴ画像の上端が「発行日」行の下部を隠していた。
        // テキスト抽出では読めるため、描画結果の画素で隙間を確かめる。
        java.awt.image.BufferedImage withBoth = renderHeaderImage(
                pngBytes(400, 120, 0xFF0000), pngBytes(120, 120, 0x0000FF));
        int logoTop = firstRowWith(withBoth, rgb -> (rgb >> 16 & 0xFF) > 200 && (rgb & 0xFF) < 80);
        int sealTop = firstRowWith(withBoth, rgb -> (rgb & 0xFF) > 200 && (rgb >> 16 & 0xFF) < 80);
        int logoBottom = lastRowWith(withBoth, rgb -> (rgb >> 16 & 0xFF) > 200 && (rgb & 0xFF) < 80);
        int issueDateBottom = lastDarkRowAbove(withBoth, logoTop);
        assertTrue(logoTop - issueDateBottom >= 8,
                "ロゴと発行日行の間に隙間があること: logoTop=" + logoTop
                        + " issueDateBottom=" + issueDateBottom);
        assertTrue(sealTop - logoBottom >= 8,
                "角印とロゴの間に隙間があること: sealTop=" + sealTop
                        + " logoBottom=" + logoBottom);

        // ロゴ無し・角印のみでも発行日行に密着しない（同型）
        java.awt.image.BufferedImage sealOnly = renderHeaderImage(
                null, pngBytes(120, 120, 0x0000FF));
        int sealOnlyTop = firstRowWith(sealOnly, rgb -> (rgb & 0xFF) > 200 && (rgb >> 16 & 0xFF) < 80);
        int sealOnlyIssueDateBottom = lastDarkRowAbove(sealOnly, sealOnlyTop);
        assertTrue(sealOnlyTop - sealOnlyIssueDateBottom >= 8,
                "角印と発行日行の間に隙間があること: sealTop=" + sealOnlyTop
                        + " issueDateBottom=" + sealOnlyIssueDateBottom);
    }

    private java.awt.image.BufferedImage renderHeaderImage(byte[] logoPng, byte[] sealPng)
            throws Exception {
        BaseFont base = new com.ses.common.util.PdfFontUtils(new PdfProperties()).resolveCjkFont();
        FormLayout.Header header = new FormLayout.Header(
                "請求書", "INV-202612-0001", LocalDate.of(2026, 12, 22),
                new AddresseeSnapshot("株式会社顧客", null, null, null, null), issuer(),
                "2026年11月分 業務委託料", "ご請求金額（税込）", new BigDecimal("1100000"),
                "お支払期限:", LocalDate.of(2026, 12, 31), false, null, Locale.JAPANESE)
                .withImages(logoPng, sealPng);
        Document document = FormLayout.newDocument();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        FormLayout.attach(document, baos, header, base);
        document.open();
        FormLayout.addHeader(document, header, base);
        document.close();
        try (org.apache.pdfbox.pdmodel.PDDocument pdf =
                     org.apache.pdfbox.Loader.loadPDF(baos.toByteArray())) {
            return new org.apache.pdfbox.rendering.PDFRenderer(pdf)
                    .renderImageWithDPI(0, 150);
        }
    }

    private static int firstRowWith(java.awt.image.BufferedImage image,
                                    java.util.function.IntPredicate predicate) {
        for (int y = 0; y < image.getHeight(); y++) {
            if (rowHas(image, y, predicate)) {
                return y;
            }
        }
        return -1;
    }

    private static int lastRowWith(java.awt.image.BufferedImage image,
                                   java.util.function.IntPredicate predicate) {
        for (int y = image.getHeight() - 1; y >= 0; y--) {
            if (rowHas(image, y, predicate)) {
                return y;
            }
        }
        return -1;
    }

    private static boolean rowHas(java.awt.image.BufferedImage image, int y,
                                  java.util.function.IntPredicate predicate) {
        for (int x = image.getWidth() / 2; x < image.getWidth(); x++) {
            if (predicate.test(image.getRGB(x, y))) {
                return true;
            }
        }
        return false;
    }

    /** 指定行より上にある右半分の文字（暗い画素）の最下行。 */
    private static int lastDarkRowAbove(java.awt.image.BufferedImage image, int aboveRow) {
        for (int y = aboveRow - 1; y >= 0; y--) {
            int dark = 0;
            for (int x = image.getWidth() / 2; x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                int sum = (rgb >> 16 & 0xFF) + (rgb >> 8 & 0xFF) + (rgb & 0xFF);
                if (sum < 300) {
                    dark++;
                }
            }
            if (dark > 3) {
                return y;
            }
        }
        return -1;
    }

    private static byte[] pngBytes(int width, int height, int rgb) throws Exception {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(
                width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        return out.toByteArray();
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
