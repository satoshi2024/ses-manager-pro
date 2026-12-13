package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PR #322 review 修正（取込・BP空き・資産領域）の Node 実行級回帰テスト。
 * 実JSを vm で読み込み、候補読込前/失敗時の確定・一時保存ガード、同名BP会社
 * 複数一致時の自動選択禁止、資産履歴要約の内部コード表示名化を確認する。
 */
class Pr322ReviewDomainJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/pr322-review-domain-test.js");

    @Test
    void jsBehavior() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では取込・資産JS検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため取込・資産JS検査をskipします");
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
