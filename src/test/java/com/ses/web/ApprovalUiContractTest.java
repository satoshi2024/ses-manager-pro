package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** A1のdesktop/390px共通契約。実ブラウザ幅はDemoで確認し、markup回帰を自動化する。 */
class ApprovalUiContractTest {
    @Test
    void inboxAndRequestPages_useResponsiveTableAndPageScript() throws Exception {
        for (String page : new String[]{"templates/approval/inbox.html", "templates/approval/requests.html"}) {
            String html = read(page);
            assertThat(html).contains("table-responsive", "approvalTable", "approval.js", "container-fluid");
        }
    }

    @Test
    void detailPage_containsMaskedDiffHistoryAndTargetNavigation() throws Exception {
        String html = read("templates/approval/detail.html");
        assertThat(html).contains("approvalDiffBody", "approvalHistory", "approvalTargetLink",
                "approvalExportLink", "approvalComment", "approval.js");
    }

    @Test
    void targetBusinessPages_useApprovalRequestPathsAndPendingCopy() throws Exception {
        String quotation = read("static/js/modules/quotation.js");
        assertThat(quotation).contains("/api/quotations/${id}/status", "createDraft: !!createDraft",
                "approval.requestSubmitted", "提出を申請", "受注を申請");

        String contract = read("static/js/modules/contract.js");
        String priceRevision = read("static/js/modules/contract-price-revision.js");
        assertThat(contract).contains("/api/contracts/' + id + '/status", "approval.requestSubmitted");
        assertThat(priceRevision).contains("/api/contracts/${contractId}/price-revisions",
                "approval.requestSubmitted");

        String invoice = read("static/js/modules/invoice.js");
        assertThat(invoice).contains("/api/invoices/${id}/status", "/api/invoices/${id}/void",
                "/api/invoices/bp-payments/${id}", "請求書送付", "取消を申請", "支払確定を申請",
                "approval.requestSubmitted");

        String closing = read("static/js/modules/monthly-closing.js");
        String closingPage = read("templates/monthly-closing/list.html");
        assertThat(closing).contains("/api/monthly-closing/confirm", "/api/monthly-closing/reopen",
                "approval.requestSubmitted");
        assertThat(closingPage).contains("締めを申請", "締め解除を申請");
    }

    @Test
    void detailActions_confirmBeforeSubmit() throws Exception {
        // #327: 承認・却下・差戻し・取下げ・再申請は確認ダイアログで確定したときだけAPIを呼ぶ。
        String js = read("static/js/modules/approval.js");
        assertThat(js).contains("Swal.fire", "approval.confirm.withdraw", "showCancelButton: true",
                "if (!result.isConfirmed) return;",
                "この申請を承認しますか？", "この申請を却下しますか？",
                "この申請を取り下げますか？");
        int confirmAt = js.indexOf("Swal.fire");
        int apiAt = js.indexOf("SES.api.post('/api/approval/requests/'");
        assertThat(confirmAt).isGreaterThanOrEqualTo(0);
        assertThat(apiAt).isGreaterThan(confirmAt);
    }

    @Test
    void routeAdministration_confirmsBeforeDeletingResponsibilityAndDelegation() throws Exception {
        // #532: 責任者・代理設定の削除は対象を示した確認ダイアログで確定したときだけDELETEを送り、成功トーストを出す。
        String js = read("static/js/modules/approval-routes.js");
        assertThat(js).contains("function confirmApprovalDelete", "showCancelButton: true",
                "approval.routes.responsibilityDeleteConfirm", "approval.routes.delegationDeleteConfirm",
                "approval.routes.responsibilityDeleted", "approval.routes.delegationDeleted");
        for (String[] pair : new String[][]{
                {"async function deleteApprovalResponsibility", "SES.api.delete('/api/approval/responsibilities/'"},
                {"async function deleteApprovalDelegation", "SES.api.delete('/api/approval/delegations/'"}}) {
            String body = js.substring(js.indexOf(pair[0]));
            int confirmAt = body.indexOf("if (!(await confirmApprovalDelete(text))) return;");
            int apiAt = body.indexOf(pair[1]);
            int toastAt = body.indexOf("SES.toast.success(");
            assertThat(confirmAt).as(pair[0] + " の確認").isGreaterThanOrEqualTo(0);
            assertThat(apiAt).as(pair[0] + " は確認の後にDELETEする").isGreaterThan(confirmAt);
            assertThat(toastAt).as(pair[0] + " は成功トーストを出す").isGreaterThan(apiAt);
        }
    }

    private String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
