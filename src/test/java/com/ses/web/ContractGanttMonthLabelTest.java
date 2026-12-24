package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 契約ガントMonth表示の月ラベル位置・初期スクロール先の検査（#1168）。
 *
 * <p>実体は Node.js スクリプト {@code src/test/resources/js/contract-gantt-label-test.js} で、
 * contract-gantt.js の純関数を直接呼ぶ。Node.js がPATHに無い環境では自動skipし、
 * CI（環境変数 {@code CI=true}）では必須とする（AutocompleteSuggestMatchTestと同じ扱い）。
 */
class ContractGanttMonthLabelTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/contract-gantt-label-test.js");

    @Test
    void monthLabelsFollowCalendarAndInitialScrollIsPeriodOrToday() throws IOException, InterruptedException {
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では ガント検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため ガント検査をskipします");
        }
        assertTrue(Files.isRegularFile(SCRIPT), "検査スクリプトが見つかりません: " + SCRIPT);

        Process p = new ProcessBuilder("node", SCRIPT.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(p.getInputStream().readAllBytes());
        boolean finished = p.waitFor(120, TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
            throw new AssertionError("ガント検査がタイムアウトしました");
        }
        assertEquals(0, p.exitValue(), "ガントの月ラベル位置・初期スクロール先が期待どおりではありません:\n" + output);
    }

    private static boolean nodeAvailable() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
