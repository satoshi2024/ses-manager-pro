package com.ses.common.form;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 帳票共通の書式（#823 F-00）。
 * 金額は円未満なしの桁区切り、日付は日本語 {@code yyyy年M月d日}／英語 {@code Dec 20, 2026}、
 * 時間は小数2桁＋{@code h}。全帳票PDFはここを通し、帳票ごとの手書き書式を持たない。
 */
public final class FormFormats {

    private FormFormats() {
    }

    private static String language(Locale locale) {
        return locale == null ? "ja" : locale.getLanguage();
    }

    /**
     * ラベルと値の区切りコロン。zh/ko は全角 {@code ：}（後ろに空白を付けない）、
     * ja/en・未対応言語は {@code ": "}。
     *
     * <p>zh/ko で ASCII コロンを使うと、同梱 Noto Sans CJK サブセットの CFF 埋め込みが
     * 壊れて帳票全体が □ になる（{@code FormLayout} のラベル区切りと同じ理由）。
     * システムが生成する区切りは、帳票ごとに {@code ": "} を直書きせず必ずここを通す。
     * 利用者が入力した値の中のコロンは原文のまま（変換対象はシステム生成分だけ）。</p>
     */
    public static String labelSeparator(Locale locale) {
        return switch (language(locale)) {
            case "zh", "ko" -> "：";
            default -> ": ";
        };
    }

    /** 区切りコロン単体（後ろに値を続けない署名欄等）。zh/ko は全角 {@code ：}、他は {@code :}。 */
    public static String colonMark(Locale locale) {
        return switch (language(locale)) {
            case "zh", "ko" -> "：";
            default -> ":";
        };
    }

    /**
     * 項目同士の区切りセミコロン。zh/ko は全角 {@code ；}、ja/en・未対応言語は {@code "; "}。
     * ASCII セミコロンも zh/ko ではコロンと同じく CFF 埋め込みを壊すため、ここを通す。
     */
    public static String semicolonSeparator(Locale locale) {
        return switch (language(locale)) {
            case "zh", "ko" -> "；";
            default -> "; ";
        };
    }

    /** 金額: ja {@code ¥1,234,567}／en {@code JPY 1,234,567}。負数は符号を先頭に付ける。nullは0。 */
    public static String yen(BigDecimal amount, Locale locale) {
        long value = amount == null ? 0L : amount.setScale(0, RoundingMode.HALF_UP).longValue();
        String digits = NumberFormat.getIntegerInstance(Locale.US).format(Math.abs(value));
        String sign = value < 0 ? "-" : "";
        return "ja".equals(language(locale)) ? sign + "¥" + digits : sign + "JPY " + digits;
    }

    /** 金額（通貨記号なし・桁区切り）。明細表の単価・金額列用。nullは0。 */
    public static String yenPlain(BigDecimal amount) {
        long value = amount == null ? 0L : amount.setScale(0, RoundingMode.HALF_UP).longValue();
        String digits = NumberFormat.getIntegerInstance(Locale.US).format(Math.abs(value));
        return (value < 0 ? "-" : "") + digits;
    }

    /** 日付: ja {@code 2026年12月20日}／en {@code Dec 20, 2026}。nullは {@code -}。 */
    public static String date(LocalDate date, Locale locale) {
        if (date == null) {
            return "-";
        }
        return switch (language(locale)) {
            case "en" -> date.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US));
            case "ko" -> date.getYear() + "년 " + date.getMonthValue() + "월 "
                    + date.getDayOfMonth() + "일";
            // ja・zh は年月日表記が共通
            default -> date.getYear() + "年" + date.getMonthValue() + "月"
                    + date.getDayOfMonth() + "日";
        };
    }

    /** 時間: {@code 160.25h}（小数2桁）。nullは {@code -}。 */
    public static String hours(BigDecimal hours) {
        if (hours == null) {
            return "-";
        }
        return hours.setScale(2, RoundingMode.HALF_UP).toPlainString() + "h";
    }

    /** 数量: 末尾ゼロを落とした素の数値（{@code 1}、{@code 10.50}→{@code 10.5}）。nullは {@code -}。 */
    public static String quantity(BigDecimal quantity) {
        if (quantity == null) {
            return "-";
        }
        return quantity.stripTrailingZeros().toPlainString();
    }
}
