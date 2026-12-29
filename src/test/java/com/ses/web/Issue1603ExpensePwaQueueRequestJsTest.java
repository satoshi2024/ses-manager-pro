package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * #1603（PR #1606 review 低1）: マイ経費の保存が SES.pwaQueue.request を実際に通ることを
 * Node で固定する。項目集合の文字列照合（Issue1603MyExpensePwaQueueKeysTest）だけでは
 * 保存動作を通らないため、実物の pwa-queue.js を読み込み、IndexedDB・fetch 等を
 * 代用品に差し替えて、オンライン新規（POST）・オンライン編集（PUT）・
 * オフライン保存→復帰後の同期で counterpartyName・hasInvoiceReg・invoiceRegNo が
 * 落ちないことを実行で確かめる。あわせて 409 競合時の画面 HTML（支払先・登録番号の
 * 違いが出て、同じ金額・日付・費目は出ないこと）も同じ script で確かめる
 * （PR #1606 第2回 review 低1）。
 */
class Issue1603ExpensePwaQueueRequestJsTest {

    private static final Path SCRIPT =
            Paths.get("src/test/resources/js/issue1603-expense-pwa-queue-request-test.js");

    @Test
    void マイ経費の保存がpwaQueueを通って3項目を送る() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では検査のための Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないため検査をskipします");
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
