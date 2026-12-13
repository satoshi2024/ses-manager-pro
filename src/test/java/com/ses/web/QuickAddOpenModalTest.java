package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** #320: ヘッダー「新規作成」が各一覧の登録モーダルを開く導線になっている。 */
class QuickAddOpenModalTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void ヘッダーの新規作成リンクがaction_new付きで各画面のモーダルを開く() throws Exception {
        String header = read("src/main/resources/templates/layout/header.html");
        assertThat(header).contains(
                "href=\"/engineer/list?action=new\"",
                "href=\"/project/list?action=new\"",
                "href=\"/customer/list?action=new\"",
                "href=\"/proposal/kanban?action=new\"",
                "href=\"/contract/list?action=new\"");

        assertThat(read("src/main/resources/static/js/modules/engineer.js"))
                .contains("consumeNewActionParam()", "engineerModal");
        assertThat(read("src/main/resources/static/js/modules/project.js"))
                .contains("consumeNewActionParam()", "openNewProject()", "projectModal");
        assertThat(read("src/main/resources/static/js/modules/customer.js"))
                .contains("consumeNewActionParam()", "editCustomer(null)");
        assertThat(read("src/main/resources/static/js/modules/proposal-kanban.js"))
                .contains("consumeNewActionParam()", "openNewProposalModal()");
        assertThat(read("src/main/resources/static/js/modules/contract.js"))
                .contains("consumeNewActionParam()", "openNewContract()");
    }

    @Test
    void action_newの消費は他のパラメータを保持し再読込で再び開かない() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process p = new ProcessBuilder("node", "src/test/resources/js/quick-add-new-action-test.js")
                .redirectErrorStream(true)
                .directory(Path.of(".").toFile())
                .start();
        String out = new String(p.getInputStream().readAllBytes());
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
