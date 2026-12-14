package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #598: 締め・締め解除申請の確認、解除成功トースト、0件表示の回帰テスト。 */
class MonthlyClosingConfirmIssue598Test {

    @Test
    void 申請前に確認し解除成功でもトーストを出し0件を案内する() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/monthly-closing.js"), StandardCharsets.UTF_8);
        // 確認ダイアログが各POSTより前にあり、キャンセル時は送信しない
        assertThat(js.indexOf("closing.confirm.title"))
                .isLessThan(js.indexOf("fetch('/api/monthly-closing/confirm'"));
        assertThat(js.indexOf("closing.reopen.title"))
                .isLessThan(js.indexOf("fetch('/api/monthly-closing/reopen'"));
        assertThat(js).contains("if (!result.isConfirmed) return;",
                "confirmButtonText: SES.i18n.t('closing.btn.confirmRequest')",
                "confirmButtonText: SES.i18n.t('closing.btn.reopenRequest')",
                "cancelButtonText: SES.i18n.t('common.btn.cancel')",
                "closing.detail.empty");
        // 締め・解除の両成功分岐で同じ受付トーストを出す
        assertThat(js.split("approval\\.requestSubmitted", -1)).hasSize(3);
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = Files.readString(Path.of("src/main/resources").resolve(bundle),
                    StandardCharsets.UTF_8);
            assertThat(messages).as(bundle).contains("closing.confirm.title=", "closing.confirm.text=",
                    "closing.reopen.title=", "closing.reopen.text=", "closing.detail.empty=");
        }
    }
}
