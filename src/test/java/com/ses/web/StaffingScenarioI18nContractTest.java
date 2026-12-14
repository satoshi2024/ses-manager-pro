package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** シナリオ比較画面の多言語化契約（#441）。 */
class StaffingScenarioI18nContractTest {

    @Test
    void ラベルと空状態と共有表記がメッセージキー経由になる() throws Exception {
        String html = Files.readString(Path.of(
                "src/main/resources/templates/analytics/staffing-scenario-compare.html"), StandardCharsets.UTF_8);
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/staffing-scenario.js"), StandardCharsets.UTF_8);
        assertThat(html).contains("staffing.scenario.primaryLabel", "staffing.scenario.secondaryLabel",
                "staffing.scenario.noCompare", "staffing.scenario.empty");
        assertThat(js).contains("staffing.scenario.noCompare", "staffing.scenario.shared")
                .doesNotContain("' (共有)'", "|| 'エラー'");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String props = Files.readString(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertThat(props).contains("staffing.scenario.primaryLabel=", "staffing.scenario.noCompare=",
                    "staffing.scenario.empty=");
        }
    }
}
