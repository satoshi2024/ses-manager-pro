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
}
