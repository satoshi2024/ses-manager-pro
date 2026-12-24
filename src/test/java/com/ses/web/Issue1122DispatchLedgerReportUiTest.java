package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1122 台帳表の列潰れ / #1123 事業報告の成功通知 / #1117 事業年度の空欄。
 *
 * <p>画面JSの分岐（空欄で集計しない・保存成功の通知・操作ボタンの折り返し）は
 * Nodeで実際に実行し、台帳表の列幅指定と新しい文言キーの4言語分をここで固定する。
 * 実ブラウザの描画確認ではない。
 */
class Issue1122DispatchLedgerReportUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> BUNDLES = List.of(
            "messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");

    @Test
    void 画面JSの分岐がNodeで動く() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process process = new ProcessBuilder(
                "node", "src/test/resources/js/issue1122-1123-dispatch-test.js")
                .redirectErrorStream(true).directory(Path.of(".").toFile()).start();
        String output = new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    @Test
    void 台帳表は列幅固定で派遣先列と操作列を確保する() throws IOException {
        String template = Files.readString(
                RESOURCES.resolve("templates/dispatch-management/list.html"),
                StandardCharsets.UTF_8);
        int pane = template.indexOf("id=\"dispatch-ledger-pane\"");
        assertThat(pane).isGreaterThanOrEqualTo(0);
        String ledger = template.substring(pane, template.indexOf("id=\"dispatch-report-pane\""));

        // 操作列は右端固定、表自体は固定レイアウトで列が潰れない
        assertThat(ledger).contains("dispatch-ledger-table")
                .contains("table-sticky-actions");
        assertThat(template).contains(".dispatch-ledger-table {")
                .contains("table-layout: fixed;")
                .contains("min-width: 996px;");

        // colgroup は8列で、派遣先（2列目）は会社名が読める幅、合計は min-width と一致
        Matcher matcher = Pattern.compile("<col style=\"width: (\\d+)px;\">")
                .matcher(ledger);
        List<Integer> widths = matcher.results()
                .map(result -> Integer.parseInt(result.group(1))).toList();
        assertThat(widths).hasSize(8);
        assertThat(widths.get(1)).isGreaterThanOrEqualTo(160);
        assertThat(widths.get(7)).isGreaterThanOrEqualTo(180);
        assertThat(widths.stream().mapToInt(Integer::intValue).sum()).isEqualTo(996);
    }

    @Test
    void 保存成功の文言キーが4言語すべてにある() throws IOException {
        for (String name : BUNDLES) {
            Properties properties = new Properties();
            try (var reader = Files.newBufferedReader(
                    RESOURCES.resolve(name), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            assertThat(properties.getProperty("dispatchReport.msg.draftSaved"))
                    .as(name + " の dispatchReport.msg.draftSaved").isNotBlank();
        }
    }

    private static boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder("node", "--version")
                    .redirectErrorStream(true).start();
            return process.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
