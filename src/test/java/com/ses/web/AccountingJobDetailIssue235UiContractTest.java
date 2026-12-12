package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #235 連携ジョブ詳細の基本情報・エラー表示の回帰テスト。 */
class AccountingJobDetailIssue235UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void ジョブ詳細の書き込み先IDがモーダルの要素IDと一致する() throws Exception {
        String js = read("static/js/modules/accounting-integration.js");
        String html = read("templates/accounting/integration.html");

        // 要素IDが食い違うと、組み立てた基本情報・エラーコード・エラー内容がどこにも描画されない。
        assertThat(html).contains("id=\"jobDetailInfo\"");
        assertThat(js).contains("$('#jobDetailInfo').html(html)")
                .doesNotContain("jobDetailContent");
        // 基本情報とエラーが描画対象のHTMLに含まれていること。
        assertThat(js).contains("j.errorCode", "localizeJobMessage(j.errorMessageSafe)",
                "jobStatusLabel(j.status)", "jobTypeLabel(j.jobType)", "j.attemptCount");
    }
}
