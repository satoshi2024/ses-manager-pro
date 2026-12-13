package com.ses.importcenter.foundation;

import com.ses.common.util.CsvUtils;
import java.io.IOException;
import java.io.Writer;

/**
 * row番号/hash/findingのみをformula injection-safe CSVへ書く。source PIIを出力しない。
 *
 * <p>無害化の規則：先頭文字そのものがTAB・CRの値と、前置の空白・制御文字を飛ばした先頭が
 * {@code =}・{@code +}・{@code -}・{@code @}の値は、全体の前に{@code '}を付ける。{@code -}で始まっても値全体が
 * 十進数として解釈できるもの（通常の負数）は変更しない（R2.6）。
 */
public final class ImportErrorCsvWriter {
    private ImportErrorCsvWriter() { }
    public static void writeHeader(Writer writer) throws IOException {
        append(writer, "sourceRowNumber", "sourceRowHash", "code", "message");
    }
    public static void write(Writer writer, ImportFinding finding) throws IOException {
        append(writer, Long.toString(finding.sourceRowNumber()), finding.sourceRowHash(), finding.code(), finding.message());
    }

    /**
     * 保存済み検証行から作るerror export（A1a）のheader（#391。業務担当者が読める日本語の見出しにし、
     * 項目と理由を分ける。原文・値は出さない）。
     */
    public static void writeRowCodeHeader(Writer writer) throws IOException {
        append(writer, "行番号", "行参照", "項目", "理由");
    }

    /** 保存済み検証行の1 finding分を1行で書く（項目・理由は表示名）。 */
    public static void writeRowCode(Writer writer, long sourceRowNumber, String sourceRowHash,
                                    String fieldLabel, String reasonLabel) throws IOException {
        append(writer, Long.toString(sourceRowNumber), sourceRowHash, fieldLabel, reasonLabel);
    }

    /** error exportの最終行の印。この行が無いCSVは途中で切れている。 */
    public static final String TRAILER_MARKER = "#END";

    /**
     * error export（A1a）の最終行（b-14。W3-05 review P3-1）。
     * {@code #END,<理由行の件数>,<却下行の件数>,最終行（件数の確認用）}（#391で意味を併記）。
     * 全pageを書き終えた後にだけ書くため、途中の失敗（権限取消し・DB障害・行の不一致）で応答が切れたCSVにはこの行が無く、
     * 件数との照合で欠落を発見できる。列数はheaderと同じ4列にする。
     */
    public static void writeRowCodeTrailer(Writer writer, long codeLines, long rejectedRows) throws IOException {
        append(writer, TRAILER_MARKER, Long.toString(codeLines), Long.toString(rejectedRows),
                "最終行（件数の確認用）");
    }

    private static void append(Writer writer, String... values) throws IOException {
        for (int i = 0; i < values.length; i++) {
            if (i > 0) writer.write(',');
            writer.write(CsvUtils.escape(sanitize(values[i])));
        }
        writer.write("\r\n");
    }

    /** CSV injection対策の無害化。error export以外の取込CSV出力も同じ規則を使えるよう公開する。 */
    public static String sanitize(String value) {
        if (value == null || value.isEmpty()) return value;
        char leading = value.charAt(0);
        if (leading == '\t' || leading == '\r') return "'" + value;
        int index = 0;
        while (index < value.length() && (Character.isWhitespace(value.charAt(index)) || Character.isISOControl(value.charAt(index)))) index++;
        if (index == value.length()) return value;
        char first = value.charAt(index);
        if (first == '=' || first == '+' || first == '@' || first == '-') {
            if (first == '-' && isNumeric(value)) return value;
            return "'" + value;
        }
        return value;
    }
    private static boolean isNumeric(String value) {
        try { new java.math.BigDecimal(value); return true; }
        catch (NumberFormatException ignored) { return false; }
    }
}
