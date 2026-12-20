package com.ses.common.util;

/**
 * LIKE検索語のワイルドカード（{@code %}・{@code _}・エスケープ文字自体）を
 * 文字として扱うためのエスケープ（#795）。
 *
 * <p>MyBatis-Plusの {@code like()} は値を {@code %値%} で包むだけで
 * エスケープしないため、検索語に {@code %} や {@code _} が入ると
 * 全件一致してしまう。既定のエスケープ文字（バックスラッシュ）で
 * 退避した値を渡すことで、MySQL・H2のどちらでも文字として一致させる。
 * SQL側で組み立てるLIKEは {@code ESCAPE '!'} とREPLACEで同じことをする。
 */
public final class LikeEscape {

    private LikeEscape() {
    }

    /** 検索語中の {@code \}・{@code %}・{@code _} をエスケープする。nullはnullのまま。 */
    public static String escape(String value) {
        if (value == null) {
            return null;
        }
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
