package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** #400: 開示以外の請求の完了（CONFIRMED）を「交付記録済み」と表示しないこと。 */
class PrivacyDsarConfirmedLabelTest {

    @Test
    void 一覧と詳細は種別で状態文言を分け絞り込みも併記する() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/privacy-dsar.js"));
        assertThat(js).contains("status === 'CONFIRMED' && requestType && requestType !== 'ACCESS'");
        assertThat(js).contains("privacyDsar.status.CONFIRMED_MANUAL");
        assertThat(js).contains("statusLabel(item.status, item.requestType)");
        assertThat(js).contains("statusLabel(detail.status, detail.requestType)");

        String list = Files.readString(Path.of("src/main/resources/templates/privacy/dsar/list.html"));
        assertThat(list).contains("privacyDsar.status.CONFIRMED_FILTER");

        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            Properties properties = new Properties();
            try (var reader = new InputStreamReader(
                    Files.newInputStream(Path.of("src/main/resources", bundle)), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            assertThat(properties.getProperty("privacyDsar.status.CONFIRMED_MANUAL"))
                    .as(bundle).isNotBlank();
            assertThat(properties.getProperty("privacyDsar.status.CONFIRMED_FILTER"))
                    .as(bundle).isNotBlank();
            assertThat(properties.getProperty("privacyDsar.status.CONFIRMED_MANUAL"))
                    .as(bundle).isNotEqualTo(properties.getProperty("privacyDsar.status.CONFIRMED"));
        }
    }
}
