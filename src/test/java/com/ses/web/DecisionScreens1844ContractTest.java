package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #1844: 確認コードの前に内容を見せる。勤怠の入力途中の値は再読み込みで残さない。 */
class DecisionScreens1844ContractTest {

    private static String js(String name) throws Exception {
        return Files.readString(Path.of("src/main/resources/static/js/modules/" + name));
    }

    @Test
    void 利用者の新規登録は内容の確認の後に確認コードへ進む() throws Exception {
        String user = js("user.js");
        assertThat(user).contains("(id ? Promise.resolve(true) : confirmNewUser(data))",
                "return confirmed ? submitUser(");
        String confirm = user.substring(user.indexOf("function confirmNewUser"), user.indexOf("function submitUser"));
        assertThat(confirm).contains("data.username", "data.email", "user.confirm.passwordSet", "SES.escapeHtml(row[1]");
        // パスワードの値は画面に出さない
        assertThat(confirm).doesNotContain("escapeHtml(data.password");
    }

    @Test
    void 決算の確定は法人と期を示してから進む() throws Exception {
        String yearEnd = js("gl-year-end.js");
        String finalize = yearEnd.substring(yearEnd.indexOf("$('#btnFinalizeYe').on('click'"));
        assertThat(finalize.indexOf("#glLegalEntitySelect option:selected")).isPositive()
                .isLessThan(finalize.indexOf("GL.api("));
        assertThat(finalize.indexOf("GL.periodLabel(period)")).isPositive().isLessThan(finalize.indexOf("GL.api("));
    }

    @Test
    void 勤怠の入力途中の値は端末に残さない() throws Exception {
        String attendance = js("attendance-my.js");
        assertThat(attendance).doesNotContain("localStorage", "sessionStorage");
        assertThat(Files.readString(Path.of("src/main/resources/templates/attendance/my.html")))
                .contains("<form id=\"attendanceDayForm\" autocomplete=\"off\"");
    }
}
