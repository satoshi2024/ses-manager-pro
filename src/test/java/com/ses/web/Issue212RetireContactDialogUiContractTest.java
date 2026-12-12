package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #212: 退職扱いの確認見出しと成功トースト。 */
class Issue212RetireContactDialogUiContractTest {
    @Test
    void retireDialogTitleAndToast() throws Exception {
        String js = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        int start = js.indexOf("function retireContact");
        String retire = js.substring(start, js.indexOf("\n}", start));
        assertThat(retire).contains("customer.contacts.retireConfirmTitle")
                .contains("Toast.success")
                .doesNotContain("common.deleteConfirmTitle");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("customer.contacts.retireConfirmTitle=");
        }
    }
}
