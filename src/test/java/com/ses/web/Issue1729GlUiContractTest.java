package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.io.StringReader;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会計帳簿UI改善（#1729）の画面契約。
 * サイドバーの日常業務順・群ラベル、画面タイトルとサイドバー名の一致と見出しアイコン、
 * 帳簿フィルターのタブ別表示・詳細条件の折りたたみ・期間プリセット、日付ラベルの統一、
 * 銀行明細のタブ構成を固定する。
 */
class Issue1729GlUiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String name) throws IOException {
        Properties p = new Properties();
        p.load(new StringReader(read(name)));
        return p;
    }

    @Test
    void サイドバーは日常業務順で移行項目が最後に来る() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<String> order = List.of(
                "menu.gl.group.daily", "/general-ledger/entries", "/general-ledger/books",
                "/general-ledger/bank-statements", "menu.gl.group.monthly", "/general-ledger/closing",
                "/general-ledger/fixed-assets", "/general-ledger/year-end", "menu.gl.group.filing",
                "/general-ledger/etax", "/general-ledger/eltax", "/general-ledger/documents",
                "/general-ledger/settings", "menu.gl.group.migration",
                "/general-ledger/comparison", "/general-ledger/switch");
        int prev = sidebar.indexOf("menu.section.generalLedger");
        assertThat(prev).isGreaterThanOrEqualTo(0);
        for (String token : order) {
            int idx = sidebar.indexOf(token, prev + 1);
            assertThat(idx).as(token).isGreaterThan(prev);
            prev = idx;
        }
    }

    @Test
    void 画面タイトルは全言語でサイドバー名と一致し見出しにアイコンがある() throws IOException {
        Map<String, String> titleToMenu = Map.of(
                "gl.comparison.title", "menu.gl.comparison",
                "gl.fa.title", "menu.gl.fixedAssets",
                "gl.ye.title", "menu.gl.yearEnd",
                "gl.closing.title", "menu.gl.closing",
                "gl.settings.title", "menu.gl.settings");
        for (String name : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            Properties p = bundle(name);
            titleToMenu.forEach((title, menu) ->
                    assertThat(p.getProperty(title)).as(name + " " + title).isEqualTo(p.getProperty(menu)));
        }
        Map<String, String> pageIcons = Map.ofEntries(
                Map.entry("entries.html", "bi-journal-plus"),
                Map.entry("books.html", "bi-journal-text"),
                Map.entry("bank-statements.html", "bi-bank"),
                Map.entry("closing.html", "bi-lock"),
                Map.entry("fixed-assets.html", "bi-pc-display"),
                Map.entry("year-end.html", "bi-file-earmark-spreadsheet"),
                Map.entry("etax.html", "bi-filetype-csv"),
                Map.entry("eltax.html", "bi-building"),
                Map.entry("documents.html", "bi-archive"),
                Map.entry("settings.html", "bi-sliders"),
                Map.entry("comparison.html", "bi-arrow-left-right"),
                Map.entry("switch.html", "bi-clipboard-check"));
        for (Map.Entry<String, String> e : pageIcons.entrySet()) {
            String html = read("templates/general-ledger/" + e.getKey());
            assertThat(html).as(e.getKey()).contains("<h4 class=\"mb-0\"><i class=\"bi " + e.getValue() + " me-2 text-primary\"");
        }
    }

    @Test
    void 帳簿フィルターはタブ別表示と詳細折りたたみと期間プリセットがある() throws IOException {
        String html = read("templates/general-ledger/books.html");
        assertThat(html).contains(
                "data-book-filter=\"journal ledger subledger tb\"",
                "data-book-filter=\"journal subledger\"",
                "data-book-filter=\"journal ledger\"",
                "data-book-filter=\"journal\"",
                "id=\"bkDetailFilters\"",
                "id=\"bkDetailBadge\"",
                "data-preset=\"thisMonth\"",
                "data-preset=\"lastMonth\"",
                "data-preset=\"currentPeriod\"");
        String js = read("static/js/modules/gl-books.js");
        assertThat(js).contains("applyBookFilters", "updateDetailBadge", "applyPreset",
                "/api/general-ledger/periods?legalEntityId=", "gl.book.presetNoPeriod");
    }

    @Test
    void 日付ラベルは取引日と入力日で統一されている() throws IOException {
        Properties ja = bundle("messages.properties");
        assertThat(ja.getProperty("gl.book.dateFrom")).isEqualTo("取引日開始");
        assertThat(ja.getProperty("gl.book.dateTo")).isEqualTo("取引日終了");
        assertThat(ja.getProperty("gl.book.enteredFrom")).isEqualTo("入力日開始");
        assertThat(ja.getProperty("gl.book.enteredTo")).isEqualTo("入力日終了");
        assertThat(ja.getProperty("gl.audit.from")).isEqualTo(ja.getProperty("gl.book.dateFrom"));
        assertThat(ja.getProperty("gl.audit.to")).isEqualTo(ja.getProperty("gl.book.dateTo"));
    }

    @Test
    void 銀行明細は明細を既定タブとするタブ構成である() throws IOException {
        String html = read("templates/general-ledger/bank-statements.html");
        assertThat(html).contains(
                "data-bs-target=\"#tab-bank-lines\"",
                "data-bs-target=\"#tab-bank-import\"",
                "data-bs-target=\"#tab-bank-reconcile\"",
                "data-bs-target=\"#tab-bank-rules\"",
                "data-bs-target=\"#tab-bank-account\"",
                "class=\"tab-pane fade show active\" id=\"tab-bank-lines\"");
        // 口座設定と取込履歴は同じ「口座・履歴」タブに入る
        int accountPane = html.indexOf("id=\"tab-bank-account\"");
        assertThat(html.indexOf("id=\"glBankAccountSummary\"", accountPane)).isGreaterThan(accountPane);
        assertThat(html.indexOf("id=\"glBankImportsBody\"", accountPane)).isGreaterThan(accountPane);
        String js = read("static/js/modules/gl-bank-statements.js");
        assertThat(js).contains("button[data-bs-target=\"#tab-bank-lines\"]");
    }
}
