package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 実績グリッドの「要員・案件」列がPC幅でも狭まって要員名が折り返されないことの回帰テスト（#179）。
 * 列に最小幅を与え、要員名は1行、案件名はその幅の中で折り返す。表は table-responsive 内のため
 * モバイルでは横スクロールで表示され、レイアウトは壊れない。
 */
class WorkRecordGridColumnWidthUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("要員・案件列に最小幅があり要員名は折り返されない")
    void engineerProjectColumn_hasMinWidthAndNowrapName() throws Exception {
        String html = Files.readString(
                RESOURCES.resolve("templates/work-record/list.html"), StandardCharsets.UTF_8);
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);

        assertThat(html).contains("min-width: 200px;\" th:text=\"#{workRecord.table.engineerProject}\"");
        assertThat(js).contains("<td class=\"px-4 py-3\" style=\"min-width: 200px;\">")
                .contains("fw-bold text-white text-nowrap")
                .contains("overflow-wrap: anywhere;");
    }
}
