package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #215: 発行済み一覧はボタン文言ではなくコードの種類名で表示する。 */
class Issue215SecurityPurposeLabelUiContractTest {
    @Test
    void issuedListUsesPurposeNameKeys() throws Exception {
        String js = new ClassPathResource("static/js/modules/user-security.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("user.security.purposeName.' + activation.purpose")
                .doesNotContain("user.security.purpose.' + activation.purpose");
        String html = new ClassPathResource("templates/user/list.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("#{user.security.purpose.INITIAL}");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String content = new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8);
            for (String purpose : new String[]{"INITIAL", "PASSWORD_RESET", "MFA_RESET", "BREAK_GLASS_RESET"}) {
                assertThat(content).as(bundle + " " + purpose)
                        .contains("user.security.purposeName." + purpose + "=");
            }
        }
    }
}
