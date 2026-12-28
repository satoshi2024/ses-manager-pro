package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #1556: 担当者の編集保存で現在の状態を送り、退職扱いを「有効」に戻さない。 */
class Issue1556ContactStatusUiContractTest {
    @Test
    void saveContactSendsCurrentStatusOnEdit() throws Exception {
        String js = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        int start = js.indexOf("function saveContact()");
        String save = js.substring(start, js.indexOf("\nfunction retireContact", start));
        assertThat(save).contains("status: currentContact ? currentContact.status : '有効'")
                .doesNotContain("status: '有効',");
    }
}
