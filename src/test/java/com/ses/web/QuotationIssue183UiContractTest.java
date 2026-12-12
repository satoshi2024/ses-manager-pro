package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #183 見積モーダル見出しが新規/編集/閲覧で切り替わることの回帰テスト。 */
class QuotationIssue183UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }


    @Test
    void モーダル見出しは新規編集閲覧で切り替わる() throws Exception {
        String html = read("templates/quotation/list.html");
        assertThat(html).contains("id=\"quotationModalTitle\"");
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("getElementById('quotationModalTitle')",
                "quotation.modal.edit", "quotation.modal.view", "quotation.btn.new");
    }

}
