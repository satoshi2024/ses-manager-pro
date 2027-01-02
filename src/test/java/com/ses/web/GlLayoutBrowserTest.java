package com.ses.web;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会計帳簿の画面の幅を、実物の template と CSS を実 Chrome に置いて測る（#1898・#1899）。
 * どちらも直す前の形に戻すとはみ出すことを同じ試験の中で確かめ、測り方が見逃していないことを示す。
 */
@Tag("browser")
class GlLayoutBrowserTest {

    private static final Path RESOURCES = Path.of("src/main/resources").toAbsolutePath();
    private static final Pattern TEXT = Pattern.compile("(<[^<>]*?)\\s+th:text=\"#\\{([^}]+)\\}\"([^<>]*>)[^<]*");

    @TempDir
    Path work;

    @Test
    void eLTAXの入力用一覧の見出しは幅360でもはみ出さない() throws Exception {
        String template = read("templates/general-ledger/eltax.html");
        int select = template.indexOf("id=\"eltaxPeriod\"");
        int from = template.lastIndexOf("<div class=\"card mb-3\">", select);
        int to = template.indexOf("<div class=\"card-body\">", select);
        for (String bundle : new String[] {"messages.properties", "messages_en.properties", "messages_ko.properties",
                "messages_zh_CN.properties"}) {
            String card = localize(template.substring(from, to), bundle).replace("</select>",
                    "<option>2026-04-01 ～ 2027-03-31（12か月の会計期間・確定前）</option></select>") + "</div>";
            try (CdpBrowser browser = open(page(card), 360, 740)) {
                String overflow = "(function(){var h=document.querySelector('.card-header');return h.scrollWidth-h.clientWidth;})()";
                assertThat(browser.evaluateStrict(overflow).asInt()).as(bundle).isLessThanOrEqualTo(0);
                browser.evaluateStrict("(function(){document.querySelector('#eltaxPeriod').parentElement.removeAttribute('style');return true;})()");
                assertThat(browser.evaluateStrict(overflow).asInt()).as("直す前の形 " + bundle).isGreaterThan(0);
            }
        }
    }

    @Test
    void 合計残高試算表はA4縦の印刷で右の列まで紙に入る() throws Exception {
        String template = read("templates/general-ledger/books.html");
        int tab = template.indexOf("id=\"tab-tb\"");
        int from = template.indexOf("<div class=\"card\">", tab);
        int to = template.indexOf("</table>", from);
        String row = "<tr><td><code>1120</code></td><td>売掛金（国内の取引先）</td>"
                + "<td class=\"text-end\">123,456,789,012</td>".repeat(6) + "</tr>";
        String overflow = "(function(){var c=document.querySelector('.card').getBoundingClientRect().right,m=0;"
                + "document.querySelectorAll('tr > *').forEach(function(x){m=Math.max(m,x.getBoundingClientRect().right-c);});return Math.ceil(m);})()";
        for (String bundle : new String[] {"messages.properties", "messages_en.properties"}) {
            String card = localize(template.substring(from, to), bundle)
                    .replace("</tbody>", row + "</tbody>") + "</table></div></div>";
            // A4 の縦 210mm から左右の余白 10mm ずつを引いた幅
            try (CdpBrowser browser = open(page(card), 718, 1000)) {
                browser.send("Emulation.setEmulatedMedia", Map.of("media", "print"));
                assertThat(browser.evaluateStrict(overflow).asInt()).as(bundle).isLessThanOrEqualTo(0);
                if (bundle.contains("_en")) {
                    browser.evaluateStrict("(function(){document.querySelector('table').classList.remove('gl-print-fit');return true;})()");
                    assertThat(browser.evaluateStrict(overflow).asInt()).as("直す前の形 " + bundle).isGreaterThan(0);
                }
            }
        }
    }

    @Test
    void 試算表の案内の行はPCの幅で開いた後に印刷しても表を広げない() throws Exception {
        String template = read("templates/general-ledger/books.html");
        int tab = template.indexOf("id=\"tab-tb\"");
        int from = template.indexOf("<div class=\"card\">", tab);
        int to = template.indexOf("</table>", from);
        // common.js が PC の幅で入れた値（--ses-table-view）が残ったまま印刷される（#1908）
        String notice = "<tr class=\"table-warning\"><td colspan=\"8\" class=\"small\">"
                + "<div class=\"ses-table-message\">期首残高は「仮」表示です</div></td></tr>";
        String row = "<tr><td><code>1120</code></td><td>売掛金</td>"
                + "<td class=\"text-end\">1,110,000</td>".repeat(6) + "</tr>";
        String card = localize(template.substring(from, to), "messages.properties")
                .replace("</tbody>", notice + row + "</tbody>")
                .replaceFirst("class=\"card\"", "class=\"card\" style=\"--ses-table-view:1130px\"") + "</table></div></div>";
        String overflow = "(function(){var c=document.querySelector('.card').getBoundingClientRect().right,m=0;"
                + "document.querySelectorAll('tr > *').forEach(function(x){m=Math.max(m,x.getBoundingClientRect().right-c);});return Math.ceil(m);})()";
        try (CdpBrowser browser = open(page(card), 718, 1000)) {
            browser.send("Emulation.setEmulatedMedia", Map.of("media", "print"));
            assertThat(browser.evaluateStrict(overflow).asInt()).isLessThanOrEqualTo(0);
            browser.evaluateStrict("(function(){document.querySelector('.ses-table-message').style.width="
                    + "'calc(var(--ses-table-view, 100%) - 1rem)';return true;})()");
            assertThat(browser.evaluateStrict(overflow).asInt()).as("直す前の形").isGreaterThan(0);
        }
    }

    @Test
    void 総勘定元帳の摘要は幅360で文とリンクが別の列に分かれない() throws Exception {
        // 画面の JS が作る形（文とリンクを1つの span に入れる。#1907）
        assertThat(read("static/js/modules/gl-books.js"))
                .contains("<td><span>' + GL.esc(r.summary) + srcLink + '</span></td>");
        String body = "<div class=\"card\"><table class=\"table table-sm gl-stack\"><tbody><tr><td data-label=\"摘要\"><span>"
                + "請求書 INV-202604-0001 架空商事株式会社 4月分のシステム開発支援"
                + " <a href=\"/invoice?highlight=1\" class=\"small\">[請求書]</a></span></td></tr></tbody></table></div>";
        // リンクの左端 - 文の右端。リンクが文の横の別の列に分かれると正、文の続きなら負になる
        String gap = "(function(){var a=document.querySelector('td a'),r=document.createRange();r.selectNode(a.previousSibling);"
                + "return a.getBoundingClientRect().left-r.getBoundingClientRect().right;})()";
        try (CdpBrowser browser = open(page(body), 360, 740)) {
            assertThat(browser.evaluateStrict(gap).asDouble()).isLessThan(0);
            browser.evaluateStrict("(function(){var s=document.querySelector('td > span');"
                    + "s.replaceWith.apply(s,Array.from(s.childNodes));return true;})()");
            assertThat(browser.evaluateStrict(gap).asDouble()).as("直す前の形は別の列に分かれる").isGreaterThan(0);
        }
    }

    private CdpBrowser open(String html, int width, int height) throws Exception {
        Path file = Files.writeString(Files.createTempFile(work, "page", ".html"), html, StandardCharsets.UTF_8);
        CdpBrowser browser = CdpBrowser.launch(CdpBrowser.chromeExecutable(), Files.createTempDirectory(work, "profile"),
                Math.max(width, 800), height);
        try {
            browser.setDeviceMetrics(width, height, width < 600, 1);
            browser.navigate(file.toUri().toString());
            assertThat(browser.waitFor("document.readyState === 'complete' && document.querySelector('.card') !== null"
                    + " && document.styleSheets.length === 3", Duration.ofSeconds(30))).isTrue();
            assertThat(browser.evaluateStrict("window.innerWidth").asInt()).isEqualTo(width);
            return browser;
        } catch (Throwable failure) {
            browser.close();
            throw failure;
        }
    }

    private static String page(String body) {
        StringBuilder css = new StringBuilder();
        for (String name : new String[] {"static/lib/bootstrap/bootstrap.min.css", "static/css/common.css", "static/css/gl.css"}) {
            css.append("<link rel=\"stylesheet\" href=\"").append(RESOURCES.resolve(name).toUri()).append("\">");
        }
        return "<!DOCTYPE html><html data-bs-theme=\"light\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" + css
                + "</head><body><div class=\"p-4\">" + body + "</div></body></html>";
    }

    /** th:text の文言を、その言語の実物の文言へ置き換える。 */
    private static String localize(String fragment, String bundle) throws Exception {
        Properties messages = new Properties();
        messages.load(new StringReader(read(bundle)));
        Matcher matcher = TEXT.matcher(fragment);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(out, Matcher.quoteReplacement(
                    matcher.group(1) + matcher.group(3) + messages.getProperty(matcher.group(2))));
        }
        return matcher.appendTail(out).toString();
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
