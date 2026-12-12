package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 1on1検索0件表示の契約（#277）。 */
class OneOnOneEmptyUiContractTest {

    private static String read(String path) throws IOException {
        try (InputStream in = OneOnOneEmptyUiContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void 検索0件でも件数表示を更新する() throws IOException {
        String js = read("static/js/modules/one-on-one-management.js");

        assertThat(js).contains("oneOnOne.noData")
                .doesNotContain("text-muted\">—</td></tr>'; return;");
        for (String bundle : new String[] {"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(read(bundle)).as(bundle).contains("oneOnOne.noData=");
        }
    }
}
