package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #476: マイ経費一覧の科目列を表示言語へ変換する契約。 */
class Issue476ExpenseCategoryI18nTest {

    @Test
    void 一覧の科目はi18nキーで表示される() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/my-expenses.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("categoryLabel(row.category)",
                "'交通費': 'my.expense.category.transport'",
                "'立替経費': 'my.expense.category.reimbursement'",
                "'研修費': 'my.expense.category.training'");
        for (String file : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String messages = Files.readString(Path.of("src/main/resources/" + file), StandardCharsets.UTF_8);
            assertThat(messages).contains("my.expense.category.training=");
        }
    }
}
