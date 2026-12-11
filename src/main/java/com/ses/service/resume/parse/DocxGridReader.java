package com.ses.service.resume.parse;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFSDT;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Word（docx）のスキルシートを {@link SheetGrid} にする。
 *
 * <p>本文を上から順に 1 枚のシートへ積む。段落は 1 行（TAB があれば TAB をセル境界にする）、表は表の行をそのまま行にし、
 * 横の結合（gridSpan）と縦の結合（vMerge）を結合セルにする。セル内の段落は改行でつなぐ。
 * こうすると Excel・PDF と同じ {@link ResumeGridParser} で読める。</p>
 */
public final class DocxGridReader {

    private static final Pattern TAB = Pattern.compile("\\t+");
    /** 段落の間の連続した空行は 1 行にまとめる（Word は余白に空の段落を多用する）。 */
    private static final int MAX_BLANK_LINES = 1;

    private DocxGridReader() {
    }

    public static WorkbookGrid read(InputStream is) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(is)) {
            List<List<Cell>> rows = new ArrayList<>();
            for (IBodyElement element : doc.getBodyElements()) {
                if (rows.size() >= ExcelGridReader.MAX_ROWS) {
                    break;
                }
                if (element instanceof XWPFParagraph p) {
                    addLine(rows, p.getText());
                } else if (element instanceof XWPFSDT sdt) {
                    for (String line : sdt.getContent().getText().split("\n")) {
                        addLine(rows, line);
                    }
                } else if (element instanceof XWPFTable table) {
                    addTable(rows, table);
                }
            }
            return new WorkbookGrid(List.of(toSheet(rows)));
        }
    }

    private static void addLine(List<List<Cell>> rows, String text) {
        String line = text == null ? "" : text.strip();
        if (line.isEmpty()) {
            int blanks = 0;
            for (int i = rows.size() - 1; i >= 0 && rows.get(i).isEmpty(); i--) {
                blanks++;
            }
            if (blanks < MAX_BLANK_LINES && !rows.isEmpty()) {
                rows.add(new ArrayList<>());
            }
            return;
        }
        List<Cell> row = new ArrayList<>();
        int col = 0;
        for (String part : TAB.split(line)) {
            if (!part.isBlank()) {
                row.add(new Cell(col, 1, part.strip(), false));
            }
            col++;
        }
        rows.add(row);
    }

    private static void addTable(List<List<Cell>> rows, XWPFTable table) {
        for (XWPFTableRow tableRow : table.getRows()) {
            List<Cell> row = new ArrayList<>();
            int col = 0;
            for (XWPFTableCell cell : tableRow.getTableCells()) {
                int span = gridSpan(cell);
                boolean continued = isVerticalContinuation(cell);
                row.add(new Cell(col, span, continued ? "" : cellText(cell), continued));
                col += span;
            }
            rows.add(row);
            if (rows.size() >= ExcelGridReader.MAX_ROWS) {
                return;
            }
        }
        // 表の後ろに空行を 1 つ置き、次の段落や表と行がつながらないようにする
        rows.add(new ArrayList<>());
    }

    private static String cellText(XWPFTableCell cell) {
        return cellText(cell, 0);
    }

    /** 入れ子の表は深さに上限を設ける（細工された文書で再帰が膨らまないように）。 */
    private static String cellText(XWPFTableCell cell, int depth) {
        List<String> lines = new ArrayList<>();
        for (XWPFParagraph p : cell.getParagraphs()) {
            String t = p.getText();
            if (t != null && !t.isBlank()) {
                lines.add(t.strip());
            }
        }
        if (depth >= 5) {
            return String.join("\n", lines);
        }
        for (XWPFTable nested : cell.getTables()) {
            for (XWPFTableRow r : nested.getRows()) {
                List<String> parts = new ArrayList<>();
                for (XWPFTableCell c : r.getTableCells()) {
                    String t = cellText(c, depth + 1);
                    if (!t.isBlank()) {
                        parts.add(t.replace('\n', ' '));
                    }
                }
                if (!parts.isEmpty()) {
                    lines.add(String.join(" ", parts));
                }
            }
        }
        return String.join("\n", lines);
    }

    private static int gridSpan(XWPFTableCell cell) {
        CTTcPr pr = cell.getCTTc().getTcPr();
        if (pr != null && pr.isSetGridSpan()) {
            BigInteger v = pr.getGridSpan().getVal();
            if (v != null && v.intValue() > 1) {
                return Math.min(v.intValue(), ExcelGridReader.MAX_COLS);
            }
        }
        return 1;
    }

    /** 縦結合の 2 行目以降（vMerge が restart でない）か。 */
    private static boolean isVerticalContinuation(XWPFTableCell cell) {
        CTTcPr pr = cell.getCTTc().getTcPr();
        if (pr == null || !pr.isSetVMerge()) {
            return false;
        }
        STMerge.Enum val = pr.getVMerge().getVal();
        return val == null || val == STMerge.CONTINUE;
    }

    private static SheetGrid toSheet(List<List<Cell>> rows) {
        while (!rows.isEmpty() && rows.get(rows.size() - 1).isEmpty()) {
            rows.remove(rows.size() - 1);
        }
        int cols = 1;
        for (List<Cell> row : rows) {
            for (Cell c : row) {
                cols = Math.max(cols, c.col + c.span);
            }
        }
        cols = Math.min(cols, ExcelGridReader.MAX_COLS);
        SheetGrid.Builder builder = SheetGrid.builder("docx", rows.size(), cols);
        // 縦結合の範囲: 各列で直近の開始行を覚えておき、続きの行まで伸ばす
        int[] mergeStart = new int[cols];
        java.util.Arrays.fill(mergeStart, -1);
        int[] mergeEnd = new int[cols];
        int[] mergeSpan = new int[cols];
        List<int[]> merges = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            boolean[] continued = new boolean[cols];
            for (Cell cell : rows.get(r)) {
                if (cell.col >= cols) {
                    continue;
                }
                if (cell.continued && mergeStart[cell.col] >= 0 && mergeEnd[cell.col] == r - 1) {
                    mergeEnd[cell.col] = r;
                    continued[cell.col] = true;
                    continue;
                }
                if (!cell.text.isEmpty()) {
                    builder.value(r, cell.col, cell.text);
                }
                if (cell.span > 1) {
                    merges.add(new int[]{r, cell.col, r, Math.min(cols - 1, cell.col + cell.span - 1)});
                }
            }
            for (int c = 0; c < cols; c++) {
                if (mergeStart[c] >= 0 && !continued[c]) {
                    closeMerge(merges, mergeStart, mergeEnd, mergeSpan, c);
                }
            }
            for (Cell cell : rows.get(r)) {
                if (cell.col < cols && !cell.continued && isRestart(rows, r, cell)) {
                    mergeStart[cell.col] = r;
                    mergeEnd[cell.col] = r;
                    mergeSpan[cell.col] = cell.span;
                }
            }
        }
        for (int c = 0; c < cols; c++) {
            if (mergeStart[c] >= 0) {
                closeMerge(merges, mergeStart, mergeEnd, mergeSpan, c);
            }
        }
        // 横結合だけのものは、同じ位置から始まる縦結合があればそちらに含める
        List<int[]> result = new ArrayList<>();
        for (int[] m : merges) {
            boolean covered = false;
            for (int[] other : merges) {
                if (other != m && other[0] == m[0] && other[1] == m[1] && other[2] > m[2]) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                result.add(m);
            }
        }
        for (int[] m : result) {
            builder.merge(m[0], m[1], m[2], m[3]);
        }
        return builder.build();
    }

    /** 次の行の同じ列が縦結合の続きなら、この行のセルを結合の開始とする。 */
    private static boolean isRestart(List<List<Cell>> rows, int r, Cell cell) {
        if (r + 1 >= rows.size()) {
            return false;
        }
        for (Cell next : rows.get(r + 1)) {
            if (next.col == cell.col && next.continued) {
                return true;
            }
        }
        return false;
    }

    private static void closeMerge(List<int[]> merges, int[] start, int[] end, int[] span, int c) {
        if (end[c] > start[c]) {
            merges.add(new int[]{start[c], c, end[c], c + Math.max(1, span[c]) - 1});
        }
        start[c] = -1;
    }

    private record Cell(int col, int span, String text, boolean continued) {
    }
}
