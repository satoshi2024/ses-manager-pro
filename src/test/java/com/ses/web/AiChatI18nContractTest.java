package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** AIチャットの初期挨拶・エラー文言の多言語化契約（#444）。 */
class AiChatI18nContractTest {

    @Test
    void 挨拶とエラーがメッセージキー経由で4言語そろう() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/ai.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("ai.chat.welcome", "ai.chat.error", "ai.chat.networkError")
                .doesNotContain("サーバー通信エラーが発生しました。', false");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String props = Files.readString(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertThat(props).contains("ai.chat.welcome=", "ai.chat.error=", "ai.chat.networkError=");
        }
        String en = Files.readString(Path.of("src/main/resources/messages_en.properties"),
                StandardCharsets.UTF_8);
        assertThat(en).contains("ai.chat.networkError=A server communication error occurred.");
    }
}
