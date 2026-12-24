package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1116 事業報告9面の読みやすさ（見出し行・欄名表示・桁区切り・手修正の欄選択）。
 *
 * <p>生成HTMLと送信payloadの分岐はNodeで実際に実行し、新しい文言キーが
 * 4言語すべてにあることをここで固定する。実ブラウザの描画確認ではない。
 */
class Issue1116DispatchReportReadabilityTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> BUNDLES = List.of(
            "messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");
    private static final List<String> NEW_KEYS = List.of(
            "dispatchReport.btn.editCell",
            "dispatchReport.face.columnLabel",
            "dispatchReport.face.columnValue",
            "dispatchReport.adjustment.selectField");

    @Test
    void 画面JSの分岐がNodeで動く() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process process = new ProcessBuilder(
                "node", "src/test/resources/js/issue1116-dispatch-report-test.js")
                .redirectErrorStream(true).directory(Path.of(".").toFile()).start();
        String output = new String(process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    @Test
    void 新しい文言キーが4言語すべてにある() throws IOException {
        for (String name : BUNDLES) {
            Properties properties = new Properties();
            try (var reader = Files.newBufferedReader(
                    RESOURCES.resolve(name), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : NEW_KEYS) {
                assertThat(properties.getProperty(key))
                        .as(name + " の " + key).isNotBlank();
            }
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
