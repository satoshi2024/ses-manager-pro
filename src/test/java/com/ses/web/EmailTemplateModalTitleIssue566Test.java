package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #566: メールテンプレートの作成・編集モーダルのタイトルを日本語固定にせず、言語切替に追従させる。
 */
class EmailTemplateModalTitleIssue566Test {

    @Test
    void モーダルタイトルはメッセージキーから表示する() throws IOException {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/email-template.js"), StandardCharsets.UTF_8);
        assertFalse(js.contains(".text('新規テンプレート作成')"), js);
        assertFalse(js.contains(".text('テンプレート編集')"), js);
        assertTrue(js.contains("SES.i18n.t('emailTemplate.modal.title.new'"));
        assertTrue(js.contains("SES.i18n.t('emailTemplate.modal.title.edit'"));
    }
}
