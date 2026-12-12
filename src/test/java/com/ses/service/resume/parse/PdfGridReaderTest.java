package com.ses.service.resume.parse;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 合成した PDF（Excel の PDF 出力と同じく、罫線を細い矩形の塗りつぶしで描いたもの）から格子を復元する。 */
class PdfGridReaderTest {

    private static final float HEIGHT = 400f;
    private static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    @Test
    void 罫線から格子と結合セルを復元する() throws Exception {
        byte[] pdf = pdf(true);

        SheetGrid sheet = PdfGridReader.read(new ByteArrayInputStream(pdf)).sheets().get(0);

        List<List<String>> rows = new ArrayList<>();
        for (int r = 0; r < sheet.rowCount(); r++) {
            if (!sheet.isRowBlank(r)) {
                rows.add(sheet.rowTexts(r));
            }
        }
        // 罫線の外の表題は、隣の列へはみ出していても 1 つのセルにまとまる
        assertThat(rows.get(0)).containsExactly("Skill Sheet Title Text");
        assertThat(rows.get(1)).containsExactly("Header", "Role");
        assertThat(rows.get(2)).containsExactly("Java", "A", "SE");
        assertThat(rows.get(3)).containsExactly("Python", "B", "PG");

        int headerRow = -1;
        for (int r = 0; r < sheet.rowCount() && headerRow < 0; r++) {
            if (sheet.rowTexts(r).contains("Header")) {
                headerRow = r;
            }
        }
        int c = 0;
        while (!"Header".equals(sheet.text(headerRow, c))) {
            c++;
        }
        // 「Header」のセルは下の行の 2 列分にまたがる結合セル
        assertThat(sheet.isOwner(headerRow, c)).isTrue();
        assertThat(sheet.text(headerRow + 1, c)).isEqualTo("Java");
        assertThat(sheet.lastCol(headerRow, c)).isGreaterThan(c);
        assertThat(sheet.text(headerRow, sheet.lastCol(headerRow, c))).isEqualTo("Header");
    }

    @Test
    void 罫線の無いPDFは格子を作らない() throws Exception {
        byte[] pdf = pdf(false);

        assertThat(PdfGridReader.read(new ByteArrayInputStream(pdf)).isEmpty()).isTrue();
    }

    /** 3 行 3 列の表（1 行目の左 2 列は結合）と、表の上の表題を描く。 */
    private static byte[] pdf(boolean ruled) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(600f, HEIGHT));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                if (ruled) {
                    float[] ys = {100, 120, 140, 160};
                    for (float y : ys) {
                        hLine(cs, 50, 350, y);
                    }
                    vLine(cs, 50, 100, 160);
                    vLine(cs, 150, 120, 160);
                    vLine(cs, 250, 100, 160);
                    vLine(cs, 350, 100, 160);
                    cs.fill();
                }
                text(cs, 60, 60, "Skill Sheet Title Text");
                text(cs, 60, 114, "Header");
                text(cs, 260, 114, "Role");
                text(cs, 60, 134, "Java");
                text(cs, 160, 134, "A");
                text(cs, 260, 134, "SE");
                text(cs, 60, 154, "Python");
                text(cs, 160, 154, "B");
                text(cs, 260, 154, "PG");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void hLine(PDPageContentStream cs, float x1, float x2, float top) throws IOException {
        cs.addRect(x1, HEIGHT - top - 0.25f, x2 - x1, 0.5f);
    }

    private static void vLine(PDPageContentStream cs, float x, float top1, float top2) throws IOException {
        cs.addRect(x - 0.25f, HEIGHT - top2, 0.5f, top2 - top1);
    }

    private static void text(PDPageContentStream cs, float x, float baselineTop, String s) throws IOException {
        cs.beginText();
        cs.setFont(FONT, 10);
        cs.newLineAtOffset(x, HEIGHT - baselineTop);
        cs.showText(s);
        cs.endText();
    }

    @Test
    void 大きすぎるPDFは読み込まずに失敗する() {
        byte[] huge = new byte[20 * 1024 * 1024 + 1];
        assertThatThrownBy(() -> PdfGridReader.read(new ByteArrayInputStream(huge)))
                .isInstanceOf(IOException.class);
    }

    /**
     * 横に 2 ページへ分かれた表の等価な格子（左は罫線のある表、右上は罫線の無い広い余白）。
     * 結合範囲の判定量は格子全体の約 17 倍で、旧上限（8×行×列+4096）では格子をやめて
     * テキスト解析に落ちていた。新上限（32×行×列+65536）では格子として読めることを固定する。
     */
    @Test
    void 罫線の無い余白が広い表でも格子を作る() throws Exception {
        int rows = 80;
        int cols = 30;
        int blankRows = 15;
        int blankFromCol = 10;
        float pageHeight = 900f;
        byte[] pdf;
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(700f, pageHeight));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                // 横罫線: 余白の行では左の表の範囲だけ、それ以外は全幅
                for (int r = 0; r <= rows; r++) {
                    float top = 50f + r * 10f;
                    float right = (r > 0 && r <= blankRows) ? 50f + blankFromCol * 20f : 50f + cols * 20f;
                    cs.addRect(50f, pageHeight - top - 0.25f, right - 50f, 0.5f);
                }
                // 縦罫線: 余白の列では余白の下から、それ以外は全高
                for (int c = 0; c <= cols; c++) {
                    float x = 50f + c * 20f;
                    float top = (c > blankFromCol && c < cols) ? 50f + blankRows * 10f : 50f;
                    float bottom = 50f + rows * 10f;
                    cs.addRect(x - 0.25f, pageHeight - bottom, 0.5f, bottom - top);
                }
                cs.fill();
                cs.beginText();
                cs.setFont(FONT, 10);
                cs.newLineAtOffset(60f, pageHeight - 65f);
                cs.showText("Java");
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            pdf = out.toByteArray();
        }

        WorkbookGrid grid = PdfGridReader.read(new ByteArrayInputStream(pdf));

        assertThat(grid.isEmpty()).isFalse();
        assertThat(grid.sheets().get(0).rowCount()).isGreaterThanOrEqualTo(rows);
        // 文字は境界の追加で分かれることがあるため、格子が作られたこと自体を見る
        assertThat(grid.toPlainText()).contains("Ja");
    }
}
