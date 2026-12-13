package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #314 BP会社詳細の取引再開ボタンの回帰テスト。 */
class BpCompanyResumeTradingIssue314UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 状態に応じて停止と再開のボタンを切り替える() throws Exception {
        String js = read("static/js/modules/bp-company.js");
        String detail = read("templates/bp-company/detail.html");

        assertThat(detail).contains("id=\"bpStatusToggleBtn\"")
                .doesNotContain("onclick=\"toggleBpStatus('SUSPENDED')\"");
        assertThat(js).contains("updateBpStatusButton(c.status)",
                "status === 'SUSPENDED' || status === 'INACTIVE'",
                "toggleBpStatus('ACTIVE')",
                "toggleBpStatus('SUSPENDED')",
                "bpCompany.btn.resume",
                "bpCompany.btn.suspend");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.btn.suspend=", "bpCompany.btn.resume=");
        }
        assertThat(read("messages.properties")).contains(
                "bpCompany.btn.suspend=取引停止に設定",
                "bpCompany.btn.resume=取引を再開");
    }
}
