package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 会計連携マッピング登録JS（#1605 種別切替時の内部キー、#1613 外部ID案内文のリセット）の挙動を確認する。 */
class AccountingIntegrationMappingJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/accounting-integration-mapping-test.js");
    private static final Path RESOURCES = Paths.get("src/main/resources");

    @Test
    void mappingInternalCodeJsBehaves() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process p = new ProcessBuilder("node", SCRIPT.toString())
                .redirectErrorStream(true).directory(Paths.get(".").toFile()).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
    }

    @Test
    void integrationTemplateProvidesManualEntryHintForReset() throws Exception {
        String html = Files.readString(RESOURCES.resolve("templates/accounting/integration.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains(
                "id=\"modalExternalHint\"",
                "th:text=\"#{accounting.modal.manualEntryHint}\"",
                "th:data-manual-entry-hint=\"#{accounting.modal.manualEntryHint}\"",
                "th:data-external-options-unavailable=\"#{accounting.modal.externalOptionsUnavailable}\"");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String messages = Files.readString(RESOURCES.resolve(bundle), StandardCharsets.UTF_8);
            assertThat(messages).as(bundle).contains(
                    "accounting.modal.manualEntryHint=",
                    "accounting.modal.externalOptionsUnavailable=");
        }
    }

    private static boolean nodeAvailable() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
