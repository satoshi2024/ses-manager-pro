package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #588: BPポータル空き要員バッジも表示名key経由で描画する。 */
@DisplayName("#588 BPポータル空き要員ステータスバッジ")
class Issue588BpPortalStatusBadgeTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("空き要員バッジはportalStatusLabel経由で生ステータスを出さない")
    void availabilityBadgeUsesLabel() throws Exception {
        String js = read("static/portal/js/portal.js");
        assertFalse(js.contains("escapeHtml(a.status)"), "生ステータスを描画しないこと");
        assertTrue(js.contains("'未確認': 'portal.status.unconfirmed'"));
        assertTrue(js.contains("'提案可能': 'portal.status.available'"));
        assertTrue(js.contains("'却下': 'portal.status.declined'"));
        assertTrue(js.contains("'要員化済': 'portal.status.promoted'"));
        String template = read("templates/portal/bp/index.html");
        for (String key : new String[]{"portal.status.unconfirmed", "portal.status.available",
                "portal.status.declined", "portal.status.promoted"}) {
            assertTrue(template.contains("'" + key + "':"), "BP画面がkeyを渡すこと: " + key);
            for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                    "messages_zh_CN.properties", "messages_ko.properties"}) {
                assertTrue(read(bundle).contains("\n" + key + "="), bundle + " にkeyがあること: " + key);
            }
        }
    }
}
