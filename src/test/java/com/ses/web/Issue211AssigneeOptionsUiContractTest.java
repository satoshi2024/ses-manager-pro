package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #211: 担当営業APIは OptionDto(id, name) を返すため画面も id/name を参照する。 */
class Issue211AssigneeOptionsUiContractTest {
    @Test
    void assigneeSelectsUseIdAndName() throws Exception {
        for (String js : new String[]{"static/js/modules/customer-detail.js",
                "static/js/modules/crm-leads.js", "static/js/modules/crm-opportunities.js"}) {
            String content = new ClassPathResource(js).getContentAsString(StandardCharsets.UTF_8);
            assertThat(content).as(js).contains("${u.id}").contains("u.name")
                    .doesNotContain("${u.value}").doesNotContain("u.label");
        }
    }
}
