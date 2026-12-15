package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #599: テンプレートモーダル再表示時に未保存入力を残さない回帰テスト。 */
class ContractTemplateModalIssue599Test {

    @Test
    void 開き直しとキャンセルで新規フォームを初期化する() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/contract-document.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("function resetCreateTemplateForm()",
                "$('#newTplName').val('')", "$('#newTplType').val('')", "$('#newTplHtml').val('')",
                "$('#createTemplateFormArea').hide()");
        String open = js.substring(js.indexOf("function openTemplateModal()"),
                js.indexOf("function showCreateTemplateForm()"));
        assertThat(open.indexOf("resetCreateTemplateForm()"))
                .isLessThan(open.indexOf(".show()"));
        String hide = js.substring(js.indexOf("function hideCreateTemplateForm()"),
                js.indexOf("function createTemplate()"));
        assertThat(hide).contains("resetCreateTemplateForm()");
    }
}
