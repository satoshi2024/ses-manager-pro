package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #592: 取下げボタンは折り返さず、残数は言語別formatで表示する。 */
@DisplayName("#592 休暇申請モバイル・残数表記")
class Issue592LeaveMobileBalanceTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("操作ボタンと操作列にtext-nowrapがある")
    void actionButtonsDoNotWrap() throws Exception {
        String js = read("static/js/modules/leave-my.js");
        assertTrue(js.contains("btn-outline-secondary text-nowrap\" data-action=\"withdraw\""));
        assertTrue(js.contains("<td class=\"text-nowrap\">${actions.join(' ')}</td>"));
    }

    @Test
    @DisplayName("残数はleave.balance.format経由で英語は空白・半角括弧になる")
    void balanceUsesLocalizedFormat() throws Exception {
        for (String file : new String[]{"static/js/modules/leave-my.js",
                "static/js/modules/leave-management.js"}) {
            String js = read(file);
            assertTrue(js.contains("t('leave.balance.format', [days, (mins / 60).toFixed(1)]"), file);
            assertFalse(js.contains("${t('common.unit.days', '日')}（"), file);
        }
        Properties en = new Properties();
        en.load(new StringReader(read("messages_en.properties")));
        assertEquals("{0} Days ({1}h)", en.getProperty("leave.balance.format"));
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            assertTrue(read(bundle).contains("\nleave.balance.format="), bundle);
        }
    }
}
