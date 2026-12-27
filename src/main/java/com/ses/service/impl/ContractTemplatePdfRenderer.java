package com.ses.service.impl;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.contract.ContractTemplateFields;
import com.ses.common.form.FormFormats;
import com.ses.common.form.FormLayout;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 契約書テンプレートHTMLの許可タグだけを解釈してPDFにする小変換（#829）。
 *
 * <p>依存は足さず OpenPDF で描く。許可タグは見出し h1〜h3・段落・改行・太字・下線・
 * 斜体・箇条書き（ul/ol/li）・表（table/tr/th/td）・改ページ
 * （{@code class="page-break"} または {@code page-break-after} を含む要素）。
 * 許可外タグはタグだけ落として本文を残す。外部リソース・スクリプトの遮断は
 * 呼び出し側のサニタイズが担い、ここでは img/link/a の参照先を一切読まない。
 *
 * <p>全ページのフッタに契約番号と「n / 全体」を出し、末尾に甲乙の署名欄を付ける。
 * CloudSign締結済みの再出力では電子署名の表示と締結日を署名欄に出す。
 */
final class ContractTemplatePdfRenderer {

    /** 署名欄の文言（呼び出し側が利用者言語で解決する）。 */
    record SignatureLabels(String heading, String partyA, String partyB,
                           String signatureLine, String electronicSigned, String signedDate) {
        static SignatureLabels japanese() {
            return new SignatureLabels("署名欄", "甲", "乙", "記名・押印", "電子署名により締結", "締結日");
        }
    }

    /** 署名欄に出す当事者情報。空項目は行ごと出さない。 */
    record Party(String name, String address, String representativeTitle, String representativeName) {
    }

    record Signature(Party partyA, Party partyB, boolean electronicSigned, LocalDate signedDate) {
    }

    private static final Pattern TOKEN = Pattern.compile(
            "<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>|([^<]+)", Pattern.DOTALL);
    private static final Pattern COLSPAN = Pattern.compile("colspan\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy年M月d日");

    private final BaseFont baseFont;
    private final String contractNo;
    private final SignatureLabels labels;
    /** 署名欄ラベルの言語。システム生成の区切りコロンの書式（zh/ko は全角）に使う。 */
    private final Locale locale;

    ContractTemplatePdfRenderer(BaseFont baseFont, String contractNo, SignatureLabels labels) {
        this(baseFont, contractNo, labels, Locale.JAPANESE);
    }

    ContractTemplatePdfRenderer(BaseFont baseFont, String contractNo, SignatureLabels labels,
                                Locale locale) {
        this.baseFont = baseFont;
        this.contractNo = contractNo == null ? "" : contractNo;
        this.labels = labels == null ? SignatureLabels.japanese() : labels;
        this.locale = locale == null ? Locale.JAPANESE : locale;
    }

    /** HTML本文＋署名欄をPDFバイト列にする。 */
    byte[] render(String html, String paperSize, String title, Signature signature) throws DocumentException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        renderTo(html, paperSize, title, signature, out);
        return out.toByteArray();
    }

    void renderTo(String html, String paperSize, String title, Signature signature, OutputStream out)
            throws DocumentException {
        float[] margins = marginsFor(paperSize);
        Document document = new Document(pageSize(paperSize),
                margins[0], margins[0], margins[1], margins[1]);
        PdfWriter writer = PdfWriter.getInstance(document, out);
        writer.setPageEvent(new FooterEvent(baseFont, contractNo, margins[0]));
        if (title != null && !title.isBlank()) {
            document.addTitle(title);
        }
        document.addCreator("SES Manager Pro");
        document.open();
        try {
            new HtmlBlocks(document).add(html == null ? "" : html);
            if (signature != null) {
                addSignature(document, signature);
            }
        } finally {
            document.close();
        }
    }

    /**
     * 用紙幅に連動した余白 {左右, 上下}（#874）。A5/B5でA4と同じ50/55ptだと
     * 本文幅が狭くなり署名欄などが折り返すため、用紙に合わせて縮める。
     */
    static float[] marginsFor(String paperSize) {
        String normalized = ContractTemplateFields.normalizePaperSize(paperSize);
        return switch (normalized == null ? ContractTemplateFields.DEFAULT_PAPER_SIZE : normalized) {
            case "A5" -> new float[]{36, 42};
            case "B5" -> new float[]{42, 48};
            default -> new float[]{50, 55};
        };
    }

    static Rectangle pageSize(String paperSize) {
        String normalized = ContractTemplateFields.normalizePaperSize(paperSize);
        return switch (normalized == null ? ContractTemplateFields.DEFAULT_PAPER_SIZE : normalized) {
            case "A5" -> PageSize.A5;
            case "B5" -> PageSize.B5;
            default -> PageSize.A4;
        };
    }

    // ---- 署名欄 ----

    private void addSignature(Document document, Signature signature) throws DocumentException {
        // 見出し・電子署名表示・甲乙欄を改ページで分断させない（#874）
        List<Element> block = new ArrayList<>();
        Paragraph heading = paragraph(labels.heading(), font(12, Font.BOLD), 24, 10);
        block.add(heading);
        if (signature.electronicSigned()) {
            StringBuilder line = new StringBuilder(labels.electronicSigned());
            if (signature.signedDate() != null) {
                line.append("（").append(labels.signedDate())
                        .append(FormFormats.labelSeparator(locale))
                        .append(signature.signedDate().format(DATE_FORMAT)).append("）");
            }
            block.add(paragraph(line.toString(), font(10, Font.BOLD), 0, 10));
        }
        PdfPTable table = new PdfPTable(2);
        table.setWidthPercentage(100);
        // 情報行と記名・押印行を分けることで、住所行数が違っても
        // 甲乙の記名・押印欄の下端が揃う
        table.addCell(signatureInfoCell(labels.partyA(), signature.partyA()));
        table.addCell(signatureInfoCell(labels.partyB(), signature.partyB()));
        if (!signature.electronicSigned()) {
            table.addCell(signatureLineCell());
            table.addCell(signatureLineCell());
        }
        block.add(table);
        document.add(FormLayout.keepTogether(block));
    }

    private PdfPCell signatureInfoCell(String partyLabel, Party party) {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setPaddingRight(18);
        cell.setVerticalAlignment(Element.ALIGN_TOP);
        cell.addElement(paragraph(partyLabel, font(10, Font.BOLD), 0, 6));
        if (party != null) {
            if (hasText(party.address())) {
                cell.addElement(paragraph(party.address(), font(10, Font.NORMAL), 0, 2));
            }
            if (hasText(party.name())) {
                cell.addElement(paragraph(party.name(), font(11, Font.BOLD), 0, 2));
            }
            String representative = join(party.representativeTitle(), party.representativeName());
            if (hasText(representative)) {
                cell.addElement(paragraph(representative, font(10, Font.NORMAL), 0, 2));
            }
        }
        return cell;
    }

    /**
     * 記名・押印欄。下線は固定文字数（"_"×30）ではなくセル下罫線で描くため、
     * A5等の狭い用紙でも折り返さず列幅いっぱいに引かれる（#874）。
     */
    private PdfPCell signatureLineCell() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setPaddingRight(18);
        cell.setVerticalAlignment(Element.ALIGN_BOTTOM);
        cell.addElement(paragraph(labels.signatureLine() + FormFormats.colonMark(locale),
                font(10, Font.NORMAL), 18, 0));
        PdfPTable line = new PdfPTable(1);
        line.setWidthPercentage(100);
        PdfPCell lineCell = new PdfPCell(new Phrase(" "));
        lineCell.setBorder(Rectangle.BOTTOM);
        lineCell.setBorderWidth(0.75f);
        lineCell.setFixedHeight(18);
        line.addCell(lineCell);
        cell.addElement(line);
        return cell;
    }

    // ---- フッタ（契約番号＋ n / 全体） ----

    private static final class FooterEvent extends PdfPageEventHelper {
        private final BaseFont base;
        private final String contractNo;
        private final float margin;
        private PdfTemplate totalTemplate;

        FooterEvent(BaseFont base, String contractNo, float margin) {
            this.base = base;
            this.contractNo = contractNo;
            this.margin = margin;
        }

        @Override
        public void onOpenDocument(PdfWriter writer, Document document) {
            totalTemplate = writer.getDirectContent().createTemplate(40, 14);
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Rectangle page = document.getPageSize();
            cb.saveState();
            cb.setColorFill(Color.DARK_GRAY);
            if (!contractNo.isBlank()) {
                ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                        new Phrase(contractNo, new Font(base, 9, Font.NORMAL, Color.DARK_GRAY)),
                        margin, 30, 0);
            }
            String footer = writer.getPageNumber() + " / ";
            float footerWidth = base.getWidthPoint(footer, 9);
            // 総ページ数の桁数分を見込んで右端（余白位置）に揃える（固定-18のずれ防止）
            float totalReserve = base.getWidthPoint("8", 9)
                    * String.valueOf(writer.getPageNumber()).length();
            float x = page.getWidth() - margin - footerWidth - totalReserve;
            cb.beginText();
            cb.setFontAndSize(base, 9);
            cb.setTextMatrix(x, 30);
            cb.showText(footer);
            cb.endText();
            cb.addTemplate(totalTemplate, x + footerWidth, 30);
            cb.restoreState();
        }

        @Override
        public void onCloseDocument(PdfWriter writer, Document document) {
            if (totalTemplate != null) {
                totalTemplate.beginText();
                totalTemplate.setFontAndSize(base, 9);
                totalTemplate.setColorFill(Color.DARK_GRAY);
                totalTemplate.setTextMatrix(0, 0);
                // onCloseDocument 時点の pageNumber は総ページ数+1
                totalTemplate.showText(String.valueOf(writer.getPageNumber() - 1));
                totalTemplate.endText();
            }
        }
    }

    // ---- HTML許可タグの解釈 ----

    private Font font(float size, int style) {
        return new Font(baseFont, size, style);
    }

    private static Paragraph paragraph(String text, Font font, float before, float after) {
        // 行頭禁則（。、閉じ括弧等）を効かせる（#874）。欠字がある時だけ代替フォントへ切り替える（#1515）。
        Paragraph paragraph = FormLayout.paragraph(text, font);
        paragraph.setLeading(font.getSize() * 1.5f);
        paragraph.setSpacingBefore(before);
        paragraph.setSpacingAfter(after);
        return paragraph;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String join(String first, String second) {
        StringBuilder out = new StringBuilder();
        if (hasText(first)) {
            out.append(first.trim());
        }
        if (hasText(second)) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            out.append(second.trim());
        }
        return out.toString();
    }

    /** インライン装飾の状態。 */
    private record InlineStyle(boolean bold, boolean underline, boolean italic) {
        int fontStyle() {
            int style = Font.NORMAL;
            if (bold) {
                style |= Font.BOLD;
            }
            if (underline) {
                style |= Font.UNDERLINE;
            }
            if (italic) {
                style |= Font.ITALIC;
            }
            return style;
        }
    }

    private final class HtmlBlocks {
        private final Document document;
        private final Deque<String> listStack = new ArrayDeque<>();
        private final Deque<Integer> listCounters = new ArrayDeque<>();
        private Phrase current;
        private float currentSize = 10;
        private int currentStyle = Font.NORMAL;
        private boolean currentCenter;
        private float spacingBefore;
        private float spacingAfter = 6;
        private float indentLeft;
        private InlineStyle inline = new InlineStyle(false, false, false);
        private final Deque<InlineStyle> inlineStack = new ArrayDeque<>();

        // 表の組み立て中状態
        private List<List<CellData>> tableRows;
        private List<CellData> tableRow;
        private Phrase cellPhrase;
        private boolean cellHeader;
        private int cellColspan = 1;

        private record CellData(Phrase phrase, boolean header, int colspan) {
        }

        HtmlBlocks(Document document) {
            this.document = document;
        }

        void add(String html) throws DocumentException {
            Matcher matcher = TOKEN.matcher(html);
            while (matcher.find()) {
                if (matcher.group(4) != null) {
                    appendText(decodeEntities(matcher.group(4)));
                } else {
                    boolean closing = "/".equals(matcher.group(1));
                    String tag = matcher.group(2).toLowerCase(Locale.ROOT);
                    String attributes = matcher.group(3) == null ? "" : matcher.group(3);
                    handleTag(tag, closing, attributes);
                }
            }
            flushBlock();
            flushTable();
        }

        private void handleTag(String tag, boolean closing, String attributes) throws DocumentException {
            switch (tag) {
                case "h1", "h2", "h3" -> {
                    if (!closing) {
                        flushBlock();
                        currentSize = "h1".equals(tag) ? 16 : "h2".equals(tag) ? 13 : 11;
                        currentStyle = Font.BOLD;
                        currentCenter = "h1".equals(tag);
                        spacingBefore = "h1".equals(tag) ? 0 : 14;
                        spacingAfter = 8;
                    } else {
                        flushBlock();
                        resetBlockStyle();
                    }
                }
                case "p", "div", "section", "article", "blockquote" -> {
                    if (isPageBreak(attributes)) {
                        flushBlock();
                        document.newPage();
                    } else if (!closing) {
                        flushBlock();
                        if ("blockquote".equals(tag)) {
                            indentLeft = 18;
                        }
                    } else {
                        flushBlock();
                        resetBlockStyle();
                    }
                }
                case "br" -> appendText("\n");
                case "hr" -> {
                    flushBlock();
                    int ruleChars = Math.max(10, (int) ((document.getPageSize().getWidth()
                            - document.leftMargin() - document.rightMargin()) / 8));
                    Paragraph rule = new Paragraph(
                            FormLayout.chunk("─".repeat(ruleChars), font(8, Font.NORMAL)));
                    rule.setAlignment(Element.ALIGN_CENTER);
                    rule.setSpacingAfter(8);
                    document.add(rule);
                }
                case "b", "strong" -> pushInline(closing, true, false, false);
                case "u" -> pushInline(closing, false, true, false);
                case "i", "em" -> pushInline(closing, false, false, true);
                case "ul", "ol" -> {
                    if (!closing) {
                        flushBlock();
                        listStack.push(tag);
                        listCounters.push(0);
                    } else {
                        flushBlock();
                        if (!listStack.isEmpty()) {
                            listStack.pop();
                            listCounters.pop();
                        }
                        resetBlockStyle();
                    }
                }
                case "li" -> {
                    if (!closing) {
                        flushBlock();
                        indentLeft = 18f * Math.max(1, listStack.size());
                        spacingAfter = 3;
                        String marker = "・";
                        if ("ol".equals(listStack.peek())) {
                            int next = listCounters.pop() + 1;
                            listCounters.push(next);
                            marker = next + ". ";
                        }
                        ensureCurrent();
                        current.add(FormLayout.chunk(marker, font(currentSize, Font.NORMAL)));
                    } else {
                        flushBlock();
                        resetBlockStyle();
                    }
                }
                case "table" -> {
                    if (!closing) {
                        flushBlock();
                        tableRows = new ArrayList<>();
                    } else {
                        flushTable();
                    }
                }
                case "tr" -> {
                    if (tableRows == null) {
                        break;
                    }
                    if (!closing) {
                        tableRow = new ArrayList<>();
                    } else if (tableRow != null) {
                        tableRows.add(tableRow);
                        tableRow = null;
                    }
                }
                case "th", "td" -> {
                    if (tableRows == null) {
                        break;
                    }
                    if (!closing) {
                        cellPhrase = new Phrase();
                        cellHeader = "th".equals(tag);
                        cellColspan = colspan(attributes);
                    } else if (cellPhrase != null) {
                        if (tableRow == null) {
                            tableRow = new ArrayList<>();
                        }
                        tableRow.add(new CellData(cellPhrase, cellHeader, cellColspan));
                        cellPhrase = null;
                    }
                }
                default -> {
                    // 許可外タグ（a/img/span/font 等）はタグだけ落とし、本文は残す。
                }
            }
        }

        private boolean isPageBreak(String attributes) {
            String lower = attributes.toLowerCase(Locale.ROOT);
            return lower.contains("page-break") && (lower.contains("always") || lower.contains("class"));
        }

        private int colspan(String attributes) {
            Matcher matcher = COLSPAN.matcher(attributes);
            if (matcher.find()) {
                try {
                    return Math.max(1, Math.min(10, Integer.parseInt(matcher.group(1))));
                } catch (NumberFormatException ignored) {
                    return 1;
                }
            }
            return 1;
        }

        private void pushInline(boolean closing, boolean bold, boolean underline, boolean italic) {
            if (!closing) {
                inlineStack.push(inline);
                inline = new InlineStyle(inline.bold() || bold, inline.underline() || underline,
                        inline.italic() || italic);
            } else if (!inlineStack.isEmpty()) {
                inline = inlineStack.pop();
            }
        }

        private void appendText(String text) {
            String normalized = text.replaceAll("[ \\t\\x0B\\f\\r]+", " ");
            if (normalized.isBlank() && current == null && cellPhrase == null) {
                return;
            }
            Phrase target = cellPhrase != null ? cellPhrase : ensureCurrent();
            int style = currentStyle | inline.fontStyle();
            if (cellPhrase != null && cellHeader) {
                style |= Font.BOLD;
            }
            target.add(FormLayout.phrase(normalized, font(currentSize, style)));
        }

        private Phrase ensureCurrent() {
            if (current == null) {
                current = new Phrase();
            }
            return current;
        }

        private void flushBlock() throws DocumentException {
            if (current == null) {
                return;
            }
            String text = current.getContent();
            Phrase phrase = current;
            current = null;
            if (text == null || text.isBlank()) {
                return;
            }
            Paragraph paragraph = new Paragraph(phrase);
            paragraph.setLeading(currentSize * 1.5f);
            paragraph.setSpacingBefore(spacingBefore);
            paragraph.setSpacingAfter(spacingAfter);
            paragraph.setIndentationLeft(indentLeft);
            if (currentCenter) {
                paragraph.setAlignment(Element.ALIGN_CENTER);
            }
            document.add(paragraph);
        }

        private void resetBlockStyle() {
            currentSize = 10;
            currentStyle = Font.NORMAL;
            currentCenter = false;
            spacingBefore = 0;
            spacingAfter = 6;
            indentLeft = 0;
        }

        private void flushTable() throws DocumentException {
            if (tableRows == null) {
                return;
            }
            List<List<CellData>> rows = tableRows;
            tableRows = null;
            tableRow = null;
            cellPhrase = null;
            int columns = rows.stream()
                    .mapToInt(row -> row.stream().mapToInt(CellData::colspan).sum())
                    .max().orElse(0);
            if (columns == 0) {
                return;
            }
            PdfPTable table = new PdfPTable(columns);
            table.setWidthPercentage(100);
            table.setSpacingBefore(6);
            table.setSpacingAfter(10);
            for (List<CellData> row : rows) {
                int used = 0;
                for (CellData cell : row) {
                    PdfPCell pdfCell = new PdfPCell(cell.phrase());
                    pdfCell.setColspan(cell.colspan());
                    pdfCell.setPadding(5);
                    if (cell.header()) {
                        pdfCell.setBackgroundColor(new Color(0xE8, 0xEC, 0xF1));
                    }
                    table.addCell(pdfCell);
                    used += cell.colspan();
                }
                for (int i = used; i < columns; i++) {
                    table.addCell(new PdfPCell(new Phrase("")));
                }
            }
            document.add(table);
        }
    }

    /**
     * 数値文字参照（10進 {@code &#128512;}・16進 {@code &#x1F600;}）と基本の名前付き参照を戻す。
     * BMP外の文字はサロゲートペアで出す。範囲外・0・桁あふれの参照は落とし、
     * 参照の形をしていないものはそのまま残す。
     */
    static String decodeEntities(String text) {
        String decoded = text
                .replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
        Matcher numeric = Pattern.compile("&#(?:[xX]([0-9a-fA-F]+)|(\\d+));").matcher(decoded);
        StringBuilder out = new StringBuilder();
        while (numeric.find()) {
            String hex = numeric.group(1);
            int code;
            try {
                code = Integer.parseInt(hex != null ? hex : numeric.group(2), hex != null ? 16 : 10);
            } catch (NumberFormatException e) {
                code = -1; // 桁あふれは範囲外と同じく落とす（描画を止めない）
            }
            numeric.appendReplacement(out, Matcher.quoteReplacement(
                    code > 0 && code < 0x110000 ? new String(Character.toChars(code)) : ""));
        }
        numeric.appendTail(out);
        return out.toString().replace("&amp;", "&");
    }
}
