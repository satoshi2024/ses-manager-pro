package com.ses.service.resume.parse;

import java.util.List;

/**
 * ブック全体の格子（表示シートだけ）。{@link #toPlainText()} は審査・保存用の抽出テキストで、
 * セルを TAB、行を改行で区切る（従来の「全セルを空白でつなぐ」抽出と違い、表の行列が読み取れる）。
 */
public record WorkbookGrid(List<SheetGrid> sheets) {

    public WorkbookGrid {
        sheets = sheets == null ? List.of() : List.copyOf(sheets);
    }

    public boolean isEmpty() {
        return sheets.stream().allMatch(s -> s.rowCount() == 0);
    }

    public String toPlainText() {
        StringBuilder sb = new StringBuilder();
        for (SheetGrid sheet : sheets) {
            if (sheets.size() > 1) {
                sb.append("【").append(sheet.name()).append("】\n");
            }
            for (int r = 0; r < sheet.rowCount(); r++) {
                // 縦結合の値は最初の行だけに出す。繰り返すと抽出テキストの上限を浪費し、後ろが切り捨てられる
                List<String> texts = sheet.ownRowTexts(r);
                if (texts.isEmpty()) {
                    continue;
                }
                for (int i = 0; i < texts.size(); i++) {
                    if (i > 0) {
                        sb.append('\t');
                    }
                    // セル内改行は空白へ寄せ、1 行 1 レコードの形を保つ
                    sb.append(texts.get(i).replaceAll("\\s*[\\r\\n]+\\s*", " ").trim());
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }
}
