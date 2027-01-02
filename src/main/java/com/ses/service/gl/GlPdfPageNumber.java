package com.ses.service.gl;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;

import java.awt.Color;

/** 会計の帳票PDFの各ページの下に、帳票の名前とページ番号を出す（#1884）。 */
public class GlPdfPageNumber extends PdfPageEventHelper {

    private final BaseFont font;
    private final String leftText;

    public GlPdfPageNumber(BaseFont font, String leftText) {
        this.font = font;
        this.leftText = leftText;
    }

    @Override
    public void onEndPage(PdfWriter writer, Document document) {
        PdfContentByte cb = writer.getDirectContent();
        Font f = new Font(font, 8, Font.NORMAL, Color.DARK_GRAY);
        ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                new Phrase(leftText, f), document.left(), document.bottom() - 16, 0);
        ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT,
                new Phrase("Page " + writer.getPageNumber(), f), document.right(), document.bottom() - 16, 0);
    }
}
