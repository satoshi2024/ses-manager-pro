package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 機能の開放の設定の入力と表示、開く操作の失敗の番号（ENT-FE-C3b の P3-6〜8、ENT-FE-C4）。実体は Node.js の script {@code src/test/resources/js/feature-enablement-setting-test.js}
 * で、{@code feature-enablement.js} の関数を原文から取り出して呼ぶ。{@link AutocompleteSuggestMatchTest} と同じく Node.js が必要で、CI では必須。
 */
class FeatureEnablementSettingScriptTest {

    private static final Path SCRIPT = Path.of("src/test/resources/js/feature-enablement-setting-test.js");

    @Test
    void 設定の入力と表示は値の種類に合い未設定に戻すのは印を付けた時だけ() throws IOException, InterruptedException {
        if ("true".equals(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では設定の入力の検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため設定の入力の検査をskipします");
        }
        assertTrue(Files.isRegularFile(SCRIPT), "検査スクリプトが見つかりません: " + SCRIPT);
        Process process = new ProcessBuilder("node", SCRIPT.toString()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("設定の入力の検査がタイムアウトしました");
        }
        assertEquals(0, process.exitValue(), "設定の入力と表示が期待どおりではありません:\n" + output);
    }

    private static boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            return false;
        }
    }
}
