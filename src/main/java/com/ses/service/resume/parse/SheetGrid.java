package com.ses.service.resume.parse;

import org.apache.poi.ss.util.CellReference;

/**
 * 1 シート分の二次元セル格子（スキルシート規則解析の入力）。
 *
 * <p>非表示の行・列は {@link ExcelGridReader} が取り除いた後の格子で、行番号・列番号は詰めた後の値。元のセル番地は
 * {@link #address(int, int)} で引ける（審査画面や警告に「B34」のような出所を出すため）。結合セルは左上（owner）だけが値を持ち、
 * 結合範囲内のどのセルから {@link #text(int, int)} を読んでも owner の値を返す。</p>
 */
public final class SheetGrid {

    /**
     * 1 セルに入れる文字列の上限。業務内容は解析時に 2,000 文字、自己PRは 1,000 文字で切るため、
     * これを超えるセルは解析結果にそのまま入ることはなく、長文のまま正規表現等へ渡すと
     * 計算量が膨らむだけになる。超えた分は {@link Builder#value} で切り、警告に出す。
     */
    static final int MAX_CELL_CHARS = 4000;

    private final String name;
    private final int truncatedCells;
    private final int rowCount;
    private final int colCount;
    private final String[][] values;
    private final int[][] ownerRow;
    private final int[][] ownerCol;
    private final int[][] lastRow;
    private final int[][] lastCol;
    private final int[] sourceRow;
    private final int[] sourceCol;

    private SheetGrid(Builder builder) {
        this.name = builder.name;
        this.rowCount = builder.rowCount;
        this.colCount = builder.colCount;
        this.values = builder.values;
        this.ownerRow = builder.ownerRow;
        this.ownerCol = builder.ownerCol;
        this.lastRow = builder.lastRow;
        this.lastCol = builder.lastCol;
        this.sourceRow = builder.sourceRow;
        this.sourceCol = builder.sourceCol;
        this.truncatedCells = builder.truncatedCells;
    }

    /** 上限（{@link #MAX_CELL_CHARS}）を超えて切り捨てたセルの数。 */
    public int truncatedCells() {
        return truncatedCells;
    }

    /** 読み取り時に切り捨てた内容があれば、確認画面に出す警告を返す。 */
    public java.util.List<String> warnings() {
        if (truncatedCells == 0) {
            return java.util.List.of();
        }
        return java.util.List.of("長すぎるセル " + truncatedCells + " 件は先頭 " + MAX_CELL_CHARS
                + " 文字までしか読み取っていません（" + name + "）");
    }

    public static Builder builder(String name, int rowCount, int colCount) {
        return new Builder(name, rowCount, colCount);
    }

    public String name() {
        return name;
    }

    public int rowCount() {
        return rowCount;
    }

    public int colCount() {
        return colCount;
    }

    public boolean inRange(int r, int c) {
        return r >= 0 && c >= 0 && r < rowCount && c < colCount;
    }

    /** セルの値（結合範囲内なら owner の値）。範囲外・空は空文字。 */
    public String text(int r, int c) {
        if (!inRange(r, c)) {
            return "";
        }
        String value = values[ownerRow[r][c]][ownerCol[r][c]];
        return value == null ? "" : value;
    }

    public boolean isBlank(int r, int c) {
        return text(r, c).isBlank();
    }

    /** このセルが結合範囲の左上（または結合していないセル）か。 */
    public boolean isOwner(int r, int c) {
        return inRange(r, c) && ownerRow[r][c] == r && ownerCol[r][c] == c;
    }

    public int ownerRow(int r, int c) {
        return ownerRow[r][c];
    }

    public int ownerCol(int r, int c) {
        return ownerCol[r][c];
    }

    /** セルを含む結合範囲の最終行。 */
    public int lastRow(int r, int c) {
        return lastRow[ownerRow[r][c]][ownerCol[r][c]];
    }

    /** セルを含む結合範囲の最終列。 */
    public int lastCol(int r, int c) {
        return lastCol[ownerRow[r][c]][ownerCol[r][c]];
    }

    /** 結合範囲の識別子（owner の位置）。同じ結合範囲を二度数えないために使う。 */
    public int ownerKey(int r, int c) {
        return ownerRow[r][c] * Math.max(1, colCount) + ownerCol[r][c];
    }

    /** 元ファイルでのセル番地（例: {@code B34}）。テキスト由来の格子では行と列の番号から作る。 */
    public String address(int r, int c) {
        if (!inRange(r, c)) {
            return "";
        }
        int row = sourceRow[ownerRow[r][c]];
        int col = sourceCol[ownerCol[r][c]];
        return CellReference.convertNumToColString(col) + (row + 1);
    }

    /**
     * 確認者に見せる原文の場所。Excel はシート名とセル番地（{@code スキルシート!B12}）、
     * Word・PDF・テキストは何行目か（セル番地は元の文書に無いため）。
     */
    public String location(int r, int c) {
        if (!inRange(r, c)) {
            return "";
        }
        int row = sourceRow[ownerRow[r][c]] + 1;
        return switch (name) {
            case "docx" -> "Word の " + row + " 行目";
            case "pdf" -> "PDF の表の " + row + " 行目";
            case "text" -> "本文の " + row + " 行目";
            default -> name + "!" + address(r, c);
        };
    }

    /** 行の owner セルの値を左から順に返す（空は除く）。 */
    public java.util.List<String> rowTexts(int r) {
        java.util.List<String> result = new java.util.ArrayList<>();
        if (r < 0 || r >= rowCount) {
            return result;
        }
        int c = 0;
        while (c < colCount) {
            String t = text(r, c);
            if (!t.isBlank()) {
                result.add(t);
            }
            c = lastCol(r, c) + 1;
        }
        return result;
    }

    public boolean isRowBlank(int r) {
        return rowTexts(r).isEmpty();
    }

    /**
     * 行のうち、この行が左上（owner）であるセルの値だけを左から順に返す（空は除く）。
     * 縦に結合したセルの値は最初の行にだけ現れるため、プレーンテキスト化で同じ値を何行も繰り返さない。
     */
    public java.util.List<String> ownRowTexts(int r) {
        java.util.List<String> result = new java.util.ArrayList<>();
        if (r < 0 || r >= rowCount) {
            return result;
        }
        for (int c = 0; c < colCount; c++) {
            if (isOwner(r, c)) {
                String t = text(r, c);
                if (!t.isBlank()) {
                    result.add(t);
                }
            }
        }
        return result;
    }

    /** {@link SheetGrid} の組み立て。 */
    public static final class Builder {
        private final String name;
        private final int rowCount;
        private final int colCount;
        private final String[][] values;
        private final int[][] ownerRow;
        private final int[][] ownerCol;
        private final int[][] lastRow;
        private final int[][] lastCol;
        private final int[] sourceRow;
        private final int[] sourceCol;
        private final boolean[][] merged;
        private final boolean[][] truncated;
        private int truncatedCells;
        /** 結合範囲の走査量の合計。重なった結合範囲を大量に並べられても走査が際限なく増えないようにする。 */
        private long mergeScanWork;

        private Builder(String name, int rowCount, int colCount) {
            this.name = name == null ? "" : name;
            this.rowCount = Math.max(0, rowCount);
            this.colCount = Math.max(0, colCount);
            this.values = new String[this.rowCount][this.colCount];
            this.ownerRow = new int[this.rowCount][this.colCount];
            this.ownerCol = new int[this.rowCount][this.colCount];
            this.lastRow = new int[this.rowCount][this.colCount];
            this.lastCol = new int[this.rowCount][this.colCount];
            this.sourceRow = new int[this.rowCount];
            this.sourceCol = new int[this.colCount];
            this.merged = new boolean[this.rowCount][this.colCount];
            this.truncated = new boolean[this.rowCount][this.colCount];
            for (int r = 0; r < this.rowCount; r++) {
                sourceRow[r] = r;
                for (int c = 0; c < this.colCount; c++) {
                    ownerRow[r][c] = r;
                    ownerCol[r][c] = c;
                    lastRow[r][c] = r;
                    lastCol[r][c] = c;
                }
            }
            for (int c = 0; c < this.colCount; c++) {
                sourceCol[c] = c;
            }
        }

        public Builder value(int r, int c, String value) {
            if (r >= 0 && c >= 0 && r < rowCount && c < colCount) {
                if (value != null && value.length() > MAX_CELL_CHARS) {
                    int end = MAX_CELL_CHARS;
                    // サロゲートペアの途中で切らない
                    if (Character.isHighSurrogate(value.charAt(end - 1))) {
                        end--;
                    }
                    value = value.substring(0, end);
                    if (!truncated[r][c]) {
                        truncated[r][c] = true;
                        truncatedCells++;
                    }
                } else if (truncated[r][c]) {
                    truncated[r][c] = false;
                    truncatedCells--;
                }
                values[r][c] = value;
            }
            return this;
        }

        public String value(int r, int c) {
            return (r >= 0 && c >= 0 && r < rowCount && c < colCount) ? values[r][c] : null;
        }

        public Builder sourceRow(int r, int source) {
            if (r >= 0 && r < rowCount) {
                sourceRow[r] = source;
            }
            return this;
        }

        public Builder sourceCol(int c, int source) {
            if (c >= 0 && c < colCount) {
                sourceCol[c] = source;
            }
            return this;
        }

        /**
         * 結合範囲を登録する。owner（左上）の値だけを残し、範囲内の他のセルの値は捨てる。
         *
         * <p>すでに結合済みのセルを含む範囲（重なった結合範囲）は登録しない。Excel 本来は重なりを
         * 作らないが、細工したファイルでは同じ範囲を上限まで並べられ、範囲内の全セルを書き換える
         * 処理が範囲の数 × 面積に膨らむ。走査量の合計にも上限（格子全体の 4 倍）を設け、
         * 重なりが範囲の末尾にある細工でも走査が際限なく増えないようにする。
         * 正当な結合範囲は重ならないため、走査量の合計は格子全体を超えない。</p>
         *
         * @return 登録したら true。1 マスだけの範囲・重なった範囲・走査量の上限を超えた範囲は false
         */
        public boolean merge(int firstRow, int firstCol, int endRow, int endCol) {
            int r1 = Math.max(0, firstRow);
            int c1 = Math.max(0, firstCol);
            int r2 = Math.min(rowCount - 1, endRow);
            int c2 = Math.min(colCount - 1, endCol);
            if (r1 > r2 || c1 > c2 || (r1 == r2 && c1 == c2)) {
                return false;
            }
            long scanLimit = 4L * rowCount * colCount + 1024;
            for (int r = r1; r <= r2; r++) {
                for (int c = c1; c <= c2; c++) {
                    if (++mergeScanWork > scanLimit || merged[r][c]) {
                        return false;
                    }
                }
            }
            for (int r = r1; r <= r2; r++) {
                for (int c = c1; c <= c2; c++) {
                    merged[r][c] = true;
                    ownerRow[r][c] = r1;
                    ownerCol[r][c] = c1;
                    if (r != r1 || c != c1) {
                        values[r][c] = null;
                        if (truncated[r][c]) {
                            truncated[r][c] = false;
                            truncatedCells--;
                        }
                    }
                }
            }
            lastRow[r1][c1] = r2;
            lastCol[r1][c1] = c2;
            return true;
        }

        public SheetGrid build() {
            return new SheetGrid(this);
        }
    }
}
