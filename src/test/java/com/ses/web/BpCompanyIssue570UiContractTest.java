package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #570: BP会社一覧のEnter検索と、存在しない詳細IDの案内表示。 */
class BpCompanyIssue570UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 検索フォーム送信で一覧検索が実行される() throws Exception {
        String list = read("templates/bp-company/list.html");
        assertThat(list).contains("onsubmit=\"searchBpCompanies(); return false;\"")
                .doesNotContain("onsubmit=\"return false;\"");
    }

    @Test
    void 詳細取得失敗時は読み込み中のまま止まらない() throws Exception {
        String detail = read("templates/bp-company/detail.html");
        String js = read("static/js/modules/bp-company.js");

        assertThat(detail).doesNotContain(">Loading...<");
        assertThat(js).contains("error: function () {", "showBpCompanyNotFound();",
                "bpCompany.detail.notFound");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains("bpCompany.detail.notFound=");
        }
    }
}
