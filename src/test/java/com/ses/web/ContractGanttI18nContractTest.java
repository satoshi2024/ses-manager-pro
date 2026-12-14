package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 契約ガントの多言語化契約（#449）。 */
class ContractGanttI18nContractTest {

    @Test
    void 左列見出しと除外件数と月軸言語が表示ロケールに追従する() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/contract-gantt.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("js.gantt.sidebarHeader", "js.gantt.missingStartDate", "SES.i18n.lang")
                .doesNotContain("language: 'ja'", ">要員 / 顧客<");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String props = Files.readString(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertThat(props).contains("js.gantt.sidebarHeader=", "js.gantt.missingStartDate=");
        }
    }
}
