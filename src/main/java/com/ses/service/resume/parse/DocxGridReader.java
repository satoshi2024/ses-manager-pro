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
        // TAB を際限なく並べた段落でセルを際限なく作らない（上限を超えた分は最後の要素に残るので捨てる）
        for (String part : TAB.split(line, ExcelGridReader.MAX_COLS + 1)) {
            if (col >= ExcelGridReader.MAX_COLS) {
                break;
            }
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
                if (col >= ExcelGridReader.MAX_COLS) {
                    break;
                }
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

    /**
     * 入れ子の表は深さに上限を設ける（細工された文書で再帰が膨らまないように）。
     * 文字数にも上限を設ける（格子に入れる段階で {@link SheetGrid#MAX_CELL_CHARS} に切るため、
     * それ以上集めても使われない。入れ子の表を広く並べた文書で文字列が膨らむのを防ぐ）。
     */
    private static String cellText(XWPFTableCell cell, int depth) {
        int limit = SheetGrid.MAX_CELL_CHARS * 2;
        List<String> lines = new ArrayList<>();
        int length = 0;
        for (XWPFParagraph p : cell.getParagraphs()) {
            String t = p.getText();
            if (t != null && !t.isBlank()) {
                String stripped = t.strip();
                lines.add(stripped.length() > limit ? stripped.substring(0, limit) : stripped);
                length += stripped.length();
                if (length >= limit) {
                    return String.join("\n", lines);
                }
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
                        length += t.length();
                        if (length >= limit) {
                            break;
                        }
                    }
                }
                if (!parts.isEmpty()) {
                    lines.add(String.join(" ", parts));
                }
                if (length >= limit) {
                    return String.join("\n", lines);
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
            // 次の行で縦結合が続く列を先に集める（セルごとに次の行を走査すると列数の二乗になる）
            java.util.Set<Integer> nextContinued = new java.util.HashSet<>();
            if (r + 1 < rows.size()) {
                for (Cell next : rows.get(r + 1)) {
                    if (next.continued) {
                        nextContinued.add(next.col);
                    }
                }
            }
            for (Cell cell : rows.get(r)) {
                if (cell.col < cols && !cell.continued && nextContinued.contains(cell.col)) {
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
        // 横結合だけのものは、同じ位置から始まる縦結合があればそちらに含める。
        // 開始位置をキーにした Map で最も下まで伸びるものだけを残す（総当たりだと結合数の二乗になる）
        java.util.Map<Long, int[]> byStart = new java.util.LinkedHashMap<>();
        for (int[] m : merges) {
            long key = (long) m[0] * ExcelGridReader.MAX_COLS + m[1];
            int[] current = byStart.get(key);
            if (current == null || m[2] > current[2] || (m[2] == current[2] && m[3] > current[3])) {
                byStart.put(key, m);
            }
        }
        List<int[]> result = new ArrayList<>(byStart.values());
        // 大きい結合範囲から登録する。縦結合の続きの行にある横結合のように、大きい範囲に
        // 含まれる小さい範囲は、格子側で重なりとして飛ばされる
        result.sort((a, b) -> Long.compare(
                (long) (b[2] - b[0] + 1) * (b[3] - b[1] + 1),
                (long) (a[2] - a[0] + 1) * (a[3] - a[1] + 1)));
        for (int[] m : result) {
            builder.merge(m[0], m[1], m[2], Math.min(cols - 1, m[3]));
        }
        return builder.build();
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
