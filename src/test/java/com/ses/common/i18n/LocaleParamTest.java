package com.ses.common.i18n;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1443: {@code ?lang=zh_CN}（アンダースコア形式）が日本語へ落ちないこと。
 * {@link Locale#forLanguageTag(String)} は BCP 47 しか受け付けず、
 * アンダースコア付きでは言語コード空のロケールを返していた。
 */
class LocaleParamTest {

    @Test
    void underscoreFormIsParsedAsLocale() {
        assertThat(LocaleParam.parse("zh_CN", Locale.JAPANESE))
                .isEqualTo(Locale.SIMPLIFIED_CHINESE);
        assertThat(LocaleParam.parse("en_US", Locale.JAPANESE))
                .isEqualTo(Locale.US);
        assertThat(LocaleParam.parse("ja_JP", Locale.ENGLISH))
                .isEqualTo(Locale.JAPAN);
    }

    @Test
    void hyphenFormAndBareLanguageStillWork() {
        assertThat(LocaleParam.parse("zh-CN", Locale.JAPANESE))
                .isEqualTo(Locale.SIMPLIFIED_CHINESE);
        assertThat(LocaleParam.parse("zh", Locale.JAPANESE).getLanguage()).isEqualTo("zh");
        assertThat(LocaleParam.parse("ko", Locale.JAPANESE)).isEqualTo(Locale.KOREAN);
        assertThat(LocaleParam.parse(" en ", Locale.JAPANESE)).isEqualTo(Locale.ENGLISH);
    }

    @Test
    void blankOrUnparseableFallsBack() {
        assertThat(LocaleParam.parse(null, Locale.KOREAN)).isEqualTo(Locale.KOREAN);
        assertThat(LocaleParam.parse("", Locale.KOREAN)).isEqualTo(Locale.KOREAN);
        assertThat(LocaleParam.parse("  ", Locale.KOREAN)).isEqualTo(Locale.KOREAN);
        // 言語コードが取れない値は空ロケールではなく fallback
        assertThat(LocaleParam.parse("123", Locale.KOREAN)).isEqualTo(Locale.KOREAN);
        assertThat(LocaleParam.parse("_CN", Locale.KOREAN)).isEqualTo(Locale.KOREAN);
    }

    @Test
    void unsupportedLanguageIsPreservedForCallerNormalization() {
        // 対応外言語（fr等）を日本語へ寄せるのは帳票側の正規化の責務（#1252）
        assertThat(LocaleParam.parse("fr", Locale.JAPANESE).getLanguage()).isEqualTo("fr");
        assertThat(LocaleParam.parse("fr_FR", Locale.JAPANESE).getLanguage()).isEqualTo("fr");
    }
}
