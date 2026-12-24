package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #811: スマホ幅で主要業務一覧9画面の .table-responsive 列が42〜68pxに圧縮される問題の守衛。
 *
 * <p>共通CSS（common.css）が列数に応じて表の最小幅を確保し、横スクロールで
 * 読める列幅を保つこと、ステータスバッジが1文字ずつ改行されないこと、
 * 要員一覧のアバターが楕円に潰れないことを、CSSの実値と各画面の列数から検証する。
 */
class Issue811ResponsiveTableCssContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** #811 の対象9画面と、その一覧テーブルの列数（thead の th 数）。 */
    private static final Map<String, Integer> TARGET_SCREENS = Map.of(
            "templates/management-accounting/index.html", 8,
            "templates/dashboard/profit.html", 8,
            "templates/contract/list.html", 8,
            "templates/project/list.html", 8,
            "templates/sales-order/list.html", 8,
            "templates/quotation/list.html", 7,
            "templates/invoice/list.html", 13,
            "templates/customer/list.html", 6,
            "templates/engineer/list.html", 8);

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** common.css の列数→最小幅ティアを実値で取り出す。 */
    private static TreeMap<Integer, Integer> minWidthTiers(String css) {
        TreeMap<Integer, Integer> tiers = new TreeMap<>();
        Matcher matcher = Pattern.compile(
                "\\.table-responsive > table:has\\(> thead > tr > th:nth-child\\((\\d+)\\)\\) \\{\\s*min-width: (\\d+)px;")
                .matcher(css);
        while (matcher.find()) {
            tiers.put(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
        }
        return tiers;
    }

    private static int minWidthFor(TreeMap<Integer, Integer> tiers, int columns) {
        int minWidth = 0;
        for (Map.Entry<Integer, Integer> tier : tiers.entrySet()) {
            if (columns >= tier.getKey()) {
                minWidth = tier.getValue();
            }
        }
        return minWidth;
    }

    @Test
    void 列数に応じた最小幅ティアがモバイル用メディアクエリ内にある() throws IOException {
        String css = read("static/css/common.css");
        TreeMap<Integer, Integer> tiers = minWidthTiers(css);

        assertThat(tiers).as("5/7/9/11列のティア").containsKeys(5, 7, 9, 11);
        // ティアは列数が増えるほど広く、1列あたり100px以上の可読幅を確保する
        int previous = 0;
        for (Map.Entry<Integer, Integer> tier : tiers.entrySet()) {
            assertThat(tier.getValue()).isGreaterThan(previous);
            assertThat(tier.getValue()).isGreaterThanOrEqualTo(tier.getKey() * 100);
            previous = tier.getValue();
        }
        // ティアは max-width: 1199.98px の中だけに置く。従来は 768px までで、
        // D3（1024px）・T1（820px）では名前列が1文字ずつ折り返していたため
        // #939 で xl 未満まで広げた。1200px以上の見た目は変えない
        int mediaStart = css.indexOf("@media (max-width: 1199.98px)");
        int tierStart = css.indexOf(".table-responsive > table:has(");
        int mediaEnd = css.indexOf("@media (max-width: 768px)");
        assertThat(mediaStart).isGreaterThanOrEqualTo(0);
        assertThat(tierStart).isBetween(mediaStart, mediaEnd);
        // セルの下限も同じメディアクエリ内にある
        assertThat(css).containsPattern(
                "(?s)@media \\(max-width: 1199\\.98px\\).*?\\.table-responsive td \\{\\s*min-width: 4rem;");
    }

    @Test
    void 対象9画面の一覧表は列数に見合う最小幅が適用される() throws IOException {
        TreeMap<Integer, Integer> tiers = minWidthTiers(read("static/css/common.css"));

        for (Map.Entry<String, Integer> screen : TARGET_SCREENS.entrySet()) {
            String html = read(screen.getKey());
            // .table-responsive の直下に thead 付きテーブルがあり、列数が想定どおりであること
            Matcher table = Pattern.compile(
                    "<div class=\"table-responsive[^\"]*\">\\s*<table[^>]*>(.*?)</thead>", Pattern.DOTALL)
                    .matcher(html);
            boolean found = false;
            while (table.find()) {
                int columns = (int) Pattern.compile("<th[\\s>]").matcher(table.group(1)).results().count();
                if (columns == screen.getValue()) {
                    found = true;
                    assertThat(minWidthFor(tiers, columns))
                            .as("%s（%d列）の最小幅", screen.getKey(), columns)
                            .isGreaterThanOrEqualTo(columns * 100);
                }
            }
            assertThat(found).as("%s に %d 列の一覧表がある", screen.getKey(), screen.getValue()).isTrue();
        }
    }

    @Test
    void ステータスバッジは改行されず長い警告文だけ明示的に折り返せる() throws IOException {
        String css = read("static/css/common.css");
        Matcher badge = Pattern.compile("(?s)\\.status-badge \\{(.*?)\\}").matcher(css);
        assertThat(badge.find()).isTrue();
        assertThat(badge.group(1)).contains("white-space: nowrap").contains("flex-shrink: 0");

        // 長い警告文を入れる compliance のバッジは text-wrap で上書きできること
        // （Bootstrap の .text-wrap は !important のため nowrap より優先される）
        assertThat(read("static/js/modules/compliance.js"))
                .contains("status-badge status-warning text-wrap");
    }

    @Test
    void 要員一覧のアバターは真円を保つ() throws IOException {
        String css = read("static/css/common.css");
        assertThat(css).containsPattern("(?s)\\.avatar \\{[^}]*flex-shrink: 0;");
        // engineer.js 側にも flex-shrink-0 が付き、雇用形態・経験・単価は途中改行しない
        String js = read("static/js/modules/engineer.js");
        assertThat(js).contains("avatar bg-primary text-white rounded-circle")
                .contains("flex-shrink-0\" style=\"${initialStyle}\"")
                .contains("'width: 36px; height: 36px; white-space: nowrap;'");
        assertThat(List.of("employmentType", "expStr", "priceStr"))
                .allSatisfy(token -> assertThat(js).contains("class=\"text-nowrap\">${"));
    }
}
