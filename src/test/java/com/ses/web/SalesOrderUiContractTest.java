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
        // 注文請DLは計数＋再発行印判定の専用経路を通す（正本直DLにしない。
        // PR #961 再review 中2）。
        assertTrue(js.contains("/api/sales-orders/${d.id}/acknowledgement-pdf/download"));
        assertFalse(js.contains("documents/${d.acknowledgementDocumentId}/download"));
        // 生成応答のPDFは自動保存しない（印なし原本が生成時と初回DLの2つ
        // 出回るため。顧客へ送るPDFは注文請DLから取得する。PR #961 再々review）。
        int generate = js.indexOf("function generateAckPdf");
        int nextFn = js.indexOf("\nfunction ", generate + 1);
        String generateFn = js.substring(generate, nextFn);
        assertFalse(generateFn.contains("a.download"));
        assertTrue(generateFn.contains("salesOrder.msg.ackIssued"));
        // 送信中はボタンを無効化し二重送信しない（PR #961 4回目review 低任意）。
        assertTrue(generateFn.contains("btn.disabled = true"));
        assertTrue(js.contains("generateAckPdf(d.id, ackBtn)"));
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
        assertTrue(html.contains("class=\"btn-close\" data-bs-dismiss=\"modal\""
                + " th:aria-label=\"#{common.close}\" aria-label=\"閉じる\""));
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

    @Test
    void 注文詳細モーダルの明細表はtableResponsiveでラップされ横スクロールできる() throws Exception {
        String js = resource("static/js/modules/sales-order.js");
        // #866: ラッパーが無いとモバイル幅で右端列が切れ「作業内容」が1文字折返しになる。
        // common.css の列数ティア（.table-responsive > table:has(...th:nth-child(9))）は
        // 直接の子であることが前提のため、間に要素を挟まない形を固定する。
        int wrap = js.indexOf("<div class=\"table-responsive\">\n            <table class=\"table table-sm table-bordered\">");
        assertTrue(wrap >= 0, "明細表は .table-responsive の直接の子として描画すること");
        String head = js.substring(wrap, js.indexOf("</thead>", wrap));
        assertTrue(head.split("<th>").length - 1 == 9, "明細表は9列（最小幅ティア1080px対象）");
        assertTrue(js.contains("html += `</tbody></table></div>`;"), "ラッパーを閉じること");
    }

    @Test
    void 同型のJS生成表もtableResponsiveでラップされている() throws Exception {
        // #866 横掃: モーダル/タブ内でJS生成される表は全てラップ済みであること。
        // payroll の従業員・明細一覧はテンプレート側コンテナが .table-responsive のため対象外。
        // 履歴の統一（#1085）で表は2つになった。全ての表がラップされていることまで固定する
        String gateJs = resource("static/js/modules/compliance-gate.js");
        assertTrue(countOccurrences(gateJs, "<div class=\"table-responsive\"><table") >= 2);
        assertTrue(countOccurrences(gateJs, "<table")
                == countOccurrences(gateJs, "<div class=\"table-responsive\"><table"),
                "compliance-gate.js の表は全て .table-responsive でラップすること");
        assertTrue(countOccurrences(resource("static/js/modules/engineer-change-requests.js"),
                "<div class=\"table-responsive\"><table") >= 2);
        for (String module : java.util.List.of("invoice", "organization", "payroll")) {
            assertTrue(resource("static/js/modules/" + module + ".js")
                    .contains("<div class=\"table-responsive\"><table"), module);
        }
        String payrollHtml = resource("templates/payroll/index.html");
        assertTrue(payrollHtml.contains("id=\"payrollEmployees\" class=\"table-responsive\""));
        assertTrue(payrollHtml.contains("id=\"payrollStatements\" class=\"table-responsive"));
    }

    @Test
    void 注文作成ボタンは絞り込みformの外の見出し右にありスマホでも最初から見える() throws Exception {
        // #940: #searchForm 内にあると、スマホ幅で絞り込みパネルが折りたたまれ
        // （common.css が data-filter-collapsed="true" の #searchForm を display:none にする）
        // 開くまで主ボタンが画面のどこにも出ない。見積画面と同じく見出し右へ置く。
        String html = resource("templates/sales-order/list.html");
        String js = resource("static/js/modules/sales-order.js");

        String button = "<button type=\"button\" id=\"btnNewSalesOrder\""
                + " class=\"btn btn-primary btn-sm text-nowrap\""
                + " th:text=\"#{salesOrder.btn.new}\">注文作成</button>";
        assertTrue(html.contains(button),
                "主ボタンは青（btn-primary、#925）・id・文言キーを原文のまま維持すること");
        assertTrue(countOccurrences(html, "id=\"btnNewSalesOrder\"") == 1,
                "注文作成ボタンは1つだけであること（form 内に残さない）");

        int heading = html.indexOf("d-flex justify-content-between align-items-center flex-wrap gap-2 mb-4");
        int title = html.indexOf("#{salesOrder.title}", heading);
        int create = html.indexOf("id=\"btnNewSalesOrder\"");
        int searchForm = html.indexOf("<form id=\"searchForm\"");
        int searchFormEnd = html.indexOf("</form>", searchForm);
        assertTrue(heading >= 0 && title > heading && create > title,
                "注文作成ボタンは見出し行の中でタイトルより後（右側、主ボタン一番右）にあること");
        assertTrue(searchForm > create,
                "注文作成ボタンは絞り込み form より前（form の外）にあること");

        String form = html.substring(searchForm, searchFormEnd);
        assertFalse(form.contains("btnNewSalesOrder"),
                "折りたたまれる #searchForm の中に注文作成ボタンを置かないこと");
        assertTrue(form.contains("id=\"btnSearchSalesOrder\""),
                "検索ボタンは絞り込み form 内に残すこと");
        assertTrue(js.contains("document.getElementById('btnNewSalesOrder')"
                        + ".addEventListener('click', () => openSalesOrderModal());"),
                "移設後も既存のクリック配線（id 経由）がそのまま効くこと");
    }

    private int countOccurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    private String resource(String path) throws Exception {
        try (var input = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException(path + " が見つかりません");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
