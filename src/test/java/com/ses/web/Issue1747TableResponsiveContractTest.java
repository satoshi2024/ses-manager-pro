package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1747: 詳細画面・モーダル・マイページ等のテーブルに .table-responsive が欠落していた件。
 * 対象7表と同型のJS生成表を固定し、全テンプレート横断でも欠落が増えないことを見る。
 */
class Issue1747TableResponsiveContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Pattern TABLE = Pattern.compile("<table\\b[^>]*>");

    /**
     * ラッパー不要の例外。
     * invoice/print は印刷レイアウト、general-ledger/entries の明細表は
     * display:grid の入力グリッド（gl.css .gl-entry-lines、min-width:0）で横溢れしない。
     */
    private static final Set<String> EXEMPT_TEMPLATES = Set.of(
            "invoice/print.html", "general-ledger/entries.html");

    private static String read(String path) throws IOException {
        return Files.readString(RESOURCES.resolve(path), StandardCharsets.UTF_8);
    }

    @Test
    void 対象7表がtableResponsiveで囲まれている() throws IOException {
        for (String template : List.of(
                "my-profile/index.html", "my-payroll/index.html", "invoice/list.html",
                "contract-document/list.html", "candidate/detail.html",
                "customer/detail.html", "document/detail.html")) {
            assertThat(unwrappedTables(read("templates/" + template)))
                    .as(template).isEmpty();
        }
    }

    @Test
    void 全テンプレートでラッパー欠落が増えていない() throws IOException {
        Path templates = RESOURCES.resolve("templates");
        try (Stream<Path> walk = Files.walk(templates)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".html")).toList()) {
                String relative = templates.relativize(file).toString().replace('\\', '/');
                if (EXEMPT_TEMPLATES.contains(relative)) {
                    continue;
                }
                assertThat(unwrappedTables(Files.readString(file, StandardCharsets.UTF_8)))
                        .as(relative).isEmpty();
            }
        }
    }

    @Test
    void 同型のJS生成表も囲まれている() throws IOException {
        // payroll.js の表は挿入先コンテナ自体が .table-responsive（templates/payroll/index.html）
        assertThat(read("templates/payroll/index.html"))
                .contains("id=\"payrollEmployees\" class=\"table-responsive\"")
                .contains("id=\"payrollStatements\" class=\"table-responsive");
        for (String js : List.of(
                "dispatch-margin.js", "gl-year-end.js", "health.js")) {
            assertThat(unwrappedTables(read("static/js/modules/" + js)))
                    .as(js).isEmpty();
        }
    }

    /** 直前に .table-responsive 等の横スクロール用ラッパーが無い table タグを返す。 */
    private static List<String> unwrappedTables(String text) {
        Matcher matcher = TABLE.matcher(text);
        java.util.List<String> unwrapped = new java.util.ArrayList<>();
        while (matcher.find()) {
            String before = text.substring(Math.max(0, matcher.start() - 400), matcher.start());
            if (!before.contains("table-responsive")
                    && !before.contains("heatmap-scroll")
                    && !before.contains("compare-scroll")) {
                unwrapped.add(matcher.group());
            }
        }
        return unwrapped;
    }
}
