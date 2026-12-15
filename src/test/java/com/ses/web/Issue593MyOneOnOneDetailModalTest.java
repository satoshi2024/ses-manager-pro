package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #593: 詳細モーダルがlayout:fragment="content"の内側にあり描画から欠落しない。 */
@DisplayName("#593 マイ1on1詳細モーダル")
class Issue593MyOneOnOneDetailModalTest {

    @Test
    @DisplayName("oneOnOneDetailModalはcontent fragment内・page-jsより前にある")
    void detailModalInsideContentFragment() throws Exception {
        String html = Files.readString(
                Path.of("src/main/resources/templates/my-one-on-ones/index.html"),
                StandardCharsets.UTF_8);
        int content = html.indexOf("layout:fragment=\"content\"");
        int detail = html.indexOf("id=\"oneOnOneDetailModal\"");
        int detailBody = html.indexOf("id=\"oneonone-detail-body\"");
        int pageJs = html.indexOf("layout:fragment=\"page-js\"");
        assertTrue(content >= 0 && detail > content, "詳細モーダルがcontent内にあること");
        assertTrue(detailBody > detail && pageJs > detailBody, "詳細本文もcontent内にあること");
        // content開始タグ自体はsubstring外のため、閉じが1つ多い形で釣り合うこと。
        String fragment = html.substring(content, pageJs);
        long opens = fragment.lines().filter(line -> line.contains("<div")).count();
        long closes = fragment.lines().filter(line -> line.contains("</div>")).count();
        assertTrue(opens + 1 == closes, "content fragment内のdiv開閉が一致すること: " + opens + "/" + closes);
    }
}
