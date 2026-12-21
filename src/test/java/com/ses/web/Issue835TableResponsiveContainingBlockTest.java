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
 * #835: スマホ幅で資格ギャップ画面がページ全体ごと横にはみ出す問題の守衛。
 *
 * <p>原因は、最小幅ティア（#811）で広げた表の右端にある詳細ボタン内の
 * {@code .visually-hidden}（Bootstrap が {@code position: absolute} にする）が、
 * {@code .table-responsive} 内に包含ブロックを持たず、スクロールコンテナの
 * overflow 切り取りを受けないままページの横スクロール幅を広げていたこと。
 * 共通CSSがモバイル幅で {@code .table-responsive} 自体を包含ブロックにし、
 * 絶対配置の子孫がコンテナ内に収まることを検証する。
 */
class Issue835TableResponsiveContainingBlockTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void スクロールコンテナが絶対配置要素の包含ブロックになる() throws IOException {
        String css = read("static/css/common.css");

        // .table-responsive の position: relative は、表の最小幅ティアと同じ
        // max-width: 768px の中だけに置く（PC幅の表示を変えない）
        int mediaStart = css.indexOf("@media (max-width: 768px)");
        int mediaEnd = css.indexOf("@media (max-width: 576px)");
        assertThat(mediaStart).isGreaterThanOrEqualTo(0);
        assertThat(mediaEnd).isGreaterThan(mediaStart);
        String mobileCss = css.substring(mediaStart, mediaEnd);

        Matcher container = Pattern.compile("(?s)\\.table-responsive \\{(.*?)\\}").matcher(mobileCss);
        assertThat(container.find()).as("モバイル用 .table-responsive ルール").isTrue();
        assertThat(container.group(1)).contains("position: relative;");
        // オフセットを付けるとコンテナ自体がずれるため、付けないこと
        assertThat(container.group(1)).doesNotContain("top:").doesNotContain("left:");
    }

    @Test
    void 資格ギャップ画面の詳細ボタンは表内スクロールに収まる構造である() throws IOException {
        // 7列の表が .table-responsive 直下にあり、最小幅ティア（840px）の対象であること
        String html = read("templates/certification-learning-skill-gap/list.html");
        Matcher table = Pattern.compile(
                "<div class=\"table-responsive\">\\s*<table[^>]*cert-gap-table[^>]*>(.*?)</thead>",
                Pattern.DOTALL).matcher(html);
        assertThat(table.find()).isTrue();
        int columns = (int) Pattern.compile("<th[\\s>]").matcher(table.group(1)).results().count();
        assertThat(columns).as("ヘッダー列数").isEqualTo(7);

        // はみ出しの起点だった visually-hidden は詳細ボタン内（表の右端セル）にあり、
        // 包含ブロック化によってコンテナ内に切り取られる前提が崩れていないこと。
        // セル数はヘッダーと同じ7列分（colspan の空行も7）であること
        String js = read("static/js/modules/certification-learning-skill-gap.js");
        assertThat(js).contains("<span class=\"visually-hidden\">");
        assertThat(js).contains("colspan=\"7\"");
    }
}
