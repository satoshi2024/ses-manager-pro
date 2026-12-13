package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #319: 通知タイトルがベル・通知履歴の両方でエスケープ付きで表示される。 */
class NotificationTitleDisplayTest {

    @Test
    void ベルと通知履歴がタイトルを表示する() throws Exception {
        String common = Files.readString(Path.of("src/main/resources/static/js/common.js"));
        String todo = Files.readString(Path.of("src/main/resources/static/js/modules/todo.js"));
        assertThat(common).contains("SES.escapeHtml(n.title)");
        assertThat(todo).contains("SES.escapeHtml(item.title)");
        // 通知履歴の列数は変えない（既存4列のままタイトルは本文列内）
        assertThat(todo).contains("colspan=\"4\"");
    }
}
