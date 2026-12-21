package com.ses.common.form;

/**
 * 客先提出物での要員表示名（#864）。
 * 匿名化のためフルネームは出さず、イニシャル未設定時はカナ→氏名の先頭1文字＋「.」
 * へフォールバックする（スキルシート／契約書テンプレートと全帳票で統一）。
 * すべて未設定なら {@code null} を返し、呼び出し側の既定表記に委ねる。
 */
public final class EngineerDisplayNames {

    private EngineerDisplayNames() {
    }

    public static String of(String initialName, String fullNameKana, String fullName) {
        if (initialName != null && !initialName.isBlank()) {
            return initialName.trim();
        }
        String source = fullNameKana != null && !fullNameKana.isBlank()
                ? fullNameKana.trim()
                : fullName != null && !fullName.isBlank() ? fullName.trim() : null;
        if (source == null) {
            return null;
        }
        // サロゲートペアでも1文字として切る。
        return source.substring(0, source.offsetByCodePoints(0, 1)) + ".";
    }
}
