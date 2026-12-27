package com.ses.common.util;

import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfWriter;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.ses.config.PdfProperties;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 帳票PDFフォント欠字ガード（PR #961 review 高3）。
 *
 * <p>同梱 ipaexg.ttf はハングルを含まず簡体字も一部欠けるため、zh/ko の
 * 請求書・作業報告書・見積書・注文請書ラベルが欠字になっていた。zh/ko は
 * Noto Sans CJK サブセット（scripts/subset-noto-cjk.py で再生成）を使う。
 * 本テストは「描画言語ラベル全文字が使用フォントの cmap に収録されている」
 * ことを固定する。ラベル追加やフォント差し替えで欠字が再発したら落ちる。
 * 定期管理レポートPDFが表示言語で描く managementReport.* も対象（#1338。
 * 言語別フォントへ切り替えていなかったため zh/ko で欠字になっていた）。
 *
 * <p>実データ（宛名・担当者名）の漢字も対象（PR #961 再review 中1）。
 * サブセット文字集合が JIS X 0208（shift_jis）止まりだったため、
 * CP932 拡張の人名漢字「髙」「濵」等が zh/ko どちらにも無く、宛名
 * 「髙橋」が「橋」になり得た。ja 用 ipaexg.ttf の漢字は zh/ko でも
 * 全て描画できることを不変条件として固定する。
 */
class PdfFontCoverageGuardTest {

    private static final String IPA_FONT = "/fonts/ipaexg.ttf";
    private static final String ZH_FONT = "/fonts/noto-sans-cjk-sc-subset.otf";
    private static final String KO_FONT = "/fonts/noto-sans-cjk-kr-subset.otf";

    @Test
    void 全言語の帳票ラベル全文字が使用フォントのcmapに収録されている() throws Exception {
        Set<Integer> jaLabels = labelChars("/messages.properties");
        Set<Integer> enLabels = labelChars("/messages_en.properties");
        Set<Integer> zhLabels = labelChars("/messages_zh_CN.properties");
        Set<Integer> koLabels = labelChars("/messages_ko.properties");
        Set<Integer> literals = pdfImplLiteralChars();

        Set<Integer> ipa = cmapCodepoints(IPA_FONT);
        assertCovered("ipaexg (ja)", ipa, jaLabels);
        assertCovered("ipaexg (en)", ipa, enLabels);

        // zh/ko サブセットは全バンドルのラベルと実装リテラルを共通収録する
        // （顧客名等の実データが他言語文字でも欠字にならないため）。
        Set<Integer> allLabels = new HashSet<>();
        allLabels.addAll(jaLabels);
        allLabels.addAll(enLabels);
        allLabels.addAll(zhLabels);
        allLabels.addAll(koLabels);
        allLabels.addAll(literals);
        assertCovered("Noto Sans CJK SC subset (zh)", cmapCodepoints(ZH_FONT), allLabels);
        assertCovered("Noto Sans CJK KR subset (ko)", cmapCodepoints(KO_FONT), allLabels);
    }

    @Test
    void zhKoフォントは実データ想定範囲を収録している() throws Exception {
        Set<Integer> zh = cmapCodepoints(ZH_FONT);
        Set<Integer> ko = cmapCodepoints(KO_FONT);

        // ハングル音節は全て収録（ko）。簡体字・かな・常用漢字は両方。
        for (int cp = 0xAC00; cp <= 0xD7A3; cp++) {
            assertTrue(ko.contains(cp),
                    "ko font missing hangul syllable U+" + Integer.toHexString(cp));
        }
        for (String sample : new String[]{"业务委托费发票报价单订单确认书作业报告书",
                "請求書作業報告書見積書注文請書あいうえおアイウエオ"}) {
            assertCovered("zh font sample", zh, codepoints(sample));
            assertCovered("ko font sample", ko, codepoints(sample));
        }
        assertCovered("ko font sample", ko, codepoints("청구서작업보고서견적서주문확인서"));

        // 人名漢字（JIS X 0208 外・CP932 拡張）。宛名等の実データで
        // 実際に現れる字が zh/ko 両方に収録されていること。
        String personalNameKanji = "髙橋﨑濵瀨桒栁彅";
        assertCovered("zh font 人名漢字", zh, codepoints(personalNameKanji));
        assertCovered("ko font 人名漢字", ko, codepoints(personalNameKanji));
        // CP932 拡張の記号（会社名等のローマ数字）も同種の欠字だった。
        String romanNumerals = "ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅰⅱⅲⅳⅴⅵⅶⅷⅸⅹ";
        assertCovered("zh font ローマ数字", zh, codepoints(romanNumerals));
        assertCovered("ko font ローマ数字", ko, codepoints(romanNumerals));

        // 不変条件: ja 用 ipaexg.ttf で描画できる漢字（CJK統合・拡張・
        // 互換漢字）は zh/ko サブセットでも全て描画できる。
        Set<Integer> ipaKanji = cmapCodepoints(IPA_FONT).stream()
                .filter(PdfFontCoverageGuardTest::isCjkKanji)
                .collect(Collectors.toSet());
        assertTrue(ipaKanji.size() > 10000,
                "ipaexg 漢字が読めていない: " + ipaKanji.size());
        assertCovered("Noto Sans CJK SC subset (zh) ipaexg漢字", zh, ipaKanji);
        assertCovered("Noto Sans CJK KR subset (ko) ipaexg漢字", ko, ipaKanji);
    }

    private static boolean isCjkKanji(int cp) {
        return (cp >= 0x3400 && cp <= 0x4DBF)      // CJK統合漢字拡張A
                || (cp >= 0x4E00 && cp <= 0x9FFF)  // CJK統合漢字
                || (cp >= 0xF900 && cp <= 0xFAFF)  // CJK互換漢字
                || (cp >= 0x20000 && cp <= 0x2FA1F); // 拡張B以降・互換漢字補助
    }

    @Test
    void zhKoラベルが生成PDFからテキスト抽出できる() throws Exception {
        PdfFontUtils fonts = new PdfFontUtils(new PdfProperties());
        String zhText = extractText(fonts.resolveCjkFont(Locale.SIMPLIFIED_CHINESE),
                "发票 作业报告书 报价单 订单确认书 业务委托费");
        assertTrue(zhText.contains("发票"), zhText);
        assertTrue(zhText.contains("作业报告书"), zhText);
        assertTrue(zhText.contains("业务委托费"), zhText);

        String koText = extractText(fonts.resolveCjkFont(Locale.KOREAN),
                "청구서 작업 보고서 견적서 주문 확인서");
        assertTrue(koText.contains("청구서"), koText);
        assertTrue(koText.contains("작업"), koText);
        assertTrue(koText.contains("견적서"), koText);
    }

    @Test
    void zhKoラベルが生成PDFに実際に描画される() throws Exception {
        // #996: CID と GID がずれたサブセットでは抽出は正しいのに
        // 漢字・かな・ハングルが画面上で空白になった。描画画素で固定する。
        PdfFontUtils fonts = new PdfFontUtils(new PdfProperties());
        assertRendered(fonts.resolveCjkFont(Locale.SIMPLIFIED_CHINESE),
                "发票请求书作业报告书月度管理报表销售额あいうえお");
        assertRendered(fonts.resolveCjkFont(Locale.KOREAN),
                "청구서작업보고서견적서주문확인서월간관리보고서매출");
    }

    private static void assertRendered(BaseFont baseFont, String text) throws Exception {
        byte[] pdf = renderPdf(baseFont, text);
        try (org.apache.pdfbox.pdmodel.PDDocument document =
                     org.apache.pdfbox.Loader.loadPDF(pdf)) {
            java.awt.image.BufferedImage image =
                    new org.apache.pdfbox.rendering.PDFRenderer(document)
                            .renderImageWithDPI(0, 100);
            long dark = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if ((image.getRGB(x, y) & 0xFFFFFF) < 0x808080) {
                        dark++;
                    }
                }
            }
            assertTrue(dark > 1000,
                    "CJK文字が描画されていない（空白）: dark=" + dark + " text=" + text);
        }
    }

    @Test
    void zhKoで人名漢字が生成PDFからテキスト抽出できる() throws Exception {
        // 宛名等の実データ想定。欠字だと抽出テキストから字が落ちる
        // （「髙橋」が「橋」になる）ため、抽出結果で固定する。
        PdfFontUtils fonts = new PdfFontUtils(new PdfProperties());
        String names = "髙橋 﨑濵 瀨 桒栁彅";
        for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.KOREAN}) {
            String text = extractText(fonts.resolveCjkFont(locale), names);
            for (String name : names.split(" ")) {
                assertTrue(text.contains(name),
                        locale + " PDFから「" + name + "」が抽出できない: " + text);
            }
        }
    }

    @Test
    void 言語別フォントはキャッシュが分離されている() {
        PdfFontUtils fonts = new PdfFontUtils(new PdfProperties());
        BaseFont zh = fonts.resolveCjkFont(Locale.SIMPLIFIED_CHINESE);
        BaseFont ko = fonts.resolveCjkFont(Locale.KOREAN);
        BaseFont ja = fonts.resolveCjkFont(Locale.JAPANESE);
        assertTrue(zh.getPostscriptFontName().contains("CJKsc"), zh.getPostscriptFontName());
        assertTrue(ko.getPostscriptFontName().contains("CJKkr"), ko.getPostscriptFontName());
        assertTrue(ja.getPostscriptFontName().toLowerCase(Locale.ROOT).contains("ipaex"),
                ja.getPostscriptFontName());
        // 2回目は同一インスタンス（キャッシュ）。言語を跨いで混ざらない。
        assertTrue(zh == fonts.resolveCjkFont(Locale.SIMPLIFIED_CHINESE));
        assertTrue(ko == fonts.resolveCjkFont(Locale.KOREAN));
        assertTrue(ja == fonts.resolveCjkFont());
    }

    @Test
    void 代替フォントで𠮷が全言語で描画とテキスト抽出でき通常文字は単一chunkのままになる_1515() throws Exception {
        PdfFontUtils fonts = new PdfFontUtils(new PdfProperties());
        BaseFont ja = fonts.resolveCjkFont(Locale.JAPANESE);
        assertTrue(PdfFontUtils.isGlyphSupported(ja, 0x20BB7), "𠮷が代替フォントに収録されていること");
        assertTrue(!PdfFontUtils.isGlyphSupported(ja, 0x1F600), "絵文字は従来どおり非対応であること");

        // 既定フォントに全てある文字列は1 chunkのまま（見た目・改行を変えない）。
        com.lowagie.text.Phrase normalPhrase = PdfFontUtils.phrase("山田太郎", new Font(ja, 12));
        assertTrue(normalPhrase.getChunks().size() == 1, "chunk数=" + normalPhrase.getChunks().size());
        assertTrue(((com.lowagie.text.Chunk) normalPhrase.getChunks().get(0)).getFont().getBaseFont() == ja);

        // 「𠮷」だけを描くPDFの画素で、空白ではなく実字形が埋め込まれていることを確かめる。
        for (Locale locale : new Locale[]{Locale.JAPANESE, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN}) {
            BaseFont base = fonts.resolveCjkFont(locale);
            byte[] pdf = renderFallbackPdf(base, "𠮷野 花");
            try (PdfReader reader = new PdfReader(pdf)) {
                String extracted = new PdfTextExtractor(reader).getTextFromPage(1);
                assertTrue(extracted.contains("𠮷野"), locale + " 抽出失敗: " + extracted);
            }
            byte[] glyphOnlyPdf = renderFallbackPdf(base, "𠮷");
            try (org.apache.pdfbox.pdmodel.PDDocument document =
                         org.apache.pdfbox.Loader.loadPDF(glyphOnlyPdf)) {
                java.awt.image.BufferedImage image =
                        new org.apache.pdfbox.rendering.PDFRenderer(document)
                                .renderImageWithDPI(0, 120);
                long dark = 0;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        if ((image.getRGB(x, y) & 0xFFFFFF) < 0x808080) {
                            dark++;
                        }
                    }
                }
                assertTrue(dark > 80, locale + " 𠮷の字形が描画されていない: dark=" + dark);
            }
        }
    }

    private static byte[] renderFallbackPdf(BaseFont baseFont, String text) throws Exception {
        Document document = new Document();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PdfWriter.getInstance(document, baos);
        document.open();
        document.add(PdfFontUtils.paragraph(text, new Font(baseFont, 24)));
        document.close();
        return baos.toByteArray();
    }

    // ===== helpers =====

    private static String extractText(BaseFont baseFont, String text) throws Exception {
        try (PdfReader reader = new PdfReader(renderPdf(baseFont, text))) {
            return new PdfTextExtractor(reader).getTextFromPage(1);
        }
    }

    private static byte[] renderPdf(BaseFont baseFont, String text) throws Exception {
        Document document = new Document();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        PdfWriter.getInstance(document, baos);
        document.open();
        document.add(new Paragraph(text, new Font(baseFont, 24)));
        document.close();
        return baos.toByteArray();
    }

    private static Set<Integer> codepoints(String text) {
        return text.codePoints().boxed().collect(Collectors.toSet());
    }

    private static void assertCovered(String fontName, Set<Integer> cmap,
                                      Set<Integer> required) {
        String missing = required.stream()
                .filter(cp -> !cmap.contains(cp))
                .sorted()
                .map(cp -> new String(Character.toChars(cp))
                        + "(U+" + Integer.toHexString(cp).toUpperCase(Locale.ROOT) + ")")
                .collect(Collectors.joining(" "));
        assertTrue(missing.isEmpty(),
                () -> fontName + " に欠字があります: " + missing
                        + "（scripts/subset-noto-cjk.py で再生成してください）");
    }

    /** messages バンドルの *.pdf.* と managementReport.* ラベル値の全文字。 */
    private static Set<Integer> labelChars(String resource) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = PdfFontCoverageGuardTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                fail("resource not found: " + resource);
            }
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        Set<Integer> chars = new HashSet<>();
        properties.forEach((key, value) -> {
            if (Pattern.matches("([A-Za-z]+\\.pdf\\.|managementReport\\.).+", String.valueOf(key))) {
                String.valueOf(value).codePoints().forEach(chars::add);
            }
        });
        assertTrue(chars.size() > 40, resource + " の pdf ラベルが読めていない: " + chars.size());
        return chars;
    }

    /**
     * 帳票PDF実装と共通帳票部品の文字列リテラル中の非ASCII文字
     * （zh/ko ハードコード件名・再発行印・日付書式等）。
     */
    private static Set<Integer> pdfImplLiteralChars() throws IOException {
        Set<Integer> chars = new HashSet<>();
        Pattern literal = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> files = Files.list(
                Path.of("src/main/java/com/ses/service/impl"))) {
            files.filter(p -> p.getFileName().toString().endsWith("PdfServiceImpl.java"))
                    .forEach(sources::add);
        }
        try (Stream<Path> files = Files.list(
                Path.of("src/main/java/com/ses/common/form"))) {
            files.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .forEach(sources::add);
        }
        // 定期管理レポートPDF（#1338）の日本語既定ラベル等のリテラル
        sources.add(Path.of("src/main/java/com/ses/service/report/impl/"
                + "ReportDocumentServiceImpl.java"));
        for (Path file : sources) {
            Matcher matcher = literal.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (matcher.find()) {
                matcher.group().codePoints().filter(cp -> cp > 0x7F).forEach(chars::add);
            }
        }
        assertTrue(chars.size() > 100, "PDF実装リテラルが読めていない: " + chars.size());
        return chars;
    }

    /** フォント cmap（format 12 / 4）から収録コードポイント集合を読む。 */
    private static Set<Integer> cmapCodepoints(String resource) throws IOException {
        byte[] font = null;
        try (InputStream in = PdfFontCoverageGuardTest.class.getResourceAsStream(resource)) {
            if (in != null) {
                font = in.readAllBytes();
            }
        }
        if (font == null) {
            // 実体は .otf.gz.b64（gzip+base64 テキスト）で同梱される
            try (InputStream in = PdfFontCoverageGuardTest.class
                    .getResourceAsStream(resource + ".gz.b64")) {
                if (in == null) {
                    fail("resource not found: " + resource);
                }
                byte[] decoded = java.util.Base64.getMimeDecoder().decode(
                        new String(in.readAllBytes(), StandardCharsets.US_ASCII));
                try (java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(
                        new java.io.ByteArrayInputStream(decoded))) {
                    font = gz.readAllBytes();
                }
            }
        }
        int numTables = u16(font, 4);
        int cmapOffset = -1;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            String tag = new String(font, record, 4, StandardCharsets.US_ASCII);
            if ("cmap".equals(tag)) {
                cmapOffset = (int) u32(font, record + 8);
                break;
            }
        }
        assertTrue(cmapOffset >= 0, resource + " に cmap テーブルがありません");

        int numSubtables = u16(font, cmapOffset + 2);
        int format12 = -1;
        int format4 = -1;
        for (int i = 0; i < numSubtables; i++) {
            int record = cmapOffset + 4 + i * 8;
            int subtable = cmapOffset + (int) u32(font, record + 4);
            int format = u16(font, subtable);
            if (format == 12) {
                format12 = subtable;
            } else if (format == 4) {
                format4 = subtable;
            }
        }
        if (format12 >= 0) {
            return parseCmapFormat12(font, format12);
        }
        assertTrue(format4 >= 0, resource + " に cmap format 12/4 がありません");
        return parseCmapFormat4(font, format4);
    }

    private static Set<Integer> parseCmapFormat12(byte[] font, int offset) {
        Set<Integer> codepoints = new HashSet<>();
        long nGroups = u32(font, offset + 12);
        for (int i = 0; i < nGroups; i++) {
            int group = offset + 16 + i * 12;
            long start = u32(font, group);
            long end = u32(font, group + 4);
            long startGlyph = u32(font, group + 8);
            for (long cp = start; cp <= end; cp++) {
                if (startGlyph + (cp - start) != 0) {
                    codepoints.add((int) cp);
                }
            }
        }
        return codepoints;
    }

    private static Set<Integer> parseCmapFormat4(byte[] font, int offset) {
        Set<Integer> codepoints = new HashSet<>();
        int segCount = u16(font, offset + 6) / 2;
        int endCodes = offset + 14;
        int startCodes = endCodes + 2 * segCount + 2;
        int idDeltas = startCodes + 2 * segCount;
        int idRangeOffsets = idDeltas + 2 * segCount;
        for (int seg = 0; seg < segCount; seg++) {
            int end = u16(font, endCodes + seg * 2);
            int start = u16(font, startCodes + seg * 2);
            int delta = (short) u16(font, idDeltas + seg * 2);
            int rangeOffset = u16(font, idRangeOffsets + seg * 2);
            for (int cp = start; cp <= end && cp != 0xFFFF; cp++) {
                int glyph;
                if (rangeOffset == 0) {
                    glyph = (cp + delta) & 0xFFFF;
                } else {
                    int glyphIndex = idRangeOffsets + seg * 2 + rangeOffset
                            + 2 * (cp - start);
                    glyph = u16(font, glyphIndex);
                    if (glyph != 0) {
                        glyph = (glyph + delta) & 0xFFFF;
                    }
                }
                if (glyph != 0) {
                    codepoints.add(cp);
                }
            }
        }
        return codepoints;
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static long u32(byte[] data, int offset) {
        return ((long) u16(data, offset) << 16) | u16(data, offset + 2);
    }
}
