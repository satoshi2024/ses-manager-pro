package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #325 承認待ちの見積は一覧・モーダルとも編集操作を出さないことの回帰テスト。 */
class QuotationIssue325UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 承認待ちはバッジ表示で状態申請と削除を出さない() throws Exception {
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("q.approvalPending", "quotation.badge.approvalPending",
                "approvalPending ? []", "q.status === '下書き' && !approvalPending",
                "q.status === '受注' && !approvalPending");
    }

    @Test
    void 承認待ちモーダルは閲覧のみで保存と備考追記を出さない() throws Exception {
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("const isReadOnly = isTerminal || !!(q && q.approvalPending)",
                "el.disabled = isReadOnly", "el.readOnly = isReadOnly",
                "appendSection.style.display = isTerminal ? 'block' : 'none'");
    }
}
