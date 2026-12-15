package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T070の390px向けmarkup契約。実ブラウザ幅の確認はDemoで行う。 */
class AttendanceUiContractTest {

    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    @Test
    void 本人画面は狭幅で横スクロール可能な日次表と折返しフォームを持つ() throws IOException {
        String html = read("templates/attendance/my.html");
        assertTrue(html.contains("table-responsive"));
        assertTrue(html.contains("d-flex flex-wrap"));
        assertTrue(html.contains("attendance-my.js"));
    }

    @Test
    void 管理画面は権限フラグ付きのresponsive表を持つ() throws IOException {
        String html = read("templates/attendance/management.html");
        assertTrue(html.contains("table-responsive"));
        assertTrue(html.contains("attendanceRoleFlags"));
        assertTrue(html.contains("attendance-management.js"));

        int content = html.indexOf("layout:fragment=\"content\"");
        int flags = html.indexOf("id=\"attendanceRoleFlags\"");
        assertTrue(content >= 0 && flags > content, "権限フラグは content fragment 内");
        String between = html.substring(content, flags);
        int opens = between.split("<div", -1).length - 1;
        int closes = between.split("</div>", -1).length - 1;
        assertTrue(opens > closes,
                "Layout Dialect は fragment 外の要素を捨てるため、attendanceRoleFlags は content の内側に置く");

        String js = read("static/js/modules/attendance-management.js");
        // #207: 未実行の同期結果を「成功」と表示しない
        assertTrue(js.contains("attendance.sync.notRun"));
        assertTrue(js.contains("!result.startedAt && !result.finishedAt"));
        assertTrue(js.contains("attendance.sync.lastRun"));
        // #208: 英語・開発用語を業務向け表示にし、実働は見出し（分）に合わせて分を主表示にする
        assertFalse(js.contains("重複skip"));
        assertTrue(js.contains("attendance.sync.provider."));
        assertTrue(js.contains("attendance.minutesUnit")); // #608: 分単位も表示言語で出す
        assertFalse(html.contains(">read-only<"));
        // #209: 勤怠0件の月に空表示メッセージを出す
        assertTrue(js.contains("attendance.empty"));
        assertTrue(js.contains("months.length === 0"));
        assertFalse(js.contains("getElementById('attendanceRoleFlags').dataset"),
                "権限フラグ要素が無いときに dataset へ直アクセスしない");

        // #206: 承認・締め前に日次明細を確認できる（既存の days API をモーダルで表示）
        assertTrue(html.contains("id=\"attendanceDailyModal\""));
        assertTrue(html.contains("id=\"attendanceDailyBody\""));
        assertTrue(js.contains("data-attendance-detail"), "明細ボタンを各行に出す");
        assertTrue(js.contains("/days?month="), "日次明細APIを呼ぶ");
    }

    private String read(String relative) throws IOException {
        return Files.readString(RESOURCE_ROOT.resolve(relative));
    }
}
