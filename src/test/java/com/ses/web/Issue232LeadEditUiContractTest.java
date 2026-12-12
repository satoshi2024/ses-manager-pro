package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #232: リード編集は id/version を引き継いで更新（PUT）し、重複確認を出さない。 */
class Issue232LeadEditUiContractTest {
    @Test
    void editLeadCarriesIdAndVersion() throws Exception {
        String js = new ClassPathResource("static/js/modules/crm-leads.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("$('#lead-id').val(lead ? lead.id : '')")
                .contains("$('#lead-version').val(lead && lead.version != null ? lead.version : '')")
                .contains("crm.lead.modal.edit")
                .contains("if (id) { save(); return; }")
                .contains("lead.status === '破棄'");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("crm.lead.modal.create=").contains("crm.lead.modal.edit=");
        }
    }
}
