package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #605: ジョブ取消の確認ダイアログ回帰テスト。 */
class AccountingJobCancelIssue605Test {

    @Test
    void 取消APIより前に確認ダイアログを出す() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/accounting-integration.js"), StandardCharsets.UTF_8);
        String handler = js.substring(js.indexOf("$('.btn-job-cancel')"));
        assertThat(handler.indexOf("Swal.fire")).isLessThan(handler.indexOf("/cancel?reason="));
        assertThat(handler).contains("t('cancelJobConfirmTitle')", "t('cancelJobConfirmText')",
                "showCancelButton: true", "if (!result.isConfirmed) return;",
                "confirmButtonText: t('btnCancel')", "cancelButtonText: t('btnCancelLabel')");
        String html = Files.readString(Path.of(
                "src/main/resources/templates/accounting/integration.html"), StandardCharsets.UTF_8);
        assertThat(html).contains("#{accounting.msg.cancelJobConfirmTitle}",
                "#{accounting.msg.cancelJobConfirmText}");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(Files.readString(Path.of("src/main/resources").resolve(bundle),
                    StandardCharsets.UTF_8)).as(bundle).contains(
                    "accounting.msg.cancelJobConfirmTitle=", "accounting.msg.cancelJobConfirmText=");
        }
    }
}
