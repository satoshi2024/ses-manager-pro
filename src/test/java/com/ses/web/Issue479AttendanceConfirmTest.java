package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #479: 勤怠の削除・提出は確認ダイアログを経る契約。 */
class Issue479AttendanceConfirmTest {

    @Test
    void 削除と提出は確認後に実行される() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/attendance-my.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("attendance.deleteConfirm", "attendance.submitConfirm",
                "Swal.fire", "showCancelButton: true", "if (!confirmed) return;");
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            assertThat(Files.readString(Path.of("src/main/resources/" + file), StandardCharsets.UTF_8))
                    .contains("attendance.deleteConfirm=", "attendance.submitConfirm=");
        }
    }
}
