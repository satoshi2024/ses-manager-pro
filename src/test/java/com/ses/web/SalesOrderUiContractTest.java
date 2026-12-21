package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 注文画面の法人bindingとアクセシブルネームを静的契約として固定する。 */
class SalesOrderUiContractTest {

    @Test
    void legalEntity候補は専用autocompleteを使い組織unitIdを誤送信しない() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        assertTrue(js.contains("/api/autocomplete/legal-entities"));
        assertTrue(js.indexOf("/api/autocomplete/legal-entities")
                        != js.lastIndexOf("/api/autocomplete/legal-entities"),
                "見積プリセットと通常作成/編集の双方で法人候補をロードすること");
        assertFalse(js.contains("/api/organization-units/options"));
        assertTrue(js.contains("documents/${d.sourceDocumentId}/download"));
        assertTrue(js.contains("documents/${d.acknowledgementDocumentId}/download"));
        assertTrue(js.contains("/api/sales-orders/${id}/contract-drafts"),
                "契約化ボタンはSalesOrderApiControllerの確定routeを呼ぶこと");
        assertFalse(js.contains("/api/sales-orders/${id}/contracts"));
    }

    @Test
    void detailModalと動的明細とpaginationにaccessibleNameがある() throws Exception {
        String html = resource("templates/sales-order/list.html");
        String js = resource("static/js/modules/sales-order.js");
        assertTrue(html.contains("aria-labelledby=\"salesOrderDetailModalTitle\""));
        assertTrue(html.contains("id=\"salesOrderDetailModalTitle\""));
        assertTrue(html.contains("class=\"btn-close\" data-bs-dismiss=\"modal\" aria-label=\"閉じる\""));
        assertTrue(js.contains("aria-label=\"${label('salesOrder.modal.line.engineer')}\""));
        assertTrue(js.contains("common.page.prev"));
        assertTrue(js.contains("common.page.next"));
        assertTrue(js.contains("aria-hidden=\"true\""));
    }

    @Test
    void 検収書downloadは副作用のない確定GETrouteを使う() throws Exception {
        String js = resource("static/js/modules/acceptance.js");
        assertTrue(js.contains("/document/download"));
        assertFalse(js.contains("href=\"/api/acceptances/${r.id}/document\""));
    }


    @Test
    void 取消は終端状態のため確認ダイアログで確定したときだけ遷移する() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        int confirm = js.indexOf("salesOrder.cancelConfirm.title");
        int post = js.indexOf("SES.api.post(`/api/sales-orders/${id}/status`");
        assertTrue(confirm >= 0 && post > confirm, "取消の確認は状態遷移APIより前に行うこと");
        assertTrue(js.contains("if (status === '取消')"));
        assertTrue(js.contains("if (!result.isConfirmed) return;"));
    }


    @Test
    void 編集モーダルの見出しは詳細ではなく編集用キーを使う() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        assertTrue(js.contains("salesOrder.edit.title"));
        assertFalse(js.contains("t('salesOrder.detail.title', '注文編集')"),
                "編集見出しに詳細用キーを使うと「注文詳細」と表示される（#243）");
    }


    @Test
    void ページ送りは末尾側の省略記号と最終ページの無効な次へを表示する() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        assertTrue(js.contains("i === pageData.pages - 3 && pageData.current < pageData.pages - 4"),
                "1 2 3 … 11 12 13 のように末尾側にも省略記号を出すこと（#244）");
        assertTrue(js.contains("i === 4 && pageData.current > 5"), "先頭側の省略記号も維持すること");
        // 最終ページでも「次へ」を無効表示で残す（前へと対称）
        int next = js.lastIndexOf("common.page.next");
        assertTrue(next >= 0 && js.substring(next).contains("aria-disabled=\"true\""));
    }


    @Test
    void 編集ボタンは下書きのときだけ表示する() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        int guard = js.indexOf("if (d.status === '下書き') {\n            html += `<button type=\"button\" class=\"btn btn-sm btn-outline-secondary btn-edit-order\"");
        assertTrue(guard >= 0, "下書き以外では編集ボタンを出さないこと（#245）");
        assertTrue(js.contains("const editBtn = body.querySelector('.btn-edit-order');"),
                "ボタンが無い状態でもlistener登録で例外にならないこと");
    }

    @Test
    void 注文請書の新項目と明細作業内容期間の入力欄がある() throws Exception {
        String html = resource("templates/sales-order/list.html");
        String js = resource("static/js/modules/sales-order.js");
        for (String name : java.util.List.of("customerPoDate", "acknowledgedDate", "workLocation",
                "contractType", "settlementUnitMinutes", "settlementMethod")) {
            assertTrue(html.contains("name=\"" + name + "\""), name);
            assertTrue(js.contains(name), name);
        }
        for (String name : java.util.List.of("workDescription", "periodFrom", "periodTo")) {
            assertTrue(js.contains("name=\"" + name + "\""), name);
        }
        String customerHtml = resource("templates/customer/list.html");
        String customerJs = resource("static/js/modules/customer.js");
        assertTrue(customerHtml.contains("cust-basicContractName"));
        assertTrue(customerHtml.contains("cust-basicContractDate"));
        assertTrue(customerJs.contains("basicContractName"));
        assertTrue(customerJs.contains("basicContractDate"));
    }

    private String resource(String path) throws Exception {
        try (var input = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException(path + " が見つかりません");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
