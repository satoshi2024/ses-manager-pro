package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 1on1管理画面の契約（実ブラウザでの表示確認ではない）。 */
class OneOnOneUiContractTest {

    private static String read(String path) throws IOException {
        try (InputStream in = OneOnOneUiContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void 詳細を開くとモーダルを表示する() throws IOException {
        String js = read("static/js/modules/one-on-one-management.js");
        String html = read("templates/one-on-ones/index.html");

        assertThat(html).contains("id=\"detailModal\"");
        assertThat(js).contains("bootstrap.Modal.getOrCreateInstance(document.getElementById('detailModal')).show()");
    }
}
