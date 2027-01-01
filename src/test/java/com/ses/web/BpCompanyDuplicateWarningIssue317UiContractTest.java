package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #317 BP会社重複警告の回帰テスト。 */
class BpCompanyDuplicateWarningIssue317UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 登録前に重複候補を確認して警告する() throws Exception {
        String js = read("static/js/modules/bp-company.js");

        assertThat(js).contains("checkBpDuplicateThenSave(data, editId)",
                "/api/bp-companies/duplicate-candidates",
                "bpCompany.duplicate.warning",
                "bpCompany.duplicate.confirm",
                "submitBpCompany(data, editId)");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.duplicate.title=",
                    "bpCompany.duplicate.warning=",
                    "bpCompany.duplicate.confirm=");
        }
    }

    @Test
    void キャンセル文言はi18nキーで表示する() throws Exception {
        String js = read("static/js/modules/bp-company.js");

        assertThat(js).doesNotContain("cancelButtonText: 'キャンセル'");
        // 重複の確認・取引状態の変更・削除（#1753）の3つの窓。
        assertThat(js.split("bpMessage\\('common\\.btn\\.cancel'").length - 1).isEqualTo(3);
    }
}
