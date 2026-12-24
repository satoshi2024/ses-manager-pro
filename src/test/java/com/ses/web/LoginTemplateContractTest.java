package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class LoginTemplateContractTest {

    private static final Path LOGIN_TEMPLATE = Path.of("src/main/resources/templates/login.html");

    @Test
    void パスワード欄のEnter送信はフォーム送信と同じ契約を持つ() throws Exception {
        String html = Files.readString(LOGIN_TEMPLATE, StandardCharsets.UTF_8);

        assertThat(html).contains("th:action=\"@{/login}\"", "method=\"post\"");
        assertThat(html).contains("th:name=\"${_csrf.parameterName}\"", "th:value=\"${_csrf.token}\"");
        assertThat(html).contains("form.addEventListener('keydown'", "form.requestSubmit()",
                "e.isComposing || isComposing", "dataset.submitting");
        assertThat(html).contains("submitButton.disabled = true", "処理中...");
    }

    /**
     * #1242: ログイン有効時間切れ（/login?error=timeout、/login?sessionExpired）は
     * パスワード誤り（/login?error）と同じ文を出さず、有効時間切れの文を出す。
     * 端末に未送信の下書きが残っている場合は件数だけ案内する（内容は読まない）。
     */
    @Test
    void 有効時間切れは認証失敗と区別して表示する() throws Exception {
        String html = Files.readString(LOGIN_TEMPLATE, StandardCharsets.UTF_8);

        // 認証失敗の文は error=timeout 以外のときだけ。
        assertThat(html).contains("param.error != null and param.error[0] != 'timeout'",
                "#{login.error}");
        // 有効時間切れの文は error=timeout と sessionExpired の両経路で出す。
        assertThat(html).contains("param.error[0] == 'timeout'", "param.sessionExpired != null",
                "#{login.expired}", "ログインの有効時間が切れました。もう一度ログインしてください");
        // 未送信下書きの案内: PWAキューのDB名・store名はpwa-queue.jsと一致させる。
        String queue = Files.readString(
                Path.of("src/main/resources/static/js/pwa-queue.js"), StandardCharsets.UTF_8);
        assertThat(queue).contains("const DB_NAME = 'ses-pwa-self-service'", "const STORE = 'queue'");
        assertThat(html).contains("id=\"login-timeout-drafts\"", "#{login.timeoutDrafts}",
                "'ses-pwa-self-service'", "objectStore('queue').count()",
                "indexedDB.databases()");
        // 件数だけを数え、下書きの内容（payload等）は読まない。空DBも作らない。
        assertThat(html).doesNotContain("getAll", "openCursor");
    }
}
