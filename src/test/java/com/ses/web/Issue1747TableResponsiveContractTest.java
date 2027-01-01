package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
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

    /** class / th:classappend の属性値。 */
    private static final Pattern CLASS_ATTRIBUTE = Pattern.compile(
            "(?:(?<![\\w:-])class|th:classappend)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");

    /** 横スクロール用ラッパーの class トークン。 */
    private static final Set<String> WRAPPER_CLASSES = Set.of(
            "table-responsive", "heatmap-scroll", "compare-scroll");

    /** 終了タグを持たない要素（祖先スタックへ積まない）。 */
    private static final Set<String> VOID_ELEMENTS = Set.of(
            "area", "base", "br", "col", "embed", "hr", "img", "input",
            "link", "meta", "param", "source", "track", "wbr");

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

    @Test
    void 閉じたラッパーやコメント内のclassは囲みとして数えない() {
        // 直前400文字に table-responsive があっても、既に閉じていれば囲まれていない。
        assertThat(unwrappedTables(
                "<div class=\"table-responsive\"><p>x</p></div><table class=\"table\"></table>"))
                .hasSize(1);
        assertThat(unwrappedTables(
                "<!-- <div class=\"table-responsive\"> --><table class=\"table\"></table>"))
                .hasSize(1);
        // 似た名前の class トークンでは囲んだことにならない。
        assertThat(unwrappedTables(
                "<div class=\"not-table-responsive-x\"><table class=\"table\"></table></div>"))
                .hasSize(1);
    }

    @Test
    void 離れた位置から囲むラッパーでも祖先なら数える() {
        // ラッパーの開始タグが400文字以上前でも、表を実際に囲んでいればよい。
        String filler = "<p>" + "x".repeat(500) + "</p>";
        assertThat(unwrappedTables(
                "<div class=\"table-responsive\">" + filler
                        + "<div><table class=\"table\"></table></div></div>"))
                .isEmpty();
        // ラッパーの中の表と、その後に続く囲まれていない表を区別する。
        assertThat(unwrappedTables(
                "<div class=\"table-responsive\"><table class=\"table\"></table></div>"
                        + "<table class=\"table\"></table>"))
                .hasSize(1);
    }

    /**
     * 横スクロール用ラッパーの祖先要素を持たない table タグを返す。
     *
     * <p>表の直前の文字数ではなく開始タグ・終了タグを順にたどって祖先スタックを作り、
     * その中にラッパーの class を持つ要素があるかで判定する。閉じたラッパーや
     * コメント・文字列の中の class 名は囲みとして数えない。</p>
     */
    private static List<String> unwrappedTables(String text) {
        List<String> unwrapped = new ArrayList<>();
        Deque<Frame> ancestors = new ArrayDeque<>();
        int wrapperAncestors = 0;
        int index = 0;
        while (index < text.length()) {
            int start = text.indexOf('<', index);
            if (start < 0) {
                break;
            }
            if (text.startsWith("<!--", start)) {
                int commentEnd = text.indexOf("-->", start + 4);
                index = commentEnd < 0 ? text.length() : commentEnd + 3;
                continue;
            }
            int cursor = start + 1;
            boolean closing = cursor < text.length() && text.charAt(cursor) == '/';
            if (closing) {
                cursor++;
            }
            if (cursor >= text.length() || !Character.isLetter(text.charAt(cursor))) {
                index = start + 1;
                continue;
            }
            int nameStart = cursor;
            while (cursor < text.length()) {
                char c = text.charAt(cursor);
                if (!Character.isLetterOrDigit(c) && c != '-' && c != '_' && c != ':') {
                    break;
                }
                cursor++;
            }
            String name = text.substring(nameStart, cursor).toLowerCase(Locale.ROOT);
            // 属性値の引用符の中の > ではタグを切らない。タグ全体を正規表現で読むと
            // 大きなテンプレートでバックトラックが爆発するため、文字単位で走査する。
            char quote = 0;
            boolean selfClosing = false;
            int end = cursor;
            while (end < text.length()) {
                char c = text.charAt(end);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                    selfClosing = false;
                } else if (c == '>') {
                    break;
                } else if (!Character.isWhitespace(c)) {
                    selfClosing = c == '/';
                }
                end++;
            }
            if (end >= text.length()) {
                break;
            }
            String attributes = text.substring(cursor, end);
            index = end + 1;

            if (!closing && "table".equals(name) && wrapperAncestors == 0) {
                unwrapped.add(text.substring(start, end + 1));
            }
            if (closing) {
                // 対応する開始タグまで戻す（省略された終了タグがあっても祖先を残さない）。
                boolean found = ancestors.stream().anyMatch(frame -> frame.name().equals(name));
                if (found) {
                    Frame popped;
                    do {
                        popped = ancestors.pop();
                        if (popped.wrapper()) {
                            wrapperAncestors--;
                        }
                    } while (!popped.name().equals(name));
                }
            } else if (!selfClosing && !VOID_ELEMENTS.contains(name)) {
                boolean wrapper = hasWrapperClass(attributes);
                ancestors.push(new Frame(name, wrapper));
                if (wrapper) {
                    wrapperAncestors++;
                }
            }
        }
        return unwrapped;
    }

    private static boolean hasWrapperClass(String attributes) {
        Matcher matcher = CLASS_ATTRIBUTE.matcher(attributes);
        while (matcher.find()) {
            String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            if (value == null) {
                continue;
            }
            for (String token : value.split("[^A-Za-z0-9_-]+")) {
                if (WRAPPER_CLASSES.contains(token) || token.startsWith("table-responsive-")) {
                    return true;
                }
            }
        }
        return false;
    }

    private record Frame(String name, boolean wrapper) {
    }
}
