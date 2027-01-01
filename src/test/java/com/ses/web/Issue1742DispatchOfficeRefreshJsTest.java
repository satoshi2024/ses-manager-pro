package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1742 の事業所の選択肢の取り直しと未選択の案内を、実ファイルを Node で動かして確認する。
 */
class Issue1742DispatchOfficeRefreshJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/issue1742-dispatch-office-refresh-test.js");

    @Test
    void 事業所を変えたらほかのタブの選択肢も変わり未選択なら案内する() throws Exception {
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

    private static boolean nodeAvailable() {
        try {
            return new ProcessBuilder("node", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
