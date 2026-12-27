package com.ses.web;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 権限に合わせてリンク・ボタンを出し分ける画面JS（#1505〜#1511）の挙動を Node で確認する。 */
class PermissionLinksJsTest {

    @ParameterizedTest
    @ValueSource(strings = {"issue1509-role-menu-test.js", "issue1505-project-operable-test.js",
            "issue1508-menu-links-test.js", "issue1507-document-operable-test.js",
            "issue1510-resigned-interviews-test.js", "issue1511-health-on-leave-test.js"})
    void 画面JSが権限に合わせて表示を変える(String script) throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process process = new ProcessBuilder("node", Paths.get("src/test/resources/js", script).toString())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    private static boolean nodeAvailable() {
        try {
            return new ProcessBuilder("node", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
