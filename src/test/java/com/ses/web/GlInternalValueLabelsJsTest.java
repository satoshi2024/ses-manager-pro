package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1657 会計の設定・仕訳の種別・取込日時で内部の値がそのまま出ないことを Node で確認する。
 * #1698 仕訳帳PDF・CSVの種別、期の選択肢の状態、freee比較の区分、e-Tax行区分も同じ確認に含める。
 */
class GlInternalValueLabelsJsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/gl-internal-value-labels-test.js");

    @Test
    void 内部の値が日本語と各言語の表示名で出る() throws Exception {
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
