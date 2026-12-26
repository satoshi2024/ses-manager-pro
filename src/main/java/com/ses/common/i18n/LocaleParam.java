package com.ses.common.i18n;

import java.util.Locale;

/**
 * {@code ?lang=} クエリパラメータのロケール解釈（#1443）。
 *
 * <p>画面の言語切替・文言束の接尾辞は {@code zh_CN} のようなアンダースコア形式を
 * 使う一方、{@link Locale#forLanguageTag(String)} は BCP 47（{@code zh-CN}）しか
 * 受け付けず、アンダースコア付きでは言語コード空のロケールを返す。そのまま帳票へ
 * 渡すと対応言語判定で日本語へ落ちてしまうため、区切りをハイフンへ寄せてから解釈する。
 * 解釈できない値（言語コードが取れない）は空ロケールではなく fallback を返す。
 * {@code fr} のような対応外言語は従来どおりそのロケールを返し、対応言語への
 * 寄せは呼び出し側（帳票の正規化等）に任せる。
 */
public final class LocaleParam {

    private LocaleParam() {
    }

    /**
     * @param lang     {@code ?lang=} の値（{@code zh_CN} / {@code zh-CN} / {@code en} 等）
     * @param fallback lang が未指定・空・解釈不能なときに使うロケール
     */
    public static Locale parse(String lang, Locale fallback) {
        if (lang == null || lang.isBlank()) {
            return fallback;
        }
        Locale parsed = Locale.forLanguageTag(lang.trim().replace('_', '-'));
        return parsed.getLanguage().isEmpty() ? fallback : parsed;
    }
}
