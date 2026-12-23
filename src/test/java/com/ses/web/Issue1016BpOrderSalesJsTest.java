package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 契約詳細のBP注文書欄のロール別表示（#1016）の Node 実行級回帰テスト。
 * 実JSを vm で読み込んで実行し、表示・活性・取得先を確認する
 * （文字列の存在確認だけでは表示条件の不具合を見逃すため）。
 */
class Issue1016BpOrderSalesJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/issue1016-bp-order-sales-test.js");

    @Test
    void jsBehavior() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では #1016 JS検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため #1016 JS検査をskipします");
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
