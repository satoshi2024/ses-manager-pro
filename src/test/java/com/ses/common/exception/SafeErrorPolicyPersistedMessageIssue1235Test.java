package com.ses.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1235 取込の失敗理由は key で保存し、表示時に利用者の言語で解決する。
 * 旧形式（日本語文言で保存済み）も表示時に変換する。
 */
class SafeErrorPolicyPersistedMessageIssue1235Test {

    private static ResourceBundleMessageSource source() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @Test
    void keyで保存した失敗理由は表示言語で解決される() {
        String stored = SafeErrorPolicy.persistedBusinessMessageKey(
                BusinessException.of(503, "error.http.503"));
        assertThat(stored).isEqualTo("error.http.503");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.JAPANESE))
                .isEqualTo("外部サービスを利用できません。");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.ENGLISH))
                .doesNotContain("外部サービス");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.KOREAN))
                .doesNotContain("外部サービス");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.SIMPLIFIED_CHINESE))
                .doesNotContain("外部サービス");
    }

    @Test
    void モデル名は差し込み値として残り表示言語で解決される() {
        String stored = SafeErrorPolicy.persistedBusinessMessageKey(
                BusinessException.of(503, "error.ai.modelUnavailable", "model-x-1"));
        assertThat(stored).startsWith("error.ai.modelUnavailable");
        String en = SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.ENGLISH);
        assertThat(en).contains("model-x-1").doesNotContain("AIモデル");
        String ja = SafeErrorPolicy.resolvePersistedMessage(stored, source(), Locale.JAPANESE);
        assertThat(ja).contains("model-x-1");
    }

    @Test
    void 旧形式の日本語文言も表示時に変換される() {
        assertThat(SafeErrorPolicy.resolvePersistedMessage(
                "AIによる解析に失敗しました。", source(), Locale.ENGLISH))
                .doesNotContain("解析に失敗");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(
                "外部サービスを利用できません。", source(), Locale.KOREAN))
                .doesNotContain("外部サービス");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(
                "AIモデル（model-y-2）が利用できません。モデル名の誤り、または提供終了の可能性があります。"
                        + "管理者は ai.model の設定をご確認ください。",
                source(), Locale.ENGLISH))
                .contains("model-y-2").doesNotContain("AIモデル");
    }

    @Test
    void 未知の保存文言とnullはそのまま返す() {
        assertThat(SafeErrorPolicy.resolvePersistedMessage("未知の文言", source(), Locale.ENGLISH))
                .isEqualTo("未知の文言");
        assertThat(SafeErrorPolicy.resolvePersistedMessage(null, source(), Locale.ENGLISH)).isNull();
    }

    @Test
    void keyを解決できない例外はstatus別のkeyに倒れる() {
        assertThat(SafeErrorPolicy.persistedBusinessMessageKey(
                BusinessException.of(500, "not.a.real.key")))
                .isEqualTo("error.http.500");
    }
}
