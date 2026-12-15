package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #565: 休日の設定（/work-calendar）の一覧で、操作ボタンを1行に固定して1440px幅でも右端が見切れないこと、
 * 名称検索のプレースホルダを言語切替に追従させること。
 */
class WorkCalendarListIssue565Test {

    @Test
    void 操作ボタンは折り返し可能で検索欄のプレースホルダはキー化されている() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/work-calendar/list.html"), StandardCharsets.UTF_8);
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/work-calendar.js"), StandardCharsets.UTF_8);

        assertTrue(html.contains("th:placeholder=\"#{workCalendar.searchPlaceholder}\""), "検索欄のプレースホルダをキー化する");
        assertFalse(html.contains("style=\"min-width: 220px;\" th:text=\"#{workCalendar.name}\""), "名称列の最小幅を広く取りすぎない");
        assertFalse(js.contains("d-inline-flex flex-nowrap justify-content-end"), "操作ボタンを1行に固定しない");
        assertTrue(js.contains("<div class=\"d-flex flex-wrap justify-content-end align-items-center gap-1\">' + actions"),
                "操作ボタンは収まらない分を折り返す");
    }
}
