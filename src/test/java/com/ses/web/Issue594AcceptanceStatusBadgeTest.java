package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #594: 月次検収一覧の状態バッジも表示名key経由で描画する。 */
@DisplayName("#594 月次検収ステータスバッジ")
class Issue594AcceptanceStatusBadgeTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("バッジはacceptanceStatusLabel経由で生ステータスを出さない")
    void badgeUsesLabel() throws Exception {
        String js = read("static/js/modules/acceptance.js");
        assertTrue(js.contains("SES.escapeHtml(acceptanceStatusLabel(status))"));
        assertFalse(js.contains("SES.escapeHtml(status || '')"));
        for (String status : new String[]{"未提出", "提出済", "検収済", "差戻し"}) {
            String key = "acceptance.status." + status;
            assertTrue(js.contains("'" + status + "': '" + key + "'"), key);
            for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                    "messages_zh_CN.properties", "messages_ko.properties"}) {
                assertTrue(read(bundle).contains("\n" + key + "="), bundle + ": " + key);
            }
        }
    }
}
