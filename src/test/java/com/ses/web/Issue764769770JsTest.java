package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #733 保存成功後の再描画でも紐付けのある要員に代理提出ボタンを出さないこと、
 * #764 読み取り専用・未変更の勤怠欄を離れても保存を送らないこと、
 * #769 承認の申請者・履歴の氏名はサーバーDTOの氏名を優先すること、
 * #770 未紐付けのマイ勤怠で説明と権限トーストが二重に出ないことを Node で固定する。
 */
class Issue764769770JsTest {

    private static final Path SCRIPT = Paths.get("src/test/resources/js/issue764-769-770-test.js");

    @Test
    void 読み取り専用欄と承認氏名と未紐付け表示() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では #764・#769・#770 検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため #764・#769・#770 検査をskipします");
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
