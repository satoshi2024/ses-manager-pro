package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #578: MFA初期設定完了後のボタン文言が表示言語で解決される契約。 */
class Issue578PortalMfaSetupCompleteI18nTest {

    @Test
    void setupCompleteButtonUsesLocalizedMessage() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertTrue(js.contains("portalMsg('portal.mfa.setupComplete'"), js);
        assertFalse(js.contains("$('#mfaSetupButton').text('設定完了')"), js);

        String login = Files.readString(Path.of("src/main/resources/templates/portal/login.html"));
        assertTrue(login.contains("'portal.mfa.setupComplete': [[#{portal.mfa.setupComplete}]]"), login);

        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String catalog = Files.readString(Path.of("src/main/resources", file));
            assertTrue(catalog.lines().anyMatch(line -> line.startsWith("portal.mfa.setupComplete=")
                    && line.length() > "portal.mfa.setupComplete=".length()), file);
        }
        String en = Files.readString(Path.of("src/main/resources/messages_en.properties"));
        assertTrue(en.contains("portal.mfa.setupComplete=Setup Complete"), en);
    }
}
