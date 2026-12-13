package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 旧データ（bpCompany 自由テキストのみ・bpCompanyId null）のBP要員空きを
 * 編集保存しても所属BP名称が黙って消えないことの Node 実行級回帰テスト。
 * 実JSを vm で読み込んで実行し、旧名称選択肢の表示・未変更時の未送信・
 * 明示クリア・候補読込前保存の送信内容を確認する。
 */
class BpAvailabilityLegacyCompanyJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/bp-availability-legacy-company-test.js");

    @Test
    void jsBehavior() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では BP要員空きJS検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため BP要員空きJS検査をskipします");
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
