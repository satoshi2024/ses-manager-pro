package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #1558: 経験年数・希望単価の小数を parseInt で黙って切り捨てず、整数エラーで保存を止める。 */
class Issue1558EngineerIntegerInputUiContractTest {
    @Test
    void engineerSaveRejectsDecimalExperienceAndPrice() throws Exception {
        String js = new ClassPathResource("static/js/modules/engineer.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("readIntegerField('#eng-experienceYears', 'engineer.experience')")
                .contains("readIntegerField('#eng-expectedUnitPrice', 'engineer.expectedPrice')")
                .contains("Number.isInteger(value)")
                .doesNotContain("parseInt($('#eng-experienceYears')")
                .doesNotContain("parseInt($('#eng-expectedUnitPrice')");
        String detailJs = new ClassPathResource("static/js/modules/engineer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(detailJs).doesNotContain("parseInt($(this).find('.skill-exp-input')")
                .doesNotContain("parseInt($('#car-teamSize')");
        String list = new ClassPathResource("templates/engineer/list.html")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(list).contains("id=\"eng-experienceYears\"").contains("step=\"1\"");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("validation.integer=");
        }
    }
}
