package com.ses.service.resume.parse;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;

/** テスト用に Word（docx）を組み立てる。 */
final class DocxFixture {

    final XWPFDocument doc = new XWPFDocument();

    DocxFixture paragraph(String text) {
        doc.createParagraph().createRun().setText(text);
        return this;
    }

    /** {@code cols} 列の表を作る。行は {@link #row} で足す。 */
    XWPFTable table(int cols) {
        XWPFTable table = doc.createTable(1, cols);
        table.removeRow(0);
        return table;
    }

    /** 1 行足す。セルの文字列の {@code \n} は段落の区切りにする。 */
    static XWPFTableRow row(XWPFTable table, String... cells) {
        XWPFTableRow row = table.createRow();
        while (row.getTableCells().size() > cells.length) {
            row.removeCell(row.getTableCells().size() - 1);
        }
        while (row.getTableCells().size() < cells.length) {
            row.addNewTableCell();
        }
        for (int i = 0; i < cells.length; i++) {
            XWPFTableCell cell = row.getCell(i);
            String[] lines = cells[i] == null ? new String[0] : cells[i].split("\n");
            for (int l = 0; l < lines.length; l++) {
                (l == 0 ? cell.getParagraphs().get(0) : cell.addParagraph()).createRun().setText(lines[l]);
            }
        }
        return row;
    }

    static void span(XWPFTableCell cell, int cols) {
        tcPr(cell).addNewGridSpan().setVal(BigInteger.valueOf(cols));
    }

    static void vMergeStart(XWPFTableCell cell) {
        tcPr(cell).addNewVMerge().setVal(STMerge.RESTART);
    }

    static void vMergeContinue(XWPFTableCell cell) {
        tcPr(cell).addNewVMerge();
    }

    private static CTTcPr tcPr(XWPFTableCell cell) {
        CTTcPr pr = cell.getCTTc().getTcPr();
        return pr != null ? pr : cell.getCTTc().addNewTcPr();
    }

    WorkbookGrid grid() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.write(out);
        doc.close();
        return DocxGridReader.read(new ByteArrayInputStream(out.toByteArray()));
    }
}
