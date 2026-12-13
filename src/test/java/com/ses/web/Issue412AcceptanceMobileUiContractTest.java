package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #412: 月次検収の一覧テーブルは絞り込みカードの外に置く。 */
class Issue412AcceptanceMobileUiContractTest {

    @Test
    void 一覧テーブルとページネーションは検索フォームのカード外にある() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/acceptance/list.html"),
                StandardCharsets.UTF_8);
        int formEnd = html.indexOf("</form>");
        int table = html.indexOf("id=\"acceptanceTable\"");
        assertThat(formEnd).isPositive();
        assertThat(table).isGreaterThan(formEnd);
        // フォーム終了からテーブルの間に別カードの開始があること
        assertThat(html.substring(formEnd, table)).contains("<div class=\"card mt-3\">");
        assertThat(html.indexOf("card-footer")).isGreaterThan(table);
    }
}
