package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #581: 領収書ボタン・ステータスが縦1文字折り返しにならない契約。
 * スマホ幅は #942 でカード化され横スクロール自体が不要になったが、
 * ボタン・バッジの nowrap と表の最小幅（広い幅用）はそのまま維持する。
 */
class Issue581MyExpensesMobileLayoutTest {

    @Test
    void receiptButtonsAndStatusDoNotWrapPerCharacter() throws Exception {
        String css = Files.readString(Path.of("src/main/resources/static/css/common.css"));
        assertTrue(css.contains(".table-responsive .btn {\n        padding: 0.3rem 0.6rem;\n"
                + "        font-size: 0.78rem;\n        white-space: nowrap;"), css);
        assertTrue(css.contains(".table-responsive .badge {\n        white-space: nowrap;"), css);

        String html = Files.readString(Path.of("src/main/resources/templates/my-expenses/index.html"));
        assertTrue(html.contains(".my-expenses-table { min-width: 720px; }"), html);
        assertTrue(html.contains("align-middle my-expenses-table"), html);
        // 列数（見出し7列）は変えない。
        assertTrue(html.contains("id=\"expense-table-body\""), html);
    }
}
