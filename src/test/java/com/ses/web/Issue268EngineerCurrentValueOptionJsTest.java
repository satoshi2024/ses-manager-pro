package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 所属組織・原価部門の現在値が選択肢に無い要員の編集保存で値がNULLに消えないこと（#268）の
 * Node 実行級回帰テスト。実JSを vm で読み込んで実行し、現在値optionの補完・選択肢の
 * 非同期読込後の再適用・新規表示時のクリア・保存送信内容を確認する
 * （文字列の存在確認だけでは送信形の不具合を見逃すため）。
 */
class Issue268EngineerCurrentValueOptionJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/issue268-engineer-current-value-option-test.js");

    @Test
    void jsBehavior() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では #268 JS検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため #268 JS検査をskipします");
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
