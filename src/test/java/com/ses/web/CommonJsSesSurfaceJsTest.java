package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PR #1424 第4回レビュー高1の回帰テスト。
 * 実際の common.js を Node で読み込み、画面JS・テンプレートが呼ぶ SES.* が
 * すべて存在することを確認する（SES を差し替えるテストでは
 * common.js から共通関数が消えても気付けなかったため）。
 */
class CommonJsSesSurfaceJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/common-js-ses-surface-test.js");

    @Test
    void screenJsSesReferencesExistInCommonJs() throws Exception {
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
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
