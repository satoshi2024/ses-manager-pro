package com.ses.service.resume.parse;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * プレーンテキスト（PDF・Word の抽出結果）を擬似的な格子にする。1 行を 1 行、TAB または 2 つ以上の半角空白を
 * セル境界とみなす。Word の表は TAB 区切りで抽出されるので、表の列がそのまま列になる。
 * 全角空白（{@code 山田　太郎}）は氏名の中に現れるため境界にしない。
 */
public final class TextGridBuilder {

    private static final Pattern CELL_SEPARATOR = Pattern.compile("\\t+| {2,}");
    private static final int MAX_LINES = 5000;

    private TextGridBuilder() {
    }

    public static WorkbookGrid build(String text) {
        if (text == null || text.isBlank()) {
            return new WorkbookGrid(List.of());
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<String[]> rows = new ArrayList<>();
        int maxCols = 1;
        for (int i = 0; i < lines.length && rows.size() < MAX_LINES; i++) {
            String line = lines[i].strip();
            // 区切りを際限なく並べた行でセルを際限なく作らない（上限を超えた分は最後の要素に残るので捨てる）
            String[] cells = line.isEmpty() ? new String[0]
                    : CELL_SEPARATOR.split(line, ExcelGridReader.MAX_COLS + 1);
            rows.add(cells);
            maxCols = Math.max(maxCols, cells.length);
        }
        SheetGrid.Builder builder = SheetGrid.builder("text", rows.size(), Math.min(maxCols, ExcelGridReader.MAX_COLS));
        for (int r = 0; r < rows.size(); r++) {
            String[] cells = rows.get(r);
            for (int c = 0; c < cells.length && c < ExcelGridReader.MAX_COLS; c++) {
                String v = cells[c].strip();
                if (!v.isEmpty()) {
                    builder.value(r, c, v);
                }
            }
        }
        return new WorkbookGrid(List.of(builder.build()));
    }
}
