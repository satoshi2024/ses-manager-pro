package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1672: 同期エラー（ERROR）になった下書きが、画面遷移後も復元の入口から
 * 再認証して理由・内容を見て破棄できることを、実物の pwa-queue.js を
 * Node で実行して固定する（勤怠・経費の両種別）。
 */
class Issue1672PwaErrorRestoreJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/issue1672-pwa-error-restore-test.js");

    @Test
    void 同期エラーの下書きが画面遷移後も復元できる() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため検査をskipします");
        }
        Process p = new ProcessBuilder("node", SCRIPT.toString())
                .redirectErrorStream(true)
                .directory(Paths.get(".").toFile())
                .start();
        String out = new String(p.getInputStream().readAllBytes());
        int code = p.waitFor();
        assertEquals(0, code, out);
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
