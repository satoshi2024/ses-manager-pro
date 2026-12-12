package com.ses.service.resume.parse;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** スキルシート解析で共通に使う文字列の整形。 */
final class ResumeText {

    private static final String PAREN_OPEN = "(（【[［<＜";
    private static final String PAREN_CLOSE = ")）】]］>＞";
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
        return labelKey(stripParen(nfkc(text)));
    }

    /**
     * 括弧書き（開き括弧から最初の閉じ括弧まで）を外す。正規表現で書くと、閉じ括弧の無い
     * 開き括弧を何千個も並べた入力で二乗の時間がかかるため、1 回の走査で処理する。
     */
    static String stripParen(String text) {
        StringBuilder sb = null;
        int i = 0;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (PAREN_OPEN.indexOf(ch) >= 0) {
                int close = -1;
                for (int j = i + 1; j < text.length(); j++) {
                    if (PAREN_CLOSE.indexOf(text.charAt(j)) >= 0) {
                        close = j;
                        break;
                    }
                }
                if (close < 0) {
                    break;
                }
                if (sb == null) {
                    sb = new StringBuilder(text.length());
                    sb.append(text, 0, i);
                }
                i = close + 1;
                continue;
            }
            if (sb != null) {
                sb.append(ch);
            }
            i++;
        }
        if (sb == null) {
            return text;
        }
        sb.append(text, i, text.length());
        return sb.toString();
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
