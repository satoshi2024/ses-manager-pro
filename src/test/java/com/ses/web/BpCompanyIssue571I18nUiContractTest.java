package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** #571: BP会社一覧・詳細の見出し・検索欄・タブ・銀行口座・モーダルの多言語化。 */
class BpCompanyIssue571I18nUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void テンプレートの表示文言はthText経由で出す() throws Exception {
        for (String template : List.of("templates/bp-company/list.html", "templates/bp-company/detail.html")) {
            String html = read(template);
            // th:text / th:placeholder の無い行に日本語表示文言が残っていないこと
            for (String line : html.split("\n")) {
                if (line.contains("th:text") || line.contains("th:placeholder")
                        || line.strip().startsWith("<!--")) {
                    continue;
                }
                assertThat(Pattern.compile(">[^<]*[\\u3040-\\u30ff\\u4e00-\\u9fff]").matcher(line).find())
                        .as(template + ": " + line.strip()).isFalse();
            }
        }
        assertThat(read("templates/bp-company/list.html")).contains(
                "#{bpCompany.title}", "#{bpCompany.search.keyword}", "#{bpCompany.btn.new}");
        assertThat(read("templates/bp-company/detail.html")).contains(
                "#{bpCompany.tab.bank}", "#{bpCompany.bank.title}", "#{bpCompany.compliance.title}");
    }

    @Test
    void JSの表示文言はi18n経由でキーは4言語にある() throws Exception {
        String js = read("static/js/modules/bp-company.js");
        assertThat(js).contains("bpCompany.pagination.info", "bpCompany.bank.addTitle",
                        "bpCompany.terms.feeBearerPayee", "bpCompany.statusUpdate.confirm")
                .doesNotContain("title: '口座情報の追加'", "confirmButtonText: '登録'",
                        "<span class=\"badge bg-success\">${b.approvalStatus}</span>");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.title=", "bpCompany.search.keyword=", "bpCompany.tab.bank=",
                    "bpCompany.bank.col.approval=", "bpCompany.terms.feeBearerPayee=",
                    "bpCompany.complianceOption.FREELANCE_ACT=", "bpCompany.pagination.info=");
        }
        assertThat(read("messages_en.properties")).contains(
                "bpCompany.title=BP Company Management",
                "bpCompany.search.keyword=Keyword search",
                "bpCompany.tab.bank=Bank accounts");
    }
}
