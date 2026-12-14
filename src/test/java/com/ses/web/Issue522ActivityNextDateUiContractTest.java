package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #522: 活動記録の次回アクション日は活動日以降だけを選ばせ、保存前にも確かめる。 */
class Issue522ActivityNextDateUiContractTest {
    @Test
    void 次回アクション日は活動日以降に制限する() throws Exception {
        String js = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("$('#act-next-date').attr('min', $('#act-date').val() || null);")
                .contains("$(document).on('change input', '#act-date', syncActivityNextDateMin);");
        int start = js.indexOf("function saveActivity");
        String save = js.substring(start, js.indexOf("\n}", start));
        assertThat(save).contains("nextDate < $('#act-date').val()",
                "error.salesActivity.validation.nextActionBeforeActivity");
    }
}
