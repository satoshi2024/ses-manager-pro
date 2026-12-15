package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #649 未確定の判定、#650 照合対象外の表示、#640/#643 日付maxのAsia/Tokyo基準。
 * 画面JSの契約を静的に固定する（サーバー検証は各serviceのテストが担う）。
 */
class Issue639650JsContractTest {

    @Test
    void 給与明細はfixedがtrueのときだけ確定と出す() throws Exception {
        String js = read("src/main/resources/static/js/modules/payroll.js");
        assertThat(js).contains("s.fixed !== true");
        assertThat(js).doesNotContain("s.fixed === false");
    }

    @Test
    void 照合対象外は差異0件でなく対象外として出す() throws Exception {
        String js = read("src/main/resources/static/js/modules/accounting-integration.js");
        assertThat(js).contains("data.reconciliationSkipped");
        assertThat(js).contains("reconcileSkippedMsg");
        String template = read("src/main/resources/templates/accounting/integration.html");
        assertThat(template).contains("accounting.status.reconciliationSkipped");
        assertThat(template).contains("accounting.msg.reconciliationSkipped");
        for (String bundle : java.util.List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read("src/main/resources/" + bundle);
            assertThat(messages).as(bundle).contains("accounting.status.reconciliationSkipped=");
            assertThat(messages).as(bundle).contains("accounting.msg.reconciliationSkipped=");
            assertThat(messages).as(bundle).contains("error.expense.learningPlanManaged=");
        }
    }

    @Test
    void 経費日と勤怠日の上限はAsiaTokyoの今日で決める() throws Exception {
        for (String file : java.util.List.of("my-expenses.js", "attendance-my.js")) {
            String js = read("src/main/resources/static/js/modules/" + file);
            assertThat(js).as(file).contains("timeZone: 'Asia/Tokyo'");
            assertThat(js).as(file).contains("Intl.DateTimeFormat");
        }
        assertThat(read("src/main/resources/static/js/modules/my-expenses.js"))
                .doesNotContain("today.getFullYear()");
        assertThat(read("src/main/resources/static/js/modules/attendance-my.js"))
                .doesNotContain("now.getFullYear()");
    }

    private String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
