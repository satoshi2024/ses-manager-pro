package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #415: 月次検収の絞り込みラベルとEnter検索。 */
class Issue415AcceptanceFilterUiContractTest {

    @Test
    void 各絞り込みに可視ラベルがありEnterで検索する() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/acceptance/list.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("for=\"acceptanceWorkMonth\"", "for=\"acceptanceStatusFilter\"",
                "for=\"acceptanceCustomerFilter\"", "for=\"acceptanceEngineerFilter\"",
                "type=\"submit\" id=\"btnSearchAcceptance\"");
        assertThat(html).doesNotContain("onsubmit=\"event.preventDefault();\"");

        String js = Files.readString(Path.of("src/main/resources/static/js/modules/acceptance.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("getElementById('searchForm').addEventListener('submit'");
    }
}
