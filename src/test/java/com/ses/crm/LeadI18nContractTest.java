package com.ses.crm;

import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #451: リード画面の文言が4言語に定義され、画面・JSに日本語ハードコードが残らないこと。 */
class LeadI18nContractTest {

    private static final List<String> KEYS = List.of(
            "crm.lead.contactName", "crm.lead.email", "crm.lead.phone", "crm.lead.unassigned",
            "crm.lead.duplicateWarning", "crm.lead.convert", "crm.lead.saved", "crm.lead.empty");

    @Test
    void keysExistInAllLocales() throws Exception {
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            Properties properties = new Properties();
            try (var reader = new InputStreamReader(
                    Files.newInputStream(Path.of("src/main/resources", file)), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : KEYS) {
                assertTrue(properties.getProperty(key) != null && !properties.getProperty(key).isBlank(),
                        file + " missing " + key);
            }
        }
    }

    @Test
    void templateAndJsUseMessageKeys() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/crm/leads.html"));
        assertTrue(html.contains("#{crm.lead.contactName}"));
        assertTrue(html.contains("#{crm.lead.status.new}"));
        assertTrue(html.contains("value=\"未対応\""));
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/crm-leads.js"));
        assertTrue(js.contains("SES.i18n.t('crm.lead.convert')"));
        assertFalse(js.contains("Toast.success('"));
        assertFalse(js.contains(">編集</button>"));
    }
}
