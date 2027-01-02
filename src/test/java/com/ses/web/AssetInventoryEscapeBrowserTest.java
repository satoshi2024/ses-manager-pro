package com.ses.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 資産棚卸しの明細に保存した文字列が、HTML として解釈されず、「確認入力」でそのまま入力欄へ戻ることを、
 * 実物の template と {@code asset-inventory.js} を実 Chrome で動かして確かめる。通信と文言だけを替身にする。
 */
@Tag("browser")
class AssetInventoryEscapeBrowserTest {

    private static final Path RESOURCES = Path.of("src/main/resources").toAbsolutePath();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MARKUP = "\"><b class=\"injected\" onclick=\"window.injected=1\">x</b><i title='";

    @TempDir
    Path work;

    /** Chrome は終了の直後もファイルを掴むことがある（Windows）ため、@TempDir に置かず、消せる時だけ消す。 */
    private final List<Path> profiles = new ArrayList<>();

    @AfterEach
    void deleteProfiles() {
        profiles.forEach(ChromeProfiles::deleteQuietly);
    }

    @Test
    void 保存した文字列は文字としてだけ表示され入力欄へそのまま戻る() throws Exception {
        List<String> locations = List.of(MARKUP, "東京本社 3階 R&D室", "A&amp;B 倉庫", "0012", "{\"a\":1}");
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < locations.size(); i++) {
            items.add(Map.of("id", i + 1, "assetTag", "PC-" + i, "assetName", "端末", "expectedStatus", "IN_STOCK",
                    "observedStatus", "ASSIGNED", "observedLocation", locations.get(i), "discrepancyType", "DISCREPANCY",
                    "discrepancyReason", locations.get(i), "resolutionAction", locations.get(i)));
        }
        try (CdpBrowser browser = open(items)) {
            assertThat(browser.evaluateStrict("document.querySelectorAll('.injected').length").asInt()).isZero();
            assertThat(browser.evaluateStrict("document.querySelectorAll('.btn-item-check').length").asInt())
                    .isEqualTo(locations.size());
            for (int i = 0; i < locations.size(); i++) {
                String location = locations.get(i);
                assertThat(browser.evaluateStrict("document.querySelectorAll('#inventoryItemTableBody tr')[" + i
                        + "].children[4].textContent").asText()).isEqualTo(location);
                browser.evaluateStrict("(function(){document.querySelectorAll('.btn-item-check')[" + i + "].click();return true;})()");
                assertThat(value(browser, "checkItemId")).isEqualTo(String.valueOf(i + 1));
                assertThat(value(browser, "checkObservedStatus")).isEqualTo("ASSIGNED");
                assertThat(value(browser, "checkDiscrepancyType")).isEqualTo("DISCREPANCY");
                assertThat(value(browser, "checkObservedLocation")).isEqualTo(location);
                assertThat(value(browser, "checkDiscrepancyReason")).isEqualTo(location);
                assertThat(value(browser, "checkResolutionAction")).isEqualTo(location);
            }
        }
    }

    @Test
    void 未確認の明細は既定値で開く() throws Exception {
        try (CdpBrowser browser = open(List.of(Map.of("id", 7, "expectedStatus", "IN_STOCK", "discrepancyType", "UNCHECKED")))) {
            browser.evaluateStrict("(function(){document.querySelector('.btn-item-check').click();return true;})()");
            assertThat(value(browser, "checkItemId")).isEqualTo("7");
            assertThat(value(browser, "checkObservedStatus")).isEqualTo("IN_STOCK");
            assertThat(value(browser, "checkDiscrepancyType")).isEqualTo("MATCH");
            assertThat(value(browser, "checkObservedLocation")).isEmpty();
        }
    }

    private static String value(CdpBrowser browser, String id) throws Exception {
        return browser.evaluateStrict("document.getElementById('" + id + "').value").asText();
    }

    private CdpBrowser open(List<Map<String, Object>> items) throws Exception {
        String template = Files.readString(RESOURCES.resolve("templates/asset/inventory.html"), StandardCharsets.UTF_8);
        String body = template.substring(template.indexOf("<span id=\"asset-inventory-view-permission\""),
                template.indexOf("</form>", template.indexOf("id=\"checkForm\"")) + 7) + "</div></div></div>";
        String itemsJson = MAPPER.writeValueAsString(items).replace("<", "\\u003c");
        String stubs = "window.SES={i18n:{t:function(k){return k;}},util:{getLocalDateString:function(){return '2027-01-03';}},"
                + "csrf:{header:function(){return {};}},toast:{success:function(){},error:function(){}}};"
                + "var items=" + itemsJson + ";"
                + "$.ajax=function(o){o.success({code:200,data:/items$/.test(o.url)?items"
                + ":{records:[{id:1,inventoryCode:'INV',title:'棚卸し',status:'IN_PROGRESS'}]}});};";
        String html = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"></head><body>" + body
                + script("static/lib/jquery/jquery.min.js") + script("static/lib/bootstrap/bootstrap.bundle.min.js")
                + "<script>" + stubs + "</script>" + script("static/js/modules/asset-inventory.js") + "</body></html>";
        Path file = Files.writeString(Files.createTempFile(work, "page", ".html"), html, StandardCharsets.UTF_8);
        Path profile = Files.createTempDirectory("chrome-profile-asset-inventory-");
        profiles.add(profile);
        CdpBrowser browser = CdpBrowser.launch(CdpBrowser.chromeExecutable(), profile, 1280, 900);
        try {
            browser.navigate(file.toUri().toString());
            assertThat(browser.waitFor("document.querySelector('.btn-open-detail') !== null", Duration.ofSeconds(30))).isTrue();
            browser.evaluateStrict("(function(){document.querySelector('.btn-open-detail').click();return true;})()");
            return browser;
        } catch (Throwable failure) {
            browser.close();
            throw failure;
        }
    }

    private static String script(String relative) {
        return "<script src=\"" + RESOURCES.resolve(relative).toUri() + "\"></script>";
    }
}
