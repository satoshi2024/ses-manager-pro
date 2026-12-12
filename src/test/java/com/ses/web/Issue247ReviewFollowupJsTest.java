package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #247 事後レビュー指摘（見積削除対象・Toast未定義メソッド・Swal既定ボタン・
 * トースト抑止・通信断通知・未入力文言）の Node 実行級回帰テスト。
 * 実JSを vm で読み込んで実行し、Swal/Toast に渡る値を確認する
 * （文字列の存在確認だけでは #181 の不具合を見逃したため）。
 */
class Issue247ReviewFollowupJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/issue247-review-followup-test.js");

    @Test
    void reviewFollowupJsBehaviors() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では #247 JS検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため #247 JS検査をskipします");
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
