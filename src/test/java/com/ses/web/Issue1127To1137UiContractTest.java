package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1127/#1128/#1135/#1136/#1137 の画面契約。
 * 日付窓の自動オープン、受注見積からの注文導線、領収書アップロード失敗の
 * 表示、差戻し経費の編集、同じ領収書の重複注意を固定する。
 */
class Issue1127To1137UiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void Swal日付窓は自動フォーカスでカレンダーを開かない() throws IOException {
        // #1127: input:'date' + inputValue の窓は開いた直後にSwalが自動フォーカスし、
        // カレンダーがOK/キャンセルを隠していた。共通ピッカー側で初回focusだけ抑止し、
        // クリック・下矢印では開けるままにする（全Swal日付窓に共通）。
        String js = read("static/js/date-picker.js");
        assertThat(js).contains("suppressInitialSwalFocus",
                "input.closest('.swal2-container')",
                "document.activeElement !== input",
                "e.key === 'ArrowDown'");
    }

    @Test
    void 受注した見積に注文を作る入口がある() throws IOException {
        // #1128: 承認待ちでない受注見積だけに /sales-order?quotationId= への入口を出す。
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("q.status === '受注' && !approvalPending",
                "/sales-order?quotationId=${q.id}",
                "quotation.btn.createSalesOrder");
        // 受け側（見積内容のプリセット）が残っていること
        assertThat(read("static/js/modules/sales-order.js"))
                .contains("params.get('quotationId')", "presetFromQuotation(quotationId)");
    }

    @Test
    void 領収書アップロード失敗は上限と理由を表示する() throws IOException {
        // #1135: 10MB超過は送信前に弾き、413・非JSON応答・通信失敗でも必ず知らせる。
        String js = read("static/js/modules/my-expenses.js");
        assertThat(js).contains("file.size > 10 * 1024 * 1024",
                "my.expense.receipt.tooLarge",
                "res.status === 413",
                "await res.text()");
        // 旧実装の「res.json()失敗を握り潰す」形に戻っていないこと
        assertThat(js).doesNotContain("}).then(res => res.json()).then(data => {\n"
                + "        document.getElementById('receipt-progress')");
    }

    @Test
    void 差戻し経費は編集と領収書差替えができる() throws IOException {
        // #1136: 差戻し（returned）に編集ボタンを出し、領収書の添付も止めない。
        // 学習計画費用は計画が正本のため編集を出さない。
        String js = read("static/js/modules/my-expenses.js");
        assertThat(js).contains(
                "row.approvalStatus === 'returned' && !row.learningPlanManaged",
                "data-action=\"edit\"");
        assertThat(js).contains("!['conflict', 'rejected', 'withdrawn'].includes(row.approvalStatus)");
        // サーバー側も差戻し編集を許し、申請中・承認申請の紐付けを保つ
        String service = read("../java/com/ses/service/expense/impl/ExpenseRequestServiceImpl.java");
        assertThat(service).contains("boolean returnedApproval = \"returned\".equals(approvalStatus)",
                "returnedApproval ? STATUS_APPLIED : STATUS_DRAFT");
    }

    @Test
    void 同じ領収書の重複は申請者と承認者に注意する() throws IOException {
        // #1137: 添付時・一覧（申請者）と承認snapshot（承認者）の両方に出す。止めはしない。
        String js = read("static/js/modules/my-expenses.js");
        assertThat(js).contains("receiptDuplicateCount",
                "my.expense.receipt.duplicateWarning", "SES.toast.warning");
        String adapter = read("../java/com/ses/service/impl/ExpenseRequestApprovalAdapter.java");
        assertThat(adapter).contains("receiptDuplicateCount",
                "同じ領収書が他の経費", "countDuplicateReceiptExpenses");
        String mapper = read("../java/com/ses/mapper/ExpenseRequestMapper.java");
        assertThat(mapper).contains("countDuplicateReceiptExpenses", "v.sha256 = #{sha256}");
    }

    @Test
    void 新規文言キーが4言語に揃う() throws IOException {
        List<String> keys = List.of("quotation.btn.createSalesOrder",
                "my.expense.receipt.tooLarge", "my.expense.receipt.duplicateWarning");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = read(bundle);
            for (String key : keys) {
                assertThat(text).as(bundle + " " + key).contains("\n" + key + "=");
            }
            // 重複警告の件数プレースホルダーは全言語で {0}
            assertThat(text).as(bundle).contains("my.expense.receipt.duplicateWarning=")
                    .contains("{0}");
        }
    }
}
