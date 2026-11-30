package com.ses.architecture;

/**
 * 走査の守りが読む Java の原文の前処理（コメントだけを除く）。文字列・文字・text block の中の {@code //}・{@code /*} をコメントとして
 * 扱わない（扱うと、同じ行の後ろにある読取りが走査から消える。ENT-FE-C3）。
 */
final class JavaSourceText {

    private JavaSourceText() {
    }

    /** コメントを空白にした原文（文字列の中身は残す）。 */
    static String withoutComments(String source) {
        StringBuilder code = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
                code.append(' ');
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
                code.append(' ');
            } else if (source.startsWith("\"\"\"", i)) {
                i = copyUntil(source, i, "\"\"\"", code);
            } else if (source.charAt(i) == '"') {
                i = copyUntil(source, i, "\"", code);
            } else if (source.charAt(i) == '\'') {
                i = copyUntil(source, i, "'", code);
            } else {
                code.append(source.charAt(i++));
            }
        }
        return code.toString();
    }

    /** 開きの引用符から閉じの引用符まで（escape を飛ばして）写し、その次の位置を返す。 */
    private static int copyUntil(String source, int start, String quote, StringBuilder code) {
        int i = start + quote.length();
        while (i < source.length() && !source.startsWith(quote, i)) {
            i += source.charAt(i) == '\\' ? 2 : 1;
        }
        int end = Math.min(i + quote.length(), source.length());
        code.append(source, start, end);
        return end;
    }
}
