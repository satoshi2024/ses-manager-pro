package com.ses.i18n;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** #258: 担当割当の説明は1つだけとし、開発用語（半開区間・active_slot）を画面文言に出さない。 */
class ComplianceAssignmentWordingTest {

    @Test
    void 担当割当の説明に開発用語がなく重複表示もない() throws IOException {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(
                    Path.of("src/main/resources", bundle), StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            String note = props.getProperty("compliance.gate.assignment.note");
            assertThat(note).as(bundle).isNotBlank()
                    .doesNotContain("半開区間").doesNotContain("active_slot")
                    .doesNotContain("half-open").doesNotContain("반개구간").doesNotContain("半开区间");
        }
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/compliance-gate.js"), StandardCharsets.UTF_8);
        assertThat(js).doesNotContain("法令遵守責任者の割当て（同時有効枠は1名");
        String template = Files.readString(
                Path.of("src/main/resources/templates/compliance/gate.html"), StandardCharsets.UTF_8);
        assertThat(template).doesNotContain("半開区間").doesNotContain("終了日未満");
    }
}
