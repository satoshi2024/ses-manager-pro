package com.ses.common.util;

/**
 * 画面で入力する文の、文字ごとの規則。機能の開放の理由・設定（{@code FeatureEnablementText}）と、本人確認の手順書の名称
 * （{@code PrivacyDsarRules}）が同じ規則を使う（写しを作らない。ENT-FE-C4）。
 *
 * <p>「見た目に何も出ない」は、空白・書式の文字のほかに、分類は文字・記号・結合文字でも表示されないもの。分類と未割当ての判定は、実行している
 * JDK の Unicode の版による（新しい版で割り当てられた文字は、その版に対応した JDK になるまで使えない）。</p>
 */
public final class VisibleText {

    private VisibleText() {
    }

    /**
     * どの文にも使えない文字か（制御文字・書式の文字（零幅文字・双方向の制御文字等）・行と段落の区切り・対にならない surrogate・私用領域・
     * 未割当て）。改行を使う文は、呼出し側で改行を除いて判定する。
     */
    public static boolean isUnusable(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                 Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> true;
            default -> false;
        };
    }

    /** 見た目に何も出ない文字か（分類は文字・記号。ハングルの埋め字、点字の空白、音楽記号の空の符頭）。 */
    public static boolean isInvisible(int codePoint) {
        return switch (codePoint) {
            case 0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800, 0x1D159 -> true;
            default -> false;
        };
    }

    /**
     * 前の文字の見た目を変えるだけ、または何も出ない結合文字か（異体字の選択、結合の抑止、クメール・モンゴル文字の選択符）。見た目が同じで
     * 値の違う文を作れるため、値を比べる文（手順書の名称）には使えない。
     */
    public static boolean isDefaultIgnorableMark(int codePoint) {
        return codePoint == 0x034F || codePoint == 0x17B4 || codePoint == 0x17B5
                || codePoint >= 0x180B && codePoint <= 0x180D || codePoint == 0x180F
                || codePoint >= 0xFE00 && codePoint <= 0xFE0F
                || codePoint >= 0xE0100 && codePoint <= 0xE01EF;
    }

    /** 目に見える文字が1つ以上あるか（空白・結合文字・見えない文字だけなら false）。 */
    public static boolean hasVisible(String text) {
        return text.codePoints().anyMatch(codePoint -> !Character.isWhitespace(codePoint)
                && !Character.isSpaceChar(codePoint) && !isInvisible(codePoint)
                && Character.getType(codePoint) != Character.NON_SPACING_MARK
                && Character.getType(codePoint) != Character.ENCLOSING_MARK);
    }
}
