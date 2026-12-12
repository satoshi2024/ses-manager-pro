package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** #286: 更新カレンダーのステータスは契約一覧と同じ表示名（稼働中）にする。 */
class Issue286RenewalCalendarStatusLabelTest {
    @Test
    void detailStatusUsesEnumLabelMatchingContractList() throws Exception {
        String js = new ClassPathResource("static/js/modules/contract-renewal-calendar.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("SES.i18n.e('contractStatus', item.status)")
                .doesNotContain("$('#renewalDetailStatus').text(item.status");
        // enum 表示名と契約一覧の contract.status.* が全言語で一致すること
        Map<String, String> mapping = Map.of(
                "contract.status.preparing", "enum.contractStatus.draft",
                "contract.status.active", "enum.contractStatus.active",
                "contract.status.ended", "enum.contractStatus.completed",
                "contract.status.cancelled", "enum.contractStatus.cancelled");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            try (var in = new ClassPathResource(bundle).getInputStream()) {
                props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            mapping.forEach((listKey, enumKey) -> assertThat(props.getProperty(enumKey))
                    .as(bundle + " " + enumKey).isEqualTo(props.getProperty(listKey)));
        }
    }
}
