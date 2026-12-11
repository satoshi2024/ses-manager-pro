package com.ses.service.resume.parse;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** スキルシート解析で共通に使う文字列の整形。 */
final class ResumeText {

    private static final Pattern PAREN = Pattern.compile("[(（【\\[［<＜][^)）】\\]］>＞]*[)）】\\]］>＞]");
    private static final Pattern YEARS = Pattern.compile("^(?:約)?\\s*(\\d{1,2}(?:[.,]\\d)?)\\s*(?:年|y|yr|years?)(?:\\s*(\\d{1,2})\\s*(?:ヶ月|か月|カ月|ヵ月|ケ月|月))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MONTHS_ONLY = Pattern.compile("^(?:約)?\\s*(\\d{1,3})\\s*(?:ヶ月|か月|カ月|ヵ月|ケ月|月|m)$", Pattern.CASE_INSENSITIVE);

    private ResumeText() {
    }

    static String nfkc(String text) {
        return text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    /** ラベル比較用の形。空白・記号・括弧書きを外す。 */
    static String labelKey(String text) {
        String t = nfkc(text).replaceAll("[\\s　]+", "");
        t = t.replaceAll("^[■□◆◇●・*※]+", "").replaceAll("[:：]+$", "");
        return t.toLowerCase(Locale.ROOT);
    }

    /** 括弧書きも外したラベル比較用の形（例: {@code 氏名(漢字)} → {@code 氏名}）。 */
    static String labelKeyWithoutParen(String text) {
        return labelKey(PAREN.matcher(nfkc(text)).replaceAll(""));
    }

    /** 縦書きの見出し（1 文字ずつ改行）を詰める。 */
    static String compact(String text) {
        return nfkc(text).replaceAll("[\\s　]+", "");
    }

    /** 表示用に空白を整える（改行は残す）。 */
    static String tidy(String text) {
        if (text == null) {
            return "";
        }
        String t = nfkc(text).replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder sb = new StringBuilder();
        for (String line : t.split("\n")) {
            String s = line.replaceAll("[ \\t　]+", " ").strip();
            if (!s.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(s);
            }
        }
        return sb.toString();
    }

    static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /**
     * 「3年」「2年6ヶ月」「18ヶ月」「1.5年」を月数にする。読めなければ -1。
     */
    static int parseMonths(String text) {
        String t = nfkc(text).replaceAll("\\s+", "");
        if (t.isEmpty()) {
            return -1;
        }
        java.util.regex.Matcher y = YEARS.matcher(t);
        if (y.matches()) {
            double years = Double.parseDouble(y.group(1).replace(',', '.'));
            int months = y.group(2) == null ? 0 : Integer.parseInt(y.group(2));
            return (int) Math.round(years * 12) + months;
        }
        java.util.regex.Matcher m = MONTHS_ONLY.matcher(t);
        if (m.matches()) {
            return Integer.parseInt(m.group(1));
        }
        return -1;
    }

    static boolean isYearsText(String text) {
        return parseMonths(text) >= 0;
    }
}
