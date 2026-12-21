package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #841: スマホ幅でコンプライアンス画面の該当リスク警告バッジが表の外へ
 * 横にはみ出す問題の守衛。
 *
 * <p>原因は、短いラベル専用の {@code .status-badge}（{@code flex-shrink: 0}）に
 * 長い警告文を入れ {@code text-wrap} で折り返しだけ上書きしても、flex 行の中で
 * 縮小を拒否して max-content 幅のまま列（min-width: 280px）を突き抜けること。
 * 共通CSSが {@code text-wrap} 付きバッジに限り縮小と最大幅を許し、通常の
 * 短いラベルは従来どおり改行も縮小もされないことを検証する。
 */
class Issue841StatusBadgeTextWrapShrinkTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static String ruleBody(String css, String selector) {
        Matcher matcher = Pattern.compile(
                "(?s)" + Pattern.quote(selector) + " \\{(.*?)\\}").matcher(css);
        assertThat(matcher.find()).as(selector + " ルール").isTrue();
        return matcher.group(1);
    }

    @Test
    void 折り返し指定バッジだけがflex行で縮小できる() throws IOException {
        String css = read("static/css/common.css");

        // 通常バッジ（短いラベル）は #811 のとおり nowrap + 縮小禁止のまま
        String badge = ruleBody(css, ".status-badge");
        assertThat(badge).contains("white-space: nowrap;").contains("flex-shrink: 0;");

        // text-wrap 付き（長い警告文）は列幅内で折り返せるよう縮小を許す
        String wrapBadge = ruleBody(css, ".status-badge.text-wrap");
        assertThat(wrapBadge)
                .contains("flex-shrink: 1;")
                .contains("min-width: 0;")
                .contains("max-width: 100%;")
                .contains("overflow-wrap: anywhere;");
    }

    @Test
    void コンプライアンス警告バッジは折り返し指定のまま列数が一致する() throws IOException {
        // 警告バッジは flex-wrap の行の中で text-wrap を明示し、隣のステータス
        // バッジ（短いラベル）は text-nowrap のままであること
        String js = read("static/js/modules/compliance.js");
        assertThat(js)
                .contains("d-flex flex-wrap align-items-center gap-1 mb-1")
                .contains("status-badge status-warning text-wrap text-start d-inline-block")
                .contains("text-nowrap");

        // ヘッダー5列、空行 colspan 5、該当リスク列の最小幅280pxが維持されること
        String html = read("templates/compliance/list.html");
        Matcher table = Pattern.compile(
                "<div class=\"table-responsive\">\\s*<table[^>]*>(.*?)</thead>",
                Pattern.DOTALL).matcher(html);
        assertThat(table.find()).isTrue();
        int columns = (int) Pattern.compile("<th[\\s>]").matcher(table.group(1)).results().count();
        assertThat(columns).as("ヘッダー列数").isEqualTo(5);
        assertThat(html).contains("colspan=\"5\"").contains("min-width: 280px");
        assertThat(js).contains("colspan=\"5\"");
    }
}
