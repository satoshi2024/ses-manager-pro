package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #597: 月次締め明細の状態を表示名で出す回帰テスト。 */
class MonthlyClosingStatusIssue597Test {

    @Test
    void 未確定実績と未検収の状態は表示名キーで翻訳する() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/monthly-closing.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("workRecordStatusLabel(r.status)", "acceptanceStatusLabel(r.status)",
                "'workRecord.status.' + status", "'acceptance.status.' + status")
                .doesNotContain("[r.contractId, r.status,", "r.workMonth, r.status,");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = Files.readString(Path.of("src/main/resources").resolve(bundle),
                    StandardCharsets.UTF_8);
            assertThat(messages).as(bundle).contains(
                    "workRecord.status.入力中=", "workRecord.status.提出済=", "workRecord.status.差戻し=",
                    "acceptance.status.未提出=", "acceptance.status.提出済=", "acceptance.status.差戻し=");
        }
        String en = Files.readString(Path.of("src/main/resources/messages_en.properties"),
                StandardCharsets.UTF_8);
        assertThat(en).contains("workRecord.status.入力中=In progress",
                "acceptance.status.未提出=Unsubmitted");
    }
}
