package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #600: 管理会計エクスポートで生JSONへ遷移しない回帰テスト。 */
class ManagementAccountingExportIssue600Test {

    @Test
    void 空の対象月はトーストで止めダウンロードは共通経路を使う() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/management-accounting.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("managementAccounting.monthRequired", "SES.api.download(")
                .doesNotContain("window.location.href = '/api/management-accounting/export");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(Files.readString(Path.of("src/main/resources").resolve(bundle),
                    StandardCharsets.UTF_8)).as(bundle)
                    .contains("managementAccounting.monthRequired=");
        }
    }
}
