package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** PR #1785 レビュー A組（低3・低4・中5の表示側）の回帰テスト。 */
@DisplayName("PR #1785 レビュー A組 UI契約")
class Pr1785ReviewGroupAContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("提出者・代行提出者・日次代行入力者本人には勤怠の承認ボタンを出さない")
    void approveButtonHiddenForSubmitterAndProxy() throws Exception {
        String js = read("static/js/modules/attendance-management.js");
        assertThat(js).contains("flags.currentUserId", "row.submittedBy", "row.proxySubmittedBy",
                "row.proxyInputByCurrentUser === true",
                "if (!selfApproveForbidden) actions +=");
        // 差戻しボタンは従来どおり出す（隠すのは承認だけ）。
        assertThat(js).contains("'attendance.reject'");
        assertThat(read("templates/attendance/management.html"))
                .contains("th:data-current-user-id=\"${currentUserId}\"");
    }

    @Test
    @DisplayName("代行提出の確認文は専用文言で4言語に揃う")
    void proxySubmitConfirmHasDedicatedMessage() throws Exception {
        String js = read("static/js/modules/attendance-management.js");
        assertThat(js).contains("attendance.proxy.submitConfirm")
                .doesNotContain("submit: ['attendance.submitConfirm'");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            assertThat(read(bundle)).as(bundle).contains("attendance.proxy.submitConfirm=");
        }
        // 本人向けの提出確認文は本人画面用に残す。
        assertThat(read("messages.properties")).contains("attendance.submitConfirm=");
    }

    @Test
    @DisplayName("代行提出バッジは提出が有効な状態だけに出す")
    void proxyBadgeOnlyWhileSubmitted() throws Exception {
        assertThat(read("static/js/modules/attendance-management.js"))
                .contains("['提出済', '承認済', '締め済'].includes(row.status)");
    }
}
