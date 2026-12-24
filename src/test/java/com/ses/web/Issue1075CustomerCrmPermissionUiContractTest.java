package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1075: CRM権限の無い利用者（HR等）が顧客詳細を開いても共通のエラートーストを出さず、
 * 担当者・商機の欄の中に表示しない理由を出す。権限判定はロール名の直書きにしない。
 */
class Issue1075CustomerCrmPermissionUiContractTest {

    @Test
    void timelineの403はトーストにせず欄の中に出す() throws Exception {
        String detail = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        int start = detail.indexOf("function loadCrmContext()");
        assertThat(start).isGreaterThanOrEqualTo(0);
        String load = detail.substring(start, detail.indexOf("\nfunction renderContacts", start));
        assertThat(load).contains("sesErrorHandledByScreen: true")
                .contains("xhr.status === 403")
                .contains("renderCrmNoPermission()")
                .contains("customer.crm.noPermission")
                .contains("crm-write-controls")
                .doesNotContain("'HR'");
    }

    @Test
    void 担当者の操作欄は権限が無い時に隠せる() throws Exception {
        String html = new ClassPathResource("templates/customer/detail.html")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("class=\"crm-write-controls\"")
                .contains("id=\"customer-contact-table\"")
                .contains("id=\"customer-opportunity-list\"");
    }
}
