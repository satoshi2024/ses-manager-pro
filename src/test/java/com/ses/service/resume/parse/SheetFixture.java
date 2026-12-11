package com.ses.service.resume.parse;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;

/** テスト用の合成スキルシート（xlsx/xls）を組み立てる。実在の人物・案件は含まない。 */
final class SheetFixture {

    private final Workbook workbook;
    private Sheet sheet;
    private final CellStyle dateStyle;

    SheetFixture() {
        this(new XSSFWorkbook());
    }

    SheetFixture(Workbook workbook) {
        this.workbook = workbook;
        this.sheet = workbook.createSheet("スキルシート");
        this.dateStyle = workbook.createCellStyle();
        dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy/m/d"));
    }

    Workbook workbook() {
        return workbook;
    }

    Sheet sheet() {
        return sheet;
    }

    SheetFixture newSheet(String name) {
        sheet = workbook.createSheet(name);
        return this;
    }

    /** 行に左から値を入れる。null は空セル。 */
    SheetFixture row(int r, Object... values) {
        Row row = sheet.getRow(r) == null ? sheet.createRow(r) : sheet.getRow(r);
        for (int c = 0; c < values.length; c++) {
            Object v = values[c];
            if (v == null) {
                continue;
            }
            Cell cell = row.createCell(c);
            if (v instanceof LocalDate d) {
                cell.setCellValue(d);
                cell.setCellStyle(dateStyle);
            } else if (v instanceof Number n) {
                cell.setCellValue(n.doubleValue());
            } else {
                cell.setCellValue(v.toString());
            }
        }
        return this;
    }

    SheetFixture merge(int r1, int c1, int r2, int c2) {
        sheet.addMergedRegion(new CellRangeAddress(r1, r2, c1, c2));
        return this;
    }

    byte[] bytes() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        workbook.write(out);
        workbook.close();
        return out.toByteArray();
    }

    WorkbookGrid grid() throws IOException {
        return ExcelGridReader.read(new ByteArrayInputStream(bytes()));
    }
}
