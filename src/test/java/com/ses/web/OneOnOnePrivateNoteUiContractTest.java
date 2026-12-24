package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 1on1機密メモ欄の契約（#276）。 */
class OneOnOnePrivateNoteUiContractTest {

    private static String read(String path) throws IOException {
        try (InputStream in = OneOnOnePrivateNoteUiContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void 案内文はplaceholderで空保存は送らない() throws IOException {
        String js = read("static/js/modules/one-on-one-management.js");

        assertThat(js).contains("placeholder=\"${SES.escapeHtml(SES.i18n.t('oneOnOne.privateNoteHint'")
                .contains("if (!note.trim())")
                .contains("oneOnOne.privateNoteEmpty");
        for (String bundle : new String[] {"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(read(bundle)).as(bundle).contains("oneOnOne.privateNoteEmpty=");
        }
    }

    @Test
    void 機密メモ欄は保存できる人にだけ出す() throws IOException {
        // #1151追加: マネージャー等に欄・ボタンを出すと、書いても権限エラーで文が残らない。
        String js = read("static/js/modules/one-on-one-management.js");
        assertThat(js).contains("if (!r.canEditPrivateNote)")
                .contains("rows.some(r => r.canEditPrivateNote)");
    }
}
