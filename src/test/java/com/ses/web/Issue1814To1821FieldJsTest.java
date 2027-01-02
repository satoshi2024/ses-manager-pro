package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** #1814〜#1821: 窓を閉じる・過去の日付の確認・入力の検査の Node 実行級テスト。 */
class Issue1814To1821FieldJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/issue1814-1821-field-test.js");

    @Test
    void 夜間の実機テストの不具合の画面部品() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では画面部品の検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため画面部品の検査をskipします");
        }
        Process p = new ProcessBuilder("node", SCRIPT.toString())
                .redirectErrorStream(true)
                .directory(Paths.get(".").toFile())
                .start();
        String out = new String(p.getInputStream().readAllBytes());
        int code = p.waitFor();
        assertEquals(0, code, out);
    }

    /** #1822: 許可が空の時は属性ごと出ないため、画面の部品は「属性が無い＝全て不可」と読む必要がある。 */
    @Test
    void 契約の許可が空の時は属性が出ない() throws Exception {
        String line = java.nio.file.Files.readAllLines(
                        Paths.get("src/main/resources/templates/contract/list.html"), java.nio.charset.StandardCharsets.UTF_8)
                .stream().filter(l -> l.contains("contract-write-permission")).findFirst().orElseThrow();
        org.thymeleaf.spring6.SpringTemplateEngine engine = new org.thymeleaf.spring6.SpringTemplateEngine();
        engine.setTemplateResolver(new org.thymeleaf.templateresolver.StringTemplateResolver());
        org.thymeleaf.context.Context context = new org.thymeleaf.context.Context();

        context.setVariable("contractWriteActions", java.util.List.of());
        String none = engine.process(line, context);
        assertTrue(none.contains("contract-write-permission") && !none.contains("data-actions"), none);

        context.setVariable("contractWriteActions", java.util.List.of("create", "update"));
        assertTrue(engine.process(line, context).contains("data-actions=\"create,update\""));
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
