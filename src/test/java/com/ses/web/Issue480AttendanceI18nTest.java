package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #480: 雇用勤怠の状態・勤務区分を表示言語で出す契約。 */
class Issue480AttendanceI18nTest {

    @Test
    void 状態と勤務区分はi18nキーで表示される() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/attendance-my.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("statusLabel(row.status)", "workTypeLabel(day.workType)",
                "'提出済': 'attendance.status.submitted'", "'通常': 'attendance.workType.normal'");
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            assertThat(Files.readString(Path.of("src/main/resources/" + file), StandardCharsets.UTF_8))
                    .contains("attendance.status.submitted=", "attendance.status.input=",
                            "attendance.status.returned=", "attendance.status.approved=",
                            "attendance.status.closed=");
        }
    }
}
