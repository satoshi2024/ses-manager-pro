package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #916: マイ経費モーダルの必須印「*」がスマホ幅でラベルの下の独立行に
 * 落ちない契約。印はラベルの中に入れる（小画面では .form-label が
 * display: block になるため、外の兄弟要素だと次の行へ落ちる）。
 * 同型（{@code </label>} の直後の必須印）が他テンプレートに無いことも守る。
 */
class Issue916RequiredMarkInLabelTest {

    private static final Pattern MARK_OUTSIDE_LABEL = Pattern.compile(
            "</label>\\s*<span[^>]*class=\"[^\"]*text-danger[^\"]*\"[^>]*>\\s*\\*");

    @Test
    void 必須印はラベルの中にある() throws IOException {
        String html = Files.readString(
                Path.of("src/main/resources/templates/my-expenses/index.html"), StandardCharsets.UTF_8);
        for (String key : new String[] {"my.expense.date", "my.expense.category", "my.expense.amount"}) {
            assertThat(html).contains(
                    "<th:block th:text=\"#{" + key + "}\">");
        }
        assertThat(html.split("<span class=\"text-danger\">\\*</span></label>", -1)).hasSize(4);

        // 横扫: 全テンプレートで必須印がラベルの外にある形が残っていないこと
        try (Stream<Path> templates = Files.walk(Path.of("src/main/resources/templates"))) {
            for (Path template : templates.filter(p -> p.toString().endsWith(".html")).toList()) {
                String content = Files.readString(template, StandardCharsets.UTF_8);
                assertThat(MARK_OUTSIDE_LABEL.matcher(content).find())
                        .as(template + " の必須印がラベルの外にある")
                        .isFalse();
            }
        }
    }
}
