package com.ses.service.resume.parse;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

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
    void シート数が多すぎるブックは上限を超えたシートだけ飛ばして警告する() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "テスト 一郎");
        for (int i = 0; i < ExcelGridReader.MAX_SHEETS; i++) {
            f.newSheet("追加" + i).row(0, "値");
        }

        WorkbookGrid grid = f.grid();

        assertThat(grid.sheets()).hasSize(ExcelGridReader.MAX_SHEETS);
        assertThat(grid.toPlainText()).contains("テスト 一郎");
        assertThat(grid.warnings()).anyMatch(w -> w.contains("読み取っていません"));
    }

    @Test
    void 大きすぎるシートは飛ばして他のシートを読む() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "テスト 一郎");
        // 方眼紙のように書式だけが広く付いたシートを 2 枚置くと、2 枚目はセル数の予算を超える
        for (int i = 0; i < 2; i++) {
            SheetFixture big = f.newSheet("方眼紙" + i);
            big.row(0, "値");
            big.sheet().createRow(ExcelGridReader.MAX_ROWS - 1)
                    .createCell(ExcelGridReader.MAX_COLS - 1).setCellValue("隅");
        }

        WorkbookGrid grid = f.grid();

        assertThat(grid.toPlainText()).contains("テスト 一郎");
        assertThat(grid.warnings()).anyMatch(w -> w.contains("方眼紙1"));
    }

    @Test
    void 日本語の組み込み日付書式のセルを日付として読む() throws Exception {
        for (Workbook workbook : new Workbook[]{new org.apache.poi.xssf.usermodel.XSSFWorkbook(), new HSSFWorkbook()}) {
            SheetFixture f = new SheetFixture(workbook);
            f.row(0, "生年月日", LocalDate.of(1990, 5, 10));
            f.row(1, "開始", LocalDate.of(2020, 4, 1));
            f.row(2, "終了", LocalDate.of(2021, 3, 31));
            // 日本語版 Excel の「yyyy年m月d日」は書式文字列なしで組み込み ID 31 として保存される
            CellStyle style = workbook.createCellStyle();
            style.setDataFormat((short) 31);
            for (int r = 0; r < 3; r++) {
                f.sheet().getRow(r).getCell(1).setCellStyle(style);
            }

            String text = f.grid().toPlainText();

            assertThat(text).contains("1990-05-10").contains("2020-04-01").contains("2021-03-31")
                    .doesNotContain("reserved-");
        }
    }

    @Test
    void 書式文字列の無い組み込み書式の数値はreserved文字列にしない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "値", 12345);
        CellStyle style = f.workbook().createCellStyle();
        // 日付でも POI が書式文字列を持つものでもない組み込み ID
        style.setDataFormat((short) 59);
        f.sheet().getRow(0).getCell(1).setCellStyle(style);

        assertThat(f.grid().toPlainText()).contains("12345").doesNotContain("reserved-");
    }

    @Test
    void 年月までしか表示しない日付書式は日を補わず年月で返す() throws Exception {
        for (Workbook workbook : new Workbook[]{new org.apache.poi.xssf.usermodel.XSSFWorkbook(), new HSSFWorkbook()}) {
            SheetFixture f = new SheetFixture(workbook);
            // 値自体は 1988-07-15 でも、表示が年月だけなら日は書かれていないものとして扱う
            f.row(0, "生年月日", LocalDate.of(1988, 7, 15));
            f.row(1, "終了", LocalDate.of(2021, 3, 15));
            f.row(2, "時刻", LocalDate.of(2021, 3, 15));
            f.row(3, "月日", LocalDate.of(2021, 3, 15));
            CellStyle ymCustom = workbook.createCellStyle();
            ymCustom.setDataFormat(workbook.getCreationHelper().createDataFormat()
                    .getFormat("yyyy\"年\"m\"月\""));
            f.sheet().getRow(0).getCell(1).setCellStyle(ymCustom);
            // 組み込み ID 34 = yyyy"年"m"月"、32 = h"時"mm"分"（時刻）、35 = m"月"d"日"
            CellStyle ymBuiltin = workbook.createCellStyle();
            ymBuiltin.setDataFormat((short) 34);
            f.sheet().getRow(1).getCell(1).setCellStyle(ymBuiltin);
            CellStyle timeBuiltin = workbook.createCellStyle();
            timeBuiltin.setDataFormat((short) 32);
            f.sheet().getRow(2).getCell(1).setCellStyle(timeBuiltin);
            CellStyle mdBuiltin = workbook.createCellStyle();
            mdBuiltin.setDataFormat((short) 35);
            f.sheet().getRow(3).getCell(1).setCellStyle(mdBuiltin);

            String text = f.grid().toPlainText();

            assertThat(text).contains("1988-07").contains("2021-03")
                    .doesNotContain("1988-07-15").doesNotContain("2021-03-15")
                    .contains("03-15").contains("00:00");
        }
    }

    @Test
    void 年だけ月だけしか表示しない日付書式は月日を補わない() throws Exception {
        for (Workbook workbook : new Workbook[]{new org.apache.poi.xssf.usermodel.XSSFWorkbook(), new HSSFWorkbook()}) {
            SheetFixture f = new SheetFixture(workbook);
            // 値自体は 2020-04-15 でも、表示が年だけ・月だけなら残りは書かれていないものとして扱う
            f.row(0, "生年月日", LocalDate.of(2020, 4, 15));
            f.row(1, "和暦年", LocalDate.of(2020, 4, 15));
            f.row(2, "月", LocalDate.of(2020, 4, 15));
            CellStyle yearOnly = workbook.createCellStyle();
            yearOnly.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy"));
            f.sheet().getRow(0).getCell(1).setCellStyle(yearOnly);
            CellStyle eraYearOnly = workbook.createCellStyle();
            eraYearOnly.setDataFormat(workbook.getCreationHelper().createDataFormat()
                    .getFormat("ggge\"年\""));
            f.sheet().getRow(1).getCell(1).setCellStyle(eraYearOnly);
            CellStyle monthOnly = workbook.createCellStyle();
            monthOnly.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("mmmm"));
            f.sheet().getRow(2).getCell(1).setCellStyle(monthOnly);

            String text = f.grid().toPlainText();

            // 年だけは yyyy、月だけは MM。下流では日付として読めず未読取になる（月日を補わない）
            assertThat(text).contains("2020").contains("04")
                    .doesNotContain("2020-04").doesNotContain("2020-04-15");
        }
    }

    @Test
    void 経過時間の書式は月と誤判定せず総時間で返す() throws Exception {
        for (Workbook workbook : new Workbook[]{new org.apache.poi.xssf.usermodel.XSSFWorkbook(), new HSSFWorkbook()}) {
            SheetFixture f = new SheetFixture(workbook);
            f.row(0, "稼働時間", 1.0625);   // 25時間30分
            f.row(1, "分", 0.5);           // 720分
            f.row(2, "分秒", 0.01);        // 14分24秒
            f.row(3, "秒", 0.001);         // 86.4秒
            f.row(4, "時分", 0.25);        // 6時間
            f.row(5, "年月", LocalDate.of(2020, 4, 15));
            f.row(6, "色付き日付", LocalDate.of(2020, 4, 15));
            String[] formats = {"[h]:mm", "[m]", "[m]:ss", "[s]", "[hh]:mm",
                    "[$-411]yyyy/m", "[Red]yyyy-mm-dd"};
            for (int r = 0; r < formats.length; r++) {
                CellStyle style = workbook.createCellStyle();
                style.setDataFormat(workbook.getCreationHelper().createDataFormat()
                        .getFormat(formats[r]));
                f.sheet().getRow(r).getCell(1).setCellStyle(style);
            }

            String text = f.grid().toPlainText();

            assertThat(text).contains("25:30").contains("720").contains("14:24")
                    .contains("86").contains("06:00")
                    // ロケール・色の角括弧は経過時間ではない。通常の日付書式はそのまま読む
                    .contains("2020-04").contains("2020-04-15");
        }
    }
}
