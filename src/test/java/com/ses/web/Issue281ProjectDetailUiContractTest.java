package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #281: 案件詳細に顧客名（顧客詳細リンク）と要求スキルを表示する。 */
class Issue281ProjectDetailUiContractTest {
    @Test
    void detailShowsCustomerNameAndSkills() throws Exception {
        String js = new ClassPathResource("static/js/modules/project-detail.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("p.customerName").contains("p.skills")
                .doesNotContain("'#' + p.customerId");
        String html = new ClassPathResource("templates/project/detail.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"pd-skills\"").contains("project.table.required_skills")
                .doesNotContain(">顧客ID</label>");
    }
}
