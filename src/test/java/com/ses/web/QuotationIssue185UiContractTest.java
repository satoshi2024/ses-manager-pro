package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #185 見積保存の事前チェック（項目特定）の回帰テスト。 */
class QuotationIssue185UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }


    @Test
    void 保存前にcheckValidityで項目を特定し負数を防ぐ() throws Exception {
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("form.checkValidity()", "showQuotationInvalidField(form)")
                .doesNotContain("reportValidity");
        String html = read("templates/quotation/list.html");
        assertThat(html).contains("name=\"unitPrice\" required min=\"0\"",
                "name=\"settlementHoursMin\"", "name=\"settlementHoursMax\"");
    }

}
