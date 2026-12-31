package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #478: 入力エラーの表示と同期キュー滞留の回帰契約。 */
class Issue478AttendancePwaErrorTest {

    @Test
    void エラー本文だけを表示し即時送信の4xxはキューに残さない() throws Exception {
        String attendance = Files.readString(
                Path.of("src/main/resources/static/js/modules/attendance-my.js"), StandardCharsets.UTF_8);
        // 本文だけ出す目的は SES.errorText（Error.message・文字列をそのまま返す。#1673）で果たす。
        assertThat(attendance).contains(
                "SES.errorText(error, t('attendance.error', '勤怠の処理に失敗しました'))",
                "本文だけ出す（#478）");
        String queue = Files.readString(
                Path.of("src/main/resources/static/js/pwa-queue.js"), StandardCharsets.UTF_8);
        assertThat(queue).contains("sendRecord(record, { immediate: true })",
                "options && options.immediate && (response.status === 400 || response.status === 422)",
                "await removeClaimed(record.clientRequestId, ticket, claim);");
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            assertThat(Files.readString(Path.of("src/main/resources/" + file), StandardCharsets.UTF_8))
                    .contains("error.pwa.dateOutsideTargetMonth=");
        }
    }
}
