package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #484: 休暇種別の表示言語化と業務エラー文言の回帰契約。 */
class Issue484LeaveI18nTest {

    @Test
    void 一覧の休暇種別と件数はi18nで表示されsnapshot文言が無い() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/leave-my.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("leaveTypeLabel(row.leaveType)", "'有給': 'leave.type.paid'",
                "t('leave.count', [rows.length])");
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String messages = Files.readString(Path.of("src/main/resources/" + file), StandardCharsets.UTF_8);
            assertThat(messages).contains("leave.count=");
            String scopeLine = messages.lines()
                    .filter(line -> line.startsWith("error.attendance.scopeUnknown="))
                    .findFirst().orElseThrow();
            assertThat(scopeLine.toLowerCase()).doesNotContain("snapshot");
        }
    }
}
