package com.ses.service.resume.parse;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Excel（.xlsx / .xls）を {@link WorkbookGrid} に読み込む。
 *
 * <ul>
 *   <li>{@link WorkbookFactory} で xlsx と旧形式 xls の両方を開く。</li>
 *   <li>非表示のシート・行・列は読まない（テンプレートの作業列や隠し行の値を拾わない）。</li>
 *   <li>数式は再計算せず、保存時の計算結果（キャッシュ値）を使う。{@code TODAY()} を今日の日付で計算し直さないため。</li>
 *   <li>日付書式のセルは書式に関係なく {@code yyyy-MM-dd} にする（シリアル値 {@code 45382} や米国式 {@code 12/1/24} を残さない）。</li>
 *   <li>結合セルは左上だけが値を持つ格子として保持する。</li>
 *   <li>上限を超えるシートは飛ばして警告に残し、ブック全体は失敗にしない（読めた部分を返す）。</li>
 * </ul>
 */
public final class ExcelGridReader {

    /** 1 シートで読む上限（巨大な表や細工されたファイルでメモリを使い切らない）。 */
    static final int MAX_ROWS = 3000;
    static final int MAX_COLS = 256;
    /** 表示シート数の上限。スキルシートは通常数シートで、超えるものは細工されたファイルとみなす。 */
    static final int MAX_SHEETS = 20;
    /** 全シート合計の格子数の上限（1 シート上限の格子は配列で約 20MB になるため、合計でも抑える）。 */
    static final int MAX_TOTAL_CELLS = 1_000_000;
    /** 1 シートの結合範囲数の上限。 */
    static final int MAX_MERGED_REGIONS = 100_000;
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE;

    private ExcelGridReader() {
    }

    public static WorkbookGrid read(InputStream in) throws IOException {
        try (Workbook workbook = WorkbookFactory.create(in)) {
            DataFormatter formatter = new DataFormatter(Locale.JAPAN);
            List<SheetGrid> sheets = new ArrayList<>();
            List<String> warnings = new ArrayList<>();
            long totalCells = 0;
            int skippedSheets = 0;
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                if (workbook.isSheetHidden(i) || workbook.isSheetVeryHidden(i)) {
                    continue;
                }
                // 上限を超えるシートは飛ばし、読めたシートだけを返す。ブック全体を失敗にすると、
                // 大きいが正当なブック（書式だけが広く付いた方眼紙シート等）が丸ごと読めなくなる
                if (sheets.size() >= MAX_SHEETS) {
                    skippedSheets++;
                    continue;
                }
                SheetGrid sheet = readSheet(workbook.getSheetAt(i), formatter, MAX_TOTAL_CELLS - totalCells, warnings);
                if (sheet == null) {
                    skippedSheets++;
                    continue;
                }
                totalCells += (long) sheet.rowCount() * sheet.colCount();
                sheets.add(sheet);
            }
            if (skippedSheets > 0) {
                warnings.add("シートが多すぎるため " + skippedSheets + " シートを読み取っていません（上限 "
                        + MAX_SHEETS + " シート、合計 " + MAX_TOTAL_CELLS + " セル）");
            }
            return new WorkbookGrid(sheets, warnings);
        }
    }

    /** 1 シートを読む。セル数の予算を超えるシートは警告を残して null（飛ばす）を返す。 */
    private static SheetGrid readSheet(Sheet sheet, DataFormatter formatter, long cellBudget, List<String> warnings) {
        List<CellRangeAddress> mergedRegions = sheet.getMergedRegions();
        if (mergedRegions.size() > MAX_MERGED_REGIONS) {
            warnings.add("結合セルが多すぎるため、上限を超える結合は読み取っていません: " + sheet.getSheetName());
            mergedRegions = mergedRegions.subList(0, MAX_MERGED_REGIONS);
        }
        int lastPhysicalRow = sheet.getLastRowNum();
        for (CellRangeAddress region : mergedRegions) {
            lastPhysicalRow = Math.max(lastPhysicalRow, region.getLastRow());
        }
        int lastRowNum = Math.min(lastPhysicalRow, MAX_ROWS - 1);
        int maxCol = 0;
        for (int r = 0; r <= lastRowNum; r++) {
            Row row = sheet.getRow(r);
            if (row != null && row.getLastCellNum() > maxCol) {
                maxCol = row.getLastCellNum();
            }
        }
        for (CellRangeAddress region : mergedRegions) {
            maxCol = Math.max(maxCol, region.getLastColumn() + 1);
        }
        if (lastPhysicalRow >= MAX_ROWS || maxCol > MAX_COLS) {
            warnings.add("表が大きいため " + MAX_ROWS + " 行・" + MAX_COLS + " 列を超える部分は読み取っていません: "
                    + sheet.getSheetName());
        }
        maxCol = Math.min(maxCol, MAX_COLS);

        int[] rowIndex = new int[lastRowNum + 1];
        List<Integer> visibleRows = new ArrayList<>();
        for (int r = 0; r <= lastRowNum; r++) {
            Row row = sheet.getRow(r);
            if (row != null && row.getZeroHeight()) {
                rowIndex[r] = -1;
                continue;
            }
            rowIndex[r] = visibleRows.size();
            visibleRows.add(r);
        }
        int[] colIndex = new int[maxCol];
        List<Integer> visibleCols = new ArrayList<>();
        for (int c = 0; c < maxCol; c++) {
            if (sheet.isColumnHidden(c)) {
                colIndex[c] = -1;
                continue;
            }
            colIndex[c] = visibleCols.size();
            visibleCols.add(c);
        }

        if ((long) visibleRows.size() * visibleCols.size() > cellBudget) {
            warnings.add("表が大きすぎるためシートを読み取っていません: " + sheet.getSheetName());
            return null;
        }
        SheetGrid.Builder builder = SheetGrid.builder(sheet.getSheetName(), visibleRows.size(), visibleCols.size());
        for (int r = 0; r < visibleRows.size(); r++) {
            builder.sourceRow(r, visibleRows.get(r));
        }
        for (int c = 0; c < visibleCols.size(); c++) {
            builder.sourceCol(c, visibleCols.get(c));
        }
        for (int r = 0; r < visibleRows.size(); r++) {
            Row row = sheet.getRow(visibleRows.get(r));
            if (row == null) {
                continue;
            }
            for (int c = 0; c < visibleCols.size(); c++) {
                Cell cell = row.getCell(visibleCols.get(c));
                if (cell != null) {
                    String value = format(cell, formatter);
                    if (!value.isEmpty()) {
                        builder.value(r, c, value);
                    }
                }
            }
        }
        for (CellRangeAddress region : mergedRegions) {
            int firstRow = firstVisible(rowIndex, region.getFirstRow(), region.getLastRow());
            int lastRow = lastVisible(rowIndex, region.getFirstRow(), region.getLastRow());
            int firstCol = firstVisible(colIndex, region.getFirstColumn(), region.getLastColumn());
            int lastCol = lastVisible(colIndex, region.getFirstColumn(), region.getLastColumn());
            if (firstRow < 0 || firstCol < 0) {
                continue;
            }
            // 左上が非表示でも、結合範囲の値は元の左上セルが持つ
            String ownerValue = builder.value(firstRow, firstCol);
            if (ownerValue == null || ownerValue.isEmpty()) {
                ownerValue = rawValue(sheet, region.getFirstRow(), region.getFirstColumn(), formatter);
            }
            boolean merged = builder.merge(firstRow, firstCol, lastRow, lastCol);
            // 重なった結合範囲は登録されない。その左上に値を書いても既存の結合範囲の値に隠れるため書かない
            if ((merged || (firstRow == lastRow && firstCol == lastCol))
                    && ownerValue != null && !ownerValue.isEmpty()) {
                builder.value(firstRow, firstCol, ownerValue);
            }
        }
        return builder.build();
    }

    private static String rawValue(Sheet sheet, int r, int c, DataFormatter formatter) {
        Row row = sheet.getRow(r);
        Cell cell = row == null ? null : row.getCell(c);
        return cell == null ? null : format(cell, formatter);
    }

    private static int firstVisible(int[] index, int from, int to) {
        for (int i = Math.max(0, from); i <= to && i < index.length; i++) {
            if (index[i] >= 0) {
                return index[i];
            }
        }
        return -1;
    }

    private static int lastVisible(int[] index, int from, int to) {
        for (int i = Math.min(to, index.length - 1); i >= from && i >= 0; i--) {
            if (index[i] >= 0) {
                return index[i];
            }
        }
        return -1;
    }

    /** セル 1 つを文字列にする。数式はキャッシュ値、日付は yyyy-MM-dd。 */
    static String format(Cell cell, DataFormatter formatter) {
        CellType type = cell.getCellType();
        if (type == CellType.FORMULA) {
            type = cell.getCachedFormulaResultType();
        }
        try {
            return switch (type) {
                case STRING -> {
                    String s = cell.getRichStringCellValue() == null ? "" : cell.getRichStringCellValue().getString();
                    yield s == null ? "" : s.strip();
                }
                case NUMERIC -> numeric(cell, formatter);
                case BOOLEAN -> cell.getBooleanCellValue() ? "TRUE" : "FALSE";
                default -> "";
            };
        } catch (RuntimeException e) {
            // キャッシュ値の型が壊れている等。読めないセルは空として扱う
            return "";
        }
    }

    private static String numeric(Cell cell, DataFormatter formatter) {
        double value = cell.getNumericCellValue();
        CellStyle style = cell.getCellStyle();
        int formatIndex = style == null ? 0 : style.getDataFormat();
        String formatString = style == null ? null : style.getDataFormatString();
        if (DateUtil.isValidExcelDate(value) && value >= 1
                && (DateUtil.isADateFormat(formatIndex, formatString) || isJapaneseDateFormat(formatIndex)
                || looksLikeDateFormat(formatString))) {
            LocalDate date;
            try {
                date = cell.getLocalDateTimeCellValue().toLocalDate();
            } catch (RuntimeException e) {
                date = DateUtil.getLocalDateTime(value).toLocalDate();
            }
            return date.format(ISO);
        }
        // POI が書式文字列を持たない組み込み書式は reserved-0x1F のような文字列で返る。
        // そのまま整形すると reserved-32338x1F のような意味の無い文字列になるため数値のまま返す
        if (formatString == null || formatString.toLowerCase(Locale.ROOT).startsWith("reserved-")) {
            return plainNumber(value);
        }
        String formatted = formatter.formatRawCellContents(value, formatIndex, formatString);
        return formatted == null ? plainNumber(value) : formatted.strip();
    }

    /**
     * 日本語ロケールの組み込み日付書式か。日本語版 Excel で「yyyy年m月d日」等を選ぶと
     * 書式文字列は書かれず組み込み ID（31 等）だけが残り、POI は reserved-0x1F と返すため
     * {@link DateUtil#isADateFormat} では日付と判定できない。
     */
    private static boolean isJapaneseDateFormat(int formatIndex) {
        return (formatIndex >= 27 && formatIndex <= 36) || (formatIndex >= 50 && formatIndex <= 58);
    }

    private static boolean looksLikeDateFormat(String formatString) {
        if (formatString == null) {
            return false;
        }
        String f = formatString.toLowerCase(Locale.ROOT).replaceAll("\"[^\"]*\"", "");
        return (f.contains("yy") && f.contains("m")) || f.contains("ggge") || (f.contains("年") && f.contains("月"));
    }

    private static String plainNumber(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }
}
