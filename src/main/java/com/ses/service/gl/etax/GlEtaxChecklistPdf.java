package com.ses.service.gl.etax;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlEtaxDtos.IssueView;
import com.ses.service.gl.etax.GlEtaxDetailService.Prepared;
import com.ses.service.gl.etax.HoiBuilder.Result;
import com.ses.service.gl.etax.HoiBuilder.Row;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** 勘定科目内訳明細書の確認表のPDF（#1578）。役員の氏名・給与は載せない。 */
@Component
@RequiredArgsConstructor
class GlEtaxChecklistPdf {

    /** 氏名か額が入る直す所。 */
    private static final Set<EtaxIssue.Code> PERSONAL = EnumSet.of(EtaxIssue.Code.DETAIL_REQUIRED,
            EtaxIssue.Code.DETAIL_TOO_LONG, EtaxIssue.Code.DETAIL_CHAR, EtaxIssue.Code.DETAIL_FORMAT,
            EtaxIssue.Code.DETAIL_DATE, EtaxIssue.Code.DETAIL_PARTS_MISMATCH);

    private final PdfFontUtils pdfFontUtils;

    byte[] build(Prepared p) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BaseFont base = pdfFontUtils.resolveCjkFont();
            Font title = new Font(base, 13, Font.BOLD);
            Font head = new Font(base, 8, Font.BOLD);
            Font body = new Font(base, 8, Font.NORMAL);
            Document doc = new Document(PageSize.A4.rotate(), 28, 28, 30, 30);
            PdfWriter.getInstance(doc, out).setPageEvent(
                    new com.ses.service.gl.GlPdfPageNumber(base, "勘定科目内訳明細書の確認表"));
            doc.open();
            doc.add(new Paragraph("勘定科目内訳明細書の確認表", title));
            doc.add(new Paragraph(p.period().getName() + "（" + p.period().getStartDate() + " 〜 " + p.period().getEndDate()
                    + "）　" + (p.statement() == null ? "未確定（今の帳簿で作った途中の決算書と比べた結果）"
                    : "決算書の確定版 v" + p.statement().getVersionNo()), body));

            PdfPTable table = new PdfPTable(new float[]{1f, 4.2f, 1.2f, 0.8f, 1.7f, 1.7f, 1.3f});
            table.setWidthPercentage(100);
            table.setSpacingBefore(8f);
            table.setSpacingAfter(8f);
            table.setHeaderRows(1);
            for (String h : List.of("様式", "名前", "結果", "行数", "明細の合計", "決算書の額", "書かない額")) {
                table.addCell(cell(h, head, Element.ALIGN_CENTER));
            }
            List<String> lines = new ArrayList<>();
            for (Result r : p.results()) {
                List<Row> rows = r.sections().stream().flatMap(s -> s.rows().stream()).toList();
                BigDecimal omitted = rows.stream().filter(x -> x.status() == HoiBuilder.Status.OMITTED).map(Row::amount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                table.addCell(cell(r.form().code(), body, Element.ALIGN_LEFT));
                table.addCell(cell(GlEtaxDetailService.formName(r), body, Element.ALIGN_LEFT));
                table.addCell(cell(!r.issues().isEmpty() ? "直す所あり" : r.hasRows() ? "出せる" : "行なし", body,
                        Element.ALIGN_CENTER));
                table.addCell(cell(String.valueOf(rows.stream().filter(Row::written).count()), body, Element.ALIGN_RIGHT));
                table.addCell(cell(yen(r.checkedTotal()), body, Element.ALIGN_RIGHT));
                table.addCell(cell(yen(r.accountTotal()), body, Element.ALIGN_RIGHT));
                table.addCell(cell(omitted.signum() == 0 ? "" : yen(omitted), body, Element.ALIGN_RIGHT));
                views(r.issues()).forEach(v -> lines.add("【直す】" + v.message()));
                views(r.notices()).forEach(v -> lines.add("【確認】" + v.message()));
            }
            views(p.notices()).forEach(v -> lines.add("【確認】" + v.message()));
            doc.add(table);
            for (String line : lines) {
                doc.add(new Paragraph(line, body));
            }
            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("確認表のPDFを作れませんでした", e);
        }
    }

    private static List<IssueView> views(List<EtaxIssue> issues) {
        // 文言に個人の名前が入る様式（役員給与）は、件数が分かれば足りるため名前を伏せる
        return GlEtaxStatementService.views(issues.stream().map(i -> "HOI141".equals(i.args().get(0))
                && PERSONAL.contains(i.code()) ? masked(i) : i).toList());
    }

    private static EtaxIssue masked(EtaxIssue issue) {
        List<Object> args = new ArrayList<>(issue.args());
        for (int i = 1; i < args.size(); i++) {
            // 項目名（3番目）だけを残す。内訳の合計の違いは、3番目も額なので伏せる
            if (i != 2 || issue.code() == EtaxIssue.Code.DETAIL_PARTS_MISMATCH) {
                args.set(i, "***");
            }
        }
        return new EtaxIssue(issue.code(), args);
    }

    private static String yen(BigDecimal amount) {
        return String.format("%,d", amount.toBigInteger());
    }

    private static PdfPCell cell(String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setHorizontalAlignment(align);
        cell.setPadding(3f);
        return cell;
    }
}
