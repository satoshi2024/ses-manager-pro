package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #521: 顧客担当者の電話番号欄は電話番号として入力させ、最大文字数をサーバーの上限に合わせる。 */
class Issue521ContactPhoneUiContractTest {
    @Test
    void 電話番号欄はtelで最大50文字() throws Exception {
        String detail = new ClassPathResource("templates/customer/detail.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("<input id=\"contact-phone\" type=\"tel\" maxlength=\"50\"");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("error.crm.contact.validation.phoneInvalid=");
        }
    }
}
