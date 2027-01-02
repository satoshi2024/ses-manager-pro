package com.ses.service.gl.audit;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlAuditDtos.AccountingDocumentView;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 電子帳簿保存法施行規則2条2項1号の4つの書類と、優良な電子帳簿の要件の表（AC-15 #1579）。
 *
 * <p>本文は {@code classpath:accounting-docs/*.md} の1つだけを正本にし、画面・PDF・ZIPはここから作る。
 * 版と日付は各ファイルの3行目（{@code 版: x.y / 日付: yyyy-MM-dd}）に書く。</p>
 */
@Service
@RequiredArgsConstructor
public class GlAccountingDocumentService {

    /** 4つの書類と要件の表をまとめた版。どれか1つでも本文を変えたら上げる（ZIPの出力記録に残る）。 */
    public static final String BUNDLE_VERSION = "1.3";

    private static final Pattern VERSION_LINE = Pattern.compile("版: (\\S+) / 日付: (\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\(([^)]+)\\)");

    /** 画面とZIPに出す順。 */
    public enum Code {
        OVERVIEW("system-overview"),
        SPECIFICATION("system-specification"),
        MANUAL("operation-manual"),
        PROCEDURE("office-procedure"),
        REQUIREMENTS("requirement-matrix");

        private final String fileName;

        Code(String fileName) {
            this.fileName = fileName;
        }

        public String fileName() {
            return fileName;
        }
    }

    private final PdfFontUtils pdfFontUtils;

    public List<AccountingDocumentView> list() {
        return Arrays.stream(Code.values()).map(code -> view(code, false)).toList();
    }

    public AccountingDocumentView get(String code) {
        return view(parse(code), true);
    }

    public byte[] pdf(String code) {
        return pdf(parse(code));
    }

    byte[] pdf(Code code) {
        return render(markdown(code));
    }

    String markdown(Code code) {
        try (InputStream in = new ClassPathResource("accounting-docs/" + code.fileName() + ".md").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new IllegalStateException("会計の書類を読めません: " + code, e);
        }
    }

    public static String pdfFileName(String code) {
        return parse(code).fileName() + ".pdf";
    }

    private static Code parse(String code) {
        try {
            return Code.valueOf(code);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw BusinessException.of(404, "error.gl.audit.documentNotFound");
        }
    }

    private AccountingDocumentView view(Code code, boolean withBody) {
        String markdown = markdown(code);
        Matcher version = VERSION_LINE.matcher(markdown);
        if (!markdown.startsWith("# ") || !version.find()) {
            throw new IllegalStateException("会計の書類の見出しか版の行がありません: " + code);
        }
        AccountingDocumentView view = new AccountingDocumentView();
        view.setCode(code.name());
        view.setTitle(markdown.substring(2, markdown.indexOf('\n')).trim());
        view.setVersion(version.group(1));
        view.setDate(version.group(2));
        view.setMarkdown(withBody ? markdown : null);
        return view;
    }

    /** 本文で使う書き方（見出し・段落・箇条書き・表・コード）だけを扱う。 */
    private byte[] render(String markdown) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            BaseFont base = pdfFontUtils.resolveCjkFont();
            Font body = new Font(base, 9);
            Font bold = new Font(base, 9, Font.BOLD);
            Font cell = new Font(base, 8);
            Font cellBold = new Font(base, 8, Font.BOLD);
            Document pdf = new Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(pdf, out).setPageEvent(new com.ses.service.gl.GlPdfPageNumber(base, ""));
            pdf.open();
            String[] lines = markdown.split("\n");
            boolean code = false;
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                if (line.startsWith("```")) {
                    code = !code;
                    continue;
                }
                if (code) {
                    pdf.add(new Paragraph(line.isEmpty() ? " " : line.replace(' ', '\u00A0'), cell));
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                if (line.startsWith("|")) {
                    List<List<String>> rows = new ArrayList<>();
                    for (; i < lines.length && lines[i].startsWith("|"); i++) {
                        if (!lines[i].matches("[|\\s:-]+")) {
                            rows.add(cells(lines[i]));
                        }
                    }
                    i--;
                    pdf.add(table(rows, cell, cellBold));
                    continue;
                }
                int level = 0;
                while (level < line.length() && line.charAt(level) == '#') {
                    level++;
                }
                if (level > 0) {
                    Paragraph heading = new Paragraph(line.substring(level).trim(),
                            new Font(base, level == 1 ? 15 : level == 2 ? 12 : 10, Font.BOLD));
                    heading.setSpacingBefore(level == 1 ? 0 : 9);
                    heading.setSpacingAfter(3);
                    pdf.add(heading);
                    continue;
                }
                Matcher item = Pattern.compile("^(\\s*)(-|\\d+\\.) (.*)$").matcher(line);
                boolean isItem = item.matches();
                Paragraph paragraph = new Paragraph();
                paragraph.setLeading(14);
                String text = line;
                if (isItem) {
                    paragraph.setIndentationLeft(12 + item.group(1).length() * 5f);
                    text = ("-".equals(item.group(2)) ? "・" : item.group(2) + " ") + item.group(3);
                }
                inline(paragraph, text, body, bold);
                paragraph.setSpacingAfter(2);
                pdf.add(paragraph);
            }
            pdf.close();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("会計の書類のPDFを作れません", e);
        }
    }

    private static List<String> cells(String line) {
        String trimmed = line.trim();
        return Arrays.stream(trimmed.substring(1, trimmed.length() - (trimmed.endsWith("|") ? 1 : 0)).split("\\|", -1))
                .map(String::trim).toList();
    }

    private static PdfPTable table(List<List<String>> rows, Font cell, Font cellBold) {
        int columns = rows.get(0).size();
        float[] widths = new float[columns];
        for (List<String> row : rows) {
            for (int c = 0; c < Math.min(columns, row.size()); c++) {
                widths[c] = Math.max(widths[c], Math.max(6, Math.min(40, row.get(c).length())));
            }
        }
        PdfPTable table = new PdfPTable(widths);
        table.setWidthPercentage(100);
        table.setHeaderRows(1);
        table.setSpacingBefore(4);
        table.setSpacingAfter(6);
        for (int r = 0; r < rows.size(); r++) {
            for (int c = 0; c < columns; c++) {
                Phrase phrase = new Phrase();
                inline(phrase, c < rows.get(r).size() ? rows.get(r).get(c) : "", r == 0 ? cellBold : cell, cellBold);
                PdfPCell pdfCell = new PdfPCell(phrase);
                pdfCell.setPadding(3);
                pdfCell.setVerticalAlignment(Element.ALIGN_TOP);
                if (r == 0) {
                    pdfCell.setBackgroundColor(new Color(235, 238, 242));
                }
                table.addCell(pdfCell);
            }
        }
        return table;
    }

    /** 太字・コード・リンク。リンクは紙でもたどれるようURLを後ろに書く。 */
    private static void inline(Phrase target, String text, Font normal, Font bold) {
        String plain = LINK.matcher(text).replaceAll("$1（$2）").replace("`", "");
        String[] parts = plain.split("\\*\\*", -1);
        for (int i = 0; i < parts.length; i++) {
            if (!parts[i].isEmpty()) {
                target.add(new Chunk(parts[i], i % 2 == 1 ? bold : normal));
            }
        }
    }
}
