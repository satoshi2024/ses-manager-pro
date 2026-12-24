package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1111（作業報告書の確定を解く操作が画面に無い）の回帰テスト。
 * 管理者だけが、理由必須の確認ダイアログを経て月次・1件の確定解除を実行できること。
 */
class WorkRecordReopenUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("月次確定解除ボタンは管理者にだけ出て、表示中の月を対象にする")
    void reopenMonthButton_adminOnlyAndDisplayedMonth() throws Exception {
        String html = Files.readString(
                RESOURCES.resolve("templates/work-record/list.html"), StandardCharsets.UTF_8);
        assertThat(html).contains("onclick=\"reopenMonth()\"")
                .contains("#{workRecord.btn.reopenMonth}")
                .contains("id=\"work-record-reopen-permission\"")
                .contains("sec:authorize=\"hasRole('管理者')\"");

        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);
        String reopen = js.substring(js.indexOf("function reopenMonth()"),
                js.indexOf("const dailyCache"));
        // 対象月欄だけ変えた状態で見えていない月を解除しない（#619と同じ正本）。
        assertThat(reopen).contains("const month = workRecordDisplayedMonth;")
                .doesNotContain("$('#workMonth').val()");
        assertThat(js).contains("'/api/work-records/reopen?month=' + encodeURIComponent(month)");
    }

    @Test
    @DisplayName("確定行には管理者だけに1件解除ボタンが出る")
    void reopenOneButton_adminOnlyOnConfirmedRows() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);
        assertThat(js).contains(
                        "item.status === '確定' && document.getElementById('work-record-reopen-permission')")
                .contains("onclick=\"reopenWorkRecord(this)\"")
                .contains("workRecord.btn.reopenOne")
                .contains("{ workRecordId: workRecordId, reason: reason }");
    }

    @Test
    @DisplayName("解除は理由必須の確認ダイアログを経る（空理由では実行しない）")
    void reopen_requiresReasonInConfirmDialog() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);
        String prompt = js.substring(js.indexOf("function promptWorkRecordReopenReason"),
                js.indexOf("function postWorkRecordReopen"));
        assertThat(prompt).contains("input: 'textarea'")
                .contains("maxlength: 200")
                .contains("error.workRecord.reopenReasonRequired")
                .contains("workRecord.reopen.reasonLabel");
        // 理由はURLではなく本文で送る（アクセスログ等に残さない）。
        assertThat(js).contains("body: JSON.stringify(body)");
    }

    @Test
    @DisplayName("解除の文言キーは4言語すべてにある")
    void reopenMessageKeys_existInAllBundles() throws Exception {
        String[] keys = {
                "workRecord.btn.reopenMonth", "workRecord.btn.reopenOne",
                "workRecord.reopen.title", "workRecord.reopen.text",
                "workRecord.reopenOne.title", "workRecord.reopenOne.text",
                "workRecord.reopen.reasonLabel", "workRecord.toast.reopened",
                "error.workRecord.reopenReasonRequired",
                "error.workRecord.reopenReasonTooLong",
                "error.workRecord.reopenNotConfirmed"};
        for (String name : new String[]{
                "messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String props = Files.readString(RESOURCES.resolve(name), StandardCharsets.UTF_8);
            for (String key : keys) {
                assertThat(props).as(name + " " + key).contains(key + "=");
            }
        }
    }
}
