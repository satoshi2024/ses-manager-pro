package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** AIチャットのレイアウト・タイプライター制御契約（#445）。 */
class AiChatLayoutContractTest {

    @Test
    void 設定パネル分だけ縮みタイプライター完了後に入力が戻る() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/ai/matching.html"),
                StandardCharsets.UTF_8);
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/ai.js"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("var(--ai-settings-h", "100dvh");
        assertThat(js).contains("--ai-settings-h", "preventScroll: true",
                "appendMessage('ai', res.data, true, restoreSendUi)");
        // ajax completeで即座に再有効化しない
        assertThat(js).doesNotContain("complete: function()");
    }

    @Test
    void AI回答の外部画像はsanitizeとCSPの二重で止める() throws Exception {
        // #1187 回答中の ![a](https://evil.example/p.png) が <img> のまま残ると
        // ブラウザが外部へ通信する。sanitizeで自動読込要素を除去し、CSPでも止める。
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/ai.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("FORBID_TAGS:", "'img'", "'video'", "'iframe'",
                "FORBID_ATTR:", "'style'", "'srcset'");
        assertThat(js).doesNotContain("DOMPurify.sanitize(html);");

        String security = Files.readString(
                Path.of("src/main/java/com/ses/config/SecurityConfig.java"),
                StandardCharsets.UTF_8);
        assertThat(security).contains("contentSecurityPolicy",
                "img-src 'self' data: blob:");
    }
}
