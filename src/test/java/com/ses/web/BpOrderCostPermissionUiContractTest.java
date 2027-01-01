package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #868: 原価閲覧権限（contract.cost.view）が無い利用者には、契約詳細の
 * BP注文書「注文書を発行」「PDFダウンロード」ボタンを出さない契約。
 * サーバ側の403（BpOrderApiController）は維持し、画面表示を権限へ揃える。
 */
class BpOrderCostPermissionUiContractTest {

    private String js() throws Exception {
        return Files.readString(
                Path.of("src/main/resources/static/js/modules/contract-compliance.js"));
    }

    @Test
    void 発行ボタンは原価閲覧権限が無いと非表示で有効化もしない() throws Exception {
        String js = js();
        assertTrue(js.contains("detail.canViewCost === true"),
                "detail API の canViewCost で判定すること");
        assertTrue(js.contains("$('#cd-bp-order-issue-btn').addClass('d-none').prop('disabled', true)"),
                "権限が無ければ発行ボタンを非表示・無効化すること");
        // 有効化は原価閲覧権限と契約の登録の権限（#1776）で決める。canEdit（営業は false）を条件にしない（#1016）
        assertTrue(js.contains("if (canViewCost() && (SES.action?.can('contract.create') ?? true)) {\n"
                + "            $('#cd-bp-order-issue-btn').prop('disabled', false);"));
    }

    @Test
    void pdfボタンは原価閲覧権限があるときだけ描画する() throws Exception {
        String js = js();
        int guard = js.indexOf("(canViewCost()");
        int button = js.indexOf("ContractCompliance.downloadBpOrderPdf(");
        assertTrue(guard >= 0 && button > guard,
                "PDFダウンロードボタンは canViewCost の内側でだけ描画すること");
    }

    @Test
    void ボタン非表示だけに頼らずモーダルと取得も権限で止める() throws Exception {
        String js = js();
        for (String fn : java.util.List.of("downloadBpOrderPdf", "openBpOrderModal", "issueBpOrder")) {
            int start = js.indexOf("function " + fn + "(");
            assertTrue(start >= 0, fn);
            String body = js.substring(start, Math.min(js.length(), start + 300));
            assertTrue(body.contains("if (!canViewCost()) return;"), fn);
        }
    }
}
