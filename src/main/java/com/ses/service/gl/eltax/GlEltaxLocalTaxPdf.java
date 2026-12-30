package com.ses.service.gl.eltax;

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
import com.ses.dto.gl.GlEtaxDtos.LocalTaxOffice;
import com.ses.dto.gl.GlEtaxDtos.LocalTaxView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;

/** 法人住民税・事業税の入力用一覧のPDF（AC-16 #1580）。所得金額・税額は空欄で出す。 */
@Component
@RequiredArgsConstructor
class GlEltaxLocalTaxPdf {

    private final PdfFontUtils pdfFontUtils;

    byte[] build(LocalTaxView v) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BaseFont base = pdfFontUtils.resolveCjkFont();
            Font title = new Font(base, 13, Font.BOLD);
            Font head = new Font(base, 9, Font.BOLD);
            Font body = new Font(base, 9, Font.NORMAL);
            Document doc = new Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(doc, out);
            doc.open();
            doc.add(new Paragraph("法人住民税・事業税 入力用一覧", title));
            doc.add(new Paragraph("申告書へ写すための一覧です。eLTAXへは送信しません。"
                    + "所得金額と税額は別表から写してください。", body));

            PdfPTable table = new PdfPTable(new float[]{1.4f, 2.6f});
            table.setWidthPercentage(100);
            table.setSpacingBefore(10f);
            row(table, head, body, "会社名", text(v.companyName()));
            row(table, head, body, "法人番号", text(v.corporateNumber()));
            row(table, head, body, "事業年度", v.periodStart() + " 〜 " + v.periodEnd());
            row(table, head, body, "事業年度の月数", v.months() + "か月");
            row(table, head, body, "資本金", yen(v.capitalAmount()));
            row(table, head, body, "資本金等の額", yen(v.capitalEtcAmount()));
            row(table, head, body, "期末従業者数", v.employeeCountAtPeriodEnd() + "人");
            row(table, head, body, "所得金額", "");
            row(table, head, body, "税額", "");
            doc.add(table);

            doc.add(new Paragraph("事業所", head));
            PdfPTable offices = new PdfPTable(new float[]{1.6f, 2.8f, 0.8f});
            offices.setWidthPercentage(100);
            offices.setSpacingBefore(4f);
            offices.setHeaderRows(1);
            for (String h : new String[]{"名称", "所在地", "保有月数"}) {
                offices.addCell(cell(h, head, Element.ALIGN_CENTER));
            }
            for (LocalTaxOffice o : v.offices()) {
                offices.addCell(cell(text(o.name()), body, Element.ALIGN_LEFT));
                offices.addCell(cell(text(o.address()), body, Element.ALIGN_LEFT));
                offices.addCell(cell(o.months() + "か月", body, Element.ALIGN_RIGHT));
            }
            doc.add(offices);

            for (String note : v.notes()) {
                Paragraph p = new Paragraph("※ " + note, body);
                p.setSpacingBefore(4f);
                doc.add(p);
            }
            doc.close();
            return out.toByteArray();
        } catch (DocumentException e) {
            throw new IllegalStateException("法人住民税・事業税の入力用一覧のPDFを作れませんでした", e);
        }
    }

    private static void row(PdfPTable table, Font head, Font body, String label, String value) {
        table.addCell(cell(label, head, Element.ALIGN_LEFT));
        table.addCell(cell(value, body, Element.ALIGN_LEFT));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private static String yen(BigDecimal amount) {
        return amount == null ? "" : String.format("%,d円", amount.toBigInteger());
    }

    private static PdfPCell cell(String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setHorizontalAlignment(align);
        cell.setPadding(4f);
        return cell;
    }
}
