package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #911: スマホ幅でハンバーガー（23×35）と左ナビの閉じるボタン（18×26）が
 * 押せる大きさに足りない問題の守衛。
 *
 * <p>アイコンの見た目（クラス・フォントサイズ）は変えず、共通CSSで
 * 押せる所だけ 44×44px 以上に広げる。ヘッダー高さ（64px）を超えないこと、
 * 閉じるボタンを広げた分だけ見出し行の右余白を詰めてブランド名が
 * 折り返さないことも固定する。
 */
@DisplayName("#911 ハンバーガー・閉じるボタンのタップ領域")
class Issue911SidebarToggleTapTargetTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** 指定セレクタのルール本文（最初の一致）を取り出す。 */
    private static String ruleBody(String css, String selectorRegex) {
        Matcher matcher = Pattern.compile(selectorRegex + "\\s*\\{([^}]*)\\}").matcher(css);
        assertThat(matcher.find()).as(selectorRegex).isTrue();
        return matcher.group(1);
    }

    private static int pxValue(String body, String property) {
        Matcher matcher = Pattern.compile(Pattern.quote(property) + ":\\s*(\\d+)px").matcher(body);
        assertThat(matcher.find()).as(property).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    @Test
    @DisplayName("両ボタンとも押せる所が44px以上で、アイコンは中央に置かれる")
    void toggleAndCloseButtonsAreAtLeast44px() throws IOException {
        String css = read("static/css/common.css");
        String body = ruleBody(css, "#sidebar-toggle-btn,\\s*#sidebar-close-btn");

        assertThat(pxValue(body, "min-width")).isGreaterThanOrEqualTo(44);
        assertThat(pxValue(body, "min-height")).isGreaterThanOrEqualTo(44);
        // アイコン自体の大きさは変えず、広げた枠の中央に置く
        assertThat(body).contains("display: inline-flex", "align-items: center",
                "justify-content: center");
        // ヘッダー高さ64pxの内側に収まり、ヘッダーが高くならない
        assertThat(pxValue(body, "min-height")).isLessThanOrEqualTo(64);
    }

    @Test
    @DisplayName("閉じるボタンを広げてもブランド名が折り返さない")
    void sidebarBrandDoesNotWrap() throws IOException {
        String css = read("static/css/common.css");

        // px-4（24px）の右余白を詰めて、44px化した分を吸収する
        assertThat(ruleBody(css, "\\.sidebar \\.sidebar-brand"))
                .contains("padding-right: 0.75rem !important");
        assertThat(ruleBody(css, "\\.sidebar \\.sidebar-brand \\.brand-text"))
                .contains("white-space: nowrap", "text-overflow: ellipsis");
    }

    @Test
    @DisplayName("ボタンの見た目（アイコン・表示条件）は従来どおり")
    void buttonMarkupIsUnchanged() throws IOException {
        String header = read("templates/layout/header.html");
        String sidebar = read("templates/layout/sidebar.html");

        assertThat(header).contains("id=\"sidebar-toggle-btn\"", "d-lg-none",
                "<i class=\"bi bi-list fs-3\"></i>");
        assertThat(sidebar).contains("id=\"sidebar-close-btn\"", "d-lg-none",
                "<i class=\"bi bi-x-lg\"></i>");
    }
}
