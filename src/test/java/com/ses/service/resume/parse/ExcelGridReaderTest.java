package com.ses.service.resume.parse;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExcelGridReaderTest {

    @Test
    void 非表示の行と列とシートを読まない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "見える", "隠し列", "見える2");
        f.row(1, "隠し行");
        f.row(2, "最後");
        f.sheet().setColumnHidden(1, true);
        f.sheet().getRow(1).setZeroHeight(true);
        f.newSheet("非表示").row(0, "読まない");
        f.workbook().setSheetHidden(1, true);

        WorkbookGrid grid = f.grid();

        assertThat(grid.sheets()).hasSize(1);
        String text = grid.toPlainText();
        assertThat(text).contains("見える\t見える2").contains("最後")
                .doesNotContain("隠し列").doesNotContain("隠し行").doesNotContain("読まない");
    }

    @Test
    void 数式はキャッシュ済みの値と日付をyyyyMMddで取り出す() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, 10, 20);
        f.row(1, LocalDate.of(2023, 4, 1));
        Row row = f.sheet().getRow(0);
        Cell formula = row.createCell(2);
        formula.setCellFormula("A1+B1");
        f.workbook().getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(formula);

        String text = f.grid().toPlainText();

        assertThat(text).contains("10\t20\t30").doesNotContain("A1+B1");
        assertThat(text).contains("2023-04-01");
    }

    @Test
    void 結合セルは左上の値を範囲全体で返す() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "業務内容", null, "期間");
        f.row(1, "在庫管理", null, "2020/4");
        f.merge(0, 0, 0, 1).merge(1, 0, 2, 1);

        SheetGrid sheet = f.grid().sheets().get(0);

        assertThat(sheet.text(2, 1)).isEqualTo("在庫管理");
        assertThat(sheet.isOwner(2, 1)).isFalse();
        assertThat(sheet.ownerKey(2, 1)).isEqualTo(sheet.ownerKey(1, 0));
        assertThat(sheet.lastRow(1, 0)).isEqualTo(2);
        assertThat(sheet.address(1, 0)).isEqualTo("A2");
    }

    @Test
    void 旧形式のxlsも読める() throws Exception {
        Workbook workbook = new HSSFWorkbook();
        SheetFixture f = new SheetFixture(workbook);
        f.row(0, "氏名", "テスト 一郎");

        assertThat(f.grid().toPlainText()).contains("氏名\tテスト 一郎");
    }

    @Test
    void 縦結合の値はプレーンテキストで繰り返さない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "期間", "業務内容");
        f.row(1, "2020/4～2021/3", "在庫管理システムの開発");
        f.row(2, null, "詳細設計と製造");
        f.row(3, null, "テスト");
        f.merge(1, 0, 3, 0);

        String text = f.grid().toPlainText();

        assertThat(text.split("2020/4～2021/3", -1)).hasSize(2);
        assertThat(text).contains("詳細設計と製造").contains("テスト");
    }

    @Test
    void シート数が多すぎるブックは読み取れない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "テスト 一郎");
        for (int i = 0; i < ExcelGridReader.MAX_SHEETS; i++) {
            f.newSheet("追加" + i).row(0, "値");
        }

        assertThatThrownBy(() -> f.grid()).isInstanceOf(java.io.IOException.class);
    }
}
