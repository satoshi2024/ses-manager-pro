package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #585: 受講登録済み（ENROLLED）が「状態不明」にならない契約（本人・管理の両画面）。 */
class Issue585EnrolledStateLabelTest {

    @Test
    void enrolledStateHasLabelInBothScreensAndAllLocales() throws Exception {
        for (String jsFile : List.of(
                "static/js/modules/my-certification-learning-skill-gap.js",
                "static/js/modules/certification-learning-skill-gap.js")) {
            String js = Files.readString(Path.of("src/main/resources", jsFile));
            assertTrue(js.contains("ENROLLED: 'certGap.enrollmentState.enrolled'"), jsFile);
        }
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String catalog = Files.readString(Path.of("src/main/resources", file));
            assertTrue(catalog.lines().anyMatch(line -> line.startsWith("certGap.enrollmentState.enrolled=")
                    && line.length() > "certGap.enrollmentState.enrolled=".length()), file);
        }
        assertTrue(Files.readString(Path.of("src/main/resources/messages_en.properties"))
                .contains("certGap.enrollmentState.enrolled=Enrolled"));
    }
}
