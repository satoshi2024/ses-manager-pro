package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 注文・見積の明細の入力欄が、値を読める最小幅を持つことを固定する（#970）。 */
class Issue970OrderLineWidthContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** 列を足したときに最小幅の付け忘れが起きないよう、明細行の全入力欄を調べる。 */
    @Test
    void 注文明細の全入力欄に最小幅がある() throws IOException {
        assertAllFieldsHaveMinWidth("templates/sales-order/list.html", "static/js/modules/sales-order.js",
                "function addLineRow(", "#lineTable", 11);
    }

    /** 文章の欄だけに付けると金額の欄が縮むため、見積も全入力欄に付ける。 */
    @Test
    void 見積明細の全入力欄に最小幅がある() throws IOException {
        assertAllFieldsHaveMinWidth("templates/quotation/list.html", "static/js/modules/quotation.js",
                "function addQuotationLineRow(", "#quotationLinesTable", 8);
    }

    private static void assertAllFieldsHaveMinWidth(String template, String module, String function,
                                                    String table, int expected) throws IOException {
        String css = read(template);
        String js = read(module);
        int start = js.indexOf(function);
        String row = js.substring(start, js.indexOf("tbody.appendChild(tr);", start));

        Matcher field = Pattern.compile("<(select|input)\\b(?![^>]*type=\"hidden\")[^>]*? name=\"(\\w+)\"").matcher(row);
        int count = 0;
        while (field.find()) {
            count++;
            assertHasMinWidth(css, table + " " + field.group(1) + "[name=\"" + field.group(2) + "\"]");
        }
        assertThat(count).isEqualTo(expected);
    }

    private static void assertHasMinWidth(String css, String selector) {
        assertThat(css).as(selector)
                .containsPattern(Pattern.quote(selector) + "[^{}]*\\{ min-width: [\\d.]+em; \\}");
    }

    private static String read(String path) throws IOException {
        return Files.readString(RESOURCES.resolve(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
