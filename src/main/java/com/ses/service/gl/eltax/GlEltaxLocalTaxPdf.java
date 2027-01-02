package com.ses.service.gl.eltax;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.util.MessageUtils;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxOffice;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.text.DecimalFormat;

/**
 * 法人住民税・事業税の入力用一覧のPDF（AC-16 #1580）。所得金額・税額は空欄で出す。
 *
 * <p>画面と同じ {@link LocalTaxView}（同じ resolver の結果）から作るため、数値は画面と一致する。
 * 見出しは画面と同じ言語（messages の {@code gl.eltax.localTax.*}）で出し、注記も同じ言語のため、
 * フォントも言語別（zh/ko はサブセット）を選び、主フォントに無い字は代替フォントで描く。</p>
 */
@Component
@RequiredArgsConstructor
class GlEltaxLocalTaxPdf {

    private final PdfFontUtils pdfFontUtils;

    byte[] build(LocalTaxView v) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BaseFont base = pdfFontUtils.resolveCjkFont(LocaleContextHolder.getLocale());
            Font title = new Font(base, 13, Font.BOLD);
            Font head = new Font(base, 9, Font.BOLD);
            Font body = new Font(base, 9, Font.NORMAL);
            Document doc = new Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(doc, out).setPageEvent(new com.ses.service.gl.GlPdfPageNumber(base, label("title")));
            doc.open();
            doc.add(PdfFontUtils.paragraph(label("title"), title));
            doc.add(PdfFontUtils.paragraph(label("subtitle"), body));

            PdfPTable table = new PdfPTable(new float[]{1.4f, 2.6f});
            table.setWidthPercentage(100);
            table.setSpacingBefore(10f);
            row(table, head, body, label("companyName"), text(v.companyName()));
            row(table, head, body, label("corporateNumber"), text(v.corporateNumber()));
            row(table, head, body, label("period"), v.periodStart() + " 〜 " + v.periodEnd());
            row(table, head, body, label("months"), String.valueOf(v.months()));
            row(table, head, body, label("capital"), yen(v.capitalAmount()));
            row(table, head, body, label("capitalEtc"), yen(v.capitalEtcAmount()));
            row(table, head, body, label("employeeCount"),
                    String.valueOf(v.employeeCountAtPeriodEnd()));
            row(table, head, body, label("incomeAmount"), "");
            row(table, head, body, label("taxAmount"), "");
            doc.add(table);

            doc.add(PdfFontUtils.paragraph(label("offices"), head));
            PdfPTable offices = new PdfPTable(new float[]{1.6f, 2.8f, 0.8f});
            offices.setWidthPercentage(100);
            offices.setSpacingBefore(4f);
            offices.setHeaderRows(1);
            offices.addCell(cell(label("officeName"), head, Element.ALIGN_CENTER));
            offices.addCell(cell(label("officeAddress"), head, Element.ALIGN_CENTER));
            offices.addCell(cell(label("officeMonths"), head, Element.ALIGN_CENTER));
            for (LocalTaxOffice o : v.offices()) {
                offices.addCell(cell(text(o.name()), body, Element.ALIGN_LEFT));
                offices.addCell(cell(text(o.address()), body, Element.ALIGN_LEFT));
                offices.addCell(cell(String.valueOf(o.months()), body, Element.ALIGN_RIGHT));
            }
            doc.add(offices);

            for (String note : v.notes()) {
                Paragraph p = PdfFontUtils.paragraph("※ " + note, body);
                p.setSpacingBefore(4f);
                doc.add(p);
            }
            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("法人住民税・事業税の入力用一覧のPDFを作れませんでした", e);
        }
    }

    private static String label(String key) {
        return MessageUtils.getMessage("gl.eltax.localTax." + key);
    }

    private static void row(PdfPTable table, Font head, Font body, String label, String value) {
        table.addCell(cell(label, head, Element.ALIGN_LEFT));
        table.addCell(cell(value, body, Element.ALIGN_LEFT));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    /** 円未満の端数を切り捨てず、画面と同じ額をそのまま出す。 */
    private static String yen(BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        DecimalFormat format = new DecimalFormat("#,##0.##########");
        return "¥" + format.format(amount);
    }

    private static PdfPCell cell(String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(PdfFontUtils.phrase(text, font));
        cell.setHorizontalAlignment(align);
        cell.setPadding(4f);
        return cell;
    }
}
