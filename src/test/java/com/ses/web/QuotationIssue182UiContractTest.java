package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #182 見積検索欄でEnter検索できることの回帰テスト。 */
class QuotationIssue182UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }


    @Test
    void 検索フォームのsubmitで検索が実行される() throws Exception {
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("document.getElementById('searchForm').addEventListener('submit'",
                "event.preventDefault();", "loadQuotations(1);");
        String html = read("templates/quotation/list.html");
        assertThat(html).contains("id=\"searchForm\"", "id=\"quotationKeyword\"");
    }

}
