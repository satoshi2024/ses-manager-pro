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
