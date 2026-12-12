package com.ses.service.resume.parse;

import com.ses.dto.resume.ParsedResumeDto;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * 細工したファイル（空白・括弧の大量並べ、重なった結合範囲、罫線だけの大きな格子）で
 * 解析が止まらないことの回帰テスト。実在の人物・案件は含まない。
 */
class ResumeParseSafetyTest {

    private final ResumeGridParser parser = new ResumeGridParser(new StationDictionary());
    private final SkillNameNormalizer skills = SkillNameNormalizer.defaultInstance();

    ResumeParseSafetyTest() {
        parser.setClock(Clock.fixed(LocalDate.of(2026, 12, 1).atStartOfDay(ZoneId.of("Asia/Tokyo")).toInstant(),
                ZoneId.of("Asia/Tokyo")));
        // 駅名データの読み込みをタイムアウト計測の外で済ませる
        parser.parse(TextGridBuilder.build("最寄駅\t渋谷"), skills);
    }

    @Test
    void 空白や括弧を大量に並べたセルでも1秒以内に解析できる() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 太郎");
        f.row(1, "■" + " ".repeat(5000) + "x");
        f.row(2, "(".repeat(10000));
        f.row(3, "■" + "　".repeat(5000) + "x");
        f.row(4, "最寄駅", "渋谷" + "(".repeat(5000));
        WorkbookGrid grid = f.grid();

        ParsedResumeDto dto = assertTimeoutPreemptively(Duration.ofSeconds(1), () -> parser.parse(grid, skills));

        assertThat(dto.getEngineer().getFullName()).isEqualTo("架空 太郎");
        // 長すぎるセルは切り捨てたことが警告に出る
        assertThat(dto.getWarnings()).anyMatch(w -> w.contains("長すぎるセル"));
    }

    @Test
    void テキスト由来の格子でも空白や括弧の大量並べで止まらない() {
        String text = "氏名\t架空 太郎\n■" + " ".repeat(5000) + "x\n" + "(".repeat(10000) + "\n";
        WorkbookGrid grid = TextGridBuilder.build(text);

        ParsedResumeDto dto = assertTimeoutPreemptively(Duration.ofSeconds(1), () -> parser.parse(grid, skills));

        assertThat(dto.getEngineer().getFullName()).isEqualTo("架空 太郎");
    }

    @Test
    void ラベル比較と駅名検索は括弧の大量並べで二乗にならない() {
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            assertThat(ResumeText.labelKeyWithoutParen("氏名(漢字)")).isEqualTo("氏名");
            ResumeText.labelKeyWithoutParen("(".repeat(10000));
            new StationDictionary().lookup("渋谷" + "(".repeat(10000));
        });
        assertThat(new StationDictionary().lookup("東西線 西葛西駅")).isPresent();
    }

    @Test
    void セル文字列は上限で切り所有者でないセルの切り捨ては数えない() {
        SheetGrid.Builder builder = SheetGrid.builder("テスト", 2, 2);
        builder.value(0, 0, "あ".repeat(SheetGrid.MAX_CELL_CHARS + 1000));
        builder.value(0, 1, "い".repeat(SheetGrid.MAX_CELL_CHARS + 1000));
        assertThat(builder.merge(0, 0, 0, 1)).isTrue();

        SheetGrid sheet = builder.build();

        assertThat(sheet.text(0, 1)).hasSize(SheetGrid.MAX_CELL_CHARS);
        assertThat(sheet.isOwner(0, 1)).isFalse();
        assertThat(sheet.truncatedCells()).isEqualTo(1);
        assertThat(sheet.warnings()).hasSize(1);
    }

    @Test
    void 重なった結合範囲を大量に登録しても止まらない() {
        SheetGrid.Builder builder = SheetGrid.builder("テスト", ExcelGridReader.MAX_ROWS, ExcelGridReader.MAX_COLS);
        builder.value(0, 0, "値");
        assertThat(builder.merge(0, 0, ExcelGridReader.MAX_ROWS - 1, ExcelGridReader.MAX_COLS - 1)).isTrue();

        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            for (int i = 0; i < 100_000; i++) {
                assertThat(builder.merge(0, 0, ExcelGridReader.MAX_ROWS - 1, ExcelGridReader.MAX_COLS - 1)).isFalse();
            }
        });
        assertThat(builder.build().text(ExcelGridReader.MAX_ROWS - 1, ExcelGridReader.MAX_COLS - 1)).isEqualTo("値");
    }

    @Test
    void 重なりが範囲の末尾にある結合範囲の繰り返しでも止まらない() {
        SheetGrid.Builder builder = SheetGrid.builder("テスト", ExcelGridReader.MAX_ROWS, ExcelGridReader.MAX_COLS);
        assertThat(builder.merge(ExcelGridReader.MAX_ROWS - 2, ExcelGridReader.MAX_COLS - 2,
                ExcelGridReader.MAX_ROWS - 1, ExcelGridReader.MAX_COLS - 1)).isTrue();

        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
            for (int i = 0; i < 100_000; i++) {
                builder.merge(0, 0, ExcelGridReader.MAX_ROWS - 1, ExcelGridReader.MAX_COLS - 1);
            }
        });
    }

    @Test
    void Excelの重なった結合範囲でも読み取りが止まらない() throws Exception {
        SheetFixture f = new SheetFixture();
        f.row(0, "氏名", "架空 太郎");
        XSSFSheet sheet = (XSSFSheet) f.sheet();
        for (int i = 0; i < 100; i++) {
            sheet.addMergedRegionUnsafe(new CellRangeAddress(0, ExcelGridReader.MAX_ROWS - 1,
                    0, ExcelGridReader.MAX_COLS - 1));
        }

        WorkbookGrid grid = assertTimeoutPreemptively(Duration.ofSeconds(5), f::grid);

        assertThat(grid.sheets().get(0).text(0, 0)).isEqualTo("氏名");
    }

    @Test
    void 罫線の位置だけで大きな格子を作るPDFは格子を作らずに戻る() throws Exception {
        byte[] pdf = sparseGridPdf();

        WorkbookGrid grid = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> PdfGridReader.read(new ByteArrayInputStream(pdf)));

        // 格子を作らず空を返す（呼び出し側はテキスト解析に戻る）
        assertThat(grid.isEmpty()).isTrue();
    }

    /** 短い線分だけで行・列の境界を作り、内側に罫線の無い大きな格子になる PDF。 */
    private static byte[] sparseGridPdf() throws IOException {
        float height = 3200f;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(800f, height));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                for (int i = 0; i < 200; i++) {
                    float x = 50f + i * 3f;
                    cs.addRect(x - 0.25f, height - 12f, 0.5f, 2f);
                }
                for (int j = 0; j < 1000; j++) {
                    float y = 50f + j * 3f;
                    cs.addRect(10f, height - y - 0.25f, 2f, 0.5f);
                }
                cs.fill();
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                cs.newLineAtOffset(100f, height - 2000f);
                cs.showText("Java");
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void 横結合の多いWord表でも読み取りが止まらない() throws Exception {
        DocxFixture f = new DocxFixture();
        XWPFTable table = f.table(32);
        for (int r = 0; r < 600; r++) {
            // 同じ値の繰り返しだと圧縮率が高すぎて POI の zip bomb 検査に当たるため、行ごとに変える
            String[] cells = new String[32];
            for (int c = 0; c < 32; c++) {
                cells[c] = "値" + r + "-" + c + "-" + ((r * 31 + c * 17) % 9973);
            }
            XWPFTableRow row = DocxFixture.row(table, cells);
            for (int c = 0; c < 32; c++) {
                DocxFixture.span(row.getCell(c), 2);
            }
        }

        SheetGrid sheet = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> f.grid().sheets().get(0));

        assertThat(sheet.rowCount()).isGreaterThanOrEqualTo(600);
        assertThat(sheet.colCount()).isEqualTo(64);
        assertThat(sheet.text(0, 0)).startsWith("値0-0-");
        assertThat(sheet.lastCol(0, 0)).isEqualTo(1);
    }

    @Test
    void 日本語の組み込み日付書式で生年月日と経歴期間を読む() throws Exception {
        for (Workbook workbook : new Workbook[]{new XSSFWorkbook(), new HSSFWorkbook()}) {
            SheetFixture f = new SheetFixture(workbook);
            f.row(0, "氏名", "架空 太郎");
            f.row(1, "生年月日", LocalDate.of(1990, 5, 10));
            f.row(3, "No", "期間", "業務内容", "使用技術");
            f.row(4, 1, LocalDate.of(2020, 4, 1), "在庫管理システムの開発", "Java");
            f.row(5, null, LocalDate.of(2021, 3, 31));
            f.merge(4, 0, 5, 0).merge(4, 2, 5, 2).merge(4, 3, 5, 3);
            CellStyle style = workbook.createCellStyle();
            style.setDataFormat((short) 31);
            f.sheet().getRow(1).getCell(1).setCellStyle(style);
            f.sheet().getRow(4).getCell(1).setCellStyle(style);
            f.sheet().getRow(5).getCell(1).setCellStyle(style);

            ParsedResumeDto dto = parser.parse(f.grid(), skills);

            assertThat(dto.getEngineer().getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));
            assertThat(dto.getCareers()).hasSize(1);
            assertThat(dto.getCareers().get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2020, 4, 1));
            assertThat(dto.getCareers().get(0).getPeriodTo()).isEqualTo(LocalDate.of(2021, 3, 31));
        }
    }
}
