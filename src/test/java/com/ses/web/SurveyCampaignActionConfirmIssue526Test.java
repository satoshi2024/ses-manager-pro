package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #526: サーベイの配信開始・締め切りは確認してから実行し、作成・配信・締め切りの成功時にトーストを出す。
 */
class SurveyCampaignActionConfirmIssue526Test {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    void 配信開始と締め切りは確認ダイアログを経てから送信し成功トーストを出す() throws Exception {
        String js = Files.readString(RESOURCES.resolve("static/js/modules/survey-management.js"), StandardCharsets.UTF_8);
        int start = js.indexOf("function runSurveyAction(");
        assertThat(start).isPositive();
        String body = js.substring(start, js.indexOf("\n}\n", start));
        assertThat(body.indexOf("Swal.fire(")).isPositive();
        assertThat(body.indexOf("result.isConfirmed")).isGreaterThan(body.indexOf("Swal.fire("));
        assertThat(body.indexOf("SES.api.post(")).isGreaterThan(body.indexOf("result.isConfirmed"));
        assertThat(body).contains("survey.confirm.activate.text", "survey.confirm.close.text",
                "survey.toast.activated", "survey.toast.closed");
        assertThat(js).contains("survey.toast.campaignCreated");
        for (String bundle : new String[]{"messages", "messages_en", "messages_ko", "messages_zh_CN"}) {
            String props = Files.readString(RESOURCES.resolve(bundle + ".properties"), StandardCharsets.UTF_8);
            assertThat(props).contains("survey.confirm.activate.text=", "survey.confirm.close.text=",
                    "survey.toast.campaignCreated=");
        }
    }
}
