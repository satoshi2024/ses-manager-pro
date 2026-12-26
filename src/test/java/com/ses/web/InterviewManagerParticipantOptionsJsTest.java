package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PR #1424 第3回レビュー中1: 候補者を見られないマネージャーが面談の予定を開いても
 * 権限エラーのトーストが出ず、新しい参加者行に「候補者」が出ないこと。
 * 既に候補者が入っている面談の編集行では候補者を残す。実物のJSを Node で動かす。
 */
class InterviewManagerParticipantOptionsJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/interview-manager-participant-options-test.js");

    @Test
    void managerOpensInterviewScreenWithoutForbiddenToast() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process p = new ProcessBuilder("node", SCRIPT.toString())
                .redirectErrorStream(true).directory(Paths.get(".").toFile()).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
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
