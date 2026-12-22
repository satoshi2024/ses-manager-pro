package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #919・#920・#921・#925: ボタンの並び規約 O1〜O3 と一覧主ボタンの色統一の守衛。
 *
 * <ul>
 *   <li>O1: 見出し右は補助ボタンが左、主ボタンが一番右（#919）</li>
 *   <li>O3: 行操作は詳細 → 編集 → 削除（#920）</li>
 *   <li>O2: ダイアログはキャンセルが左・主ボタンが右で、キャンセルを必ず置く（#921）</li>
 *   <li>一覧の主ボタン（登録・作成）は青（btn-primary）に統一する（#925）</li>
 * </ul>
 *
 * <p>実際の描画位置はブラウザ検証が必要なため、ここではテンプレート／JS 上の
 * 出現順とクラスという土台の契約だけを固定する。</p>
 */
class Issue919To925ButtonOrderColorContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** a が b より前に現れること（どちらも存在すること込み）。 */
    private static void assertBefore(String content, String a, String b) {
        int ia = content.indexOf(a);
        int ib = content.indexOf(b);
        assertThat(ia).as("存在すること: %s", a).isGreaterThanOrEqualTo(0);
        assertThat(ib).as("存在すること: %s", b).isGreaterThanOrEqualTo(0);
        assertThat(ia).as("%s が %s より前にあること", a, b).isLessThan(ib);
    }

    @Test
    void 見出し右は補助が左で主ボタンが一番右_919() throws IOException {
        // /todo: すべて既読（補助）→ 新規タスク（主）
        String todo = read("templates/todo/list.html");
        assertBefore(todo, "todo.btn.mark_all_read", "todo.task.btn.new");

        // /approval/routes: 承認受信箱へ戻る・責任者等（補助）→ 承認ルート登録（主）
        String routes = read("templates/approval/routes.html");
        assertBefore(routes, "approval.inbox.link", "approval.routes.tools");
        assertBefore(routes, "approval.routes.tools", "approvalRouteCreateCollapse");
    }

    @Test
    void 行操作は詳細から編集の順_920() throws IOException {
        // BP会社管理: 詳細（目）→ 編集（鉛筆）
        String bpCompany = read("static/js/modules/bp-company.js");
        assertBefore(bpCompany, "common.detail", "openBpCompanyEditModal(${c.id})");

        // 外部要員在庫: 要員詳細 → 編集 → 要員化（要員詳細と要員化は排他表示）
        String bpAvailability = read("static/js/modules/bp-availability.js");
        assertBefore(bpAvailability, "bpAvailability.action.engineerDetail", "editBpa(${row.id})");
        assertBefore(bpAvailability, "editBpa(${row.id})", "promoteBpa(${row.id})");
    }

    @Test
    void ダイアログはキャンセル左で主ボタン右_921() throws IOException {
        // Swal 確認ダイアログ（/todo の取消確認など全画面）は共通ラッパーで
        // reverseButtons を既定にし、キャンセル左・主ボタン右にする
        String common = read("static/js/common.js");
        assertThat(common).contains("reverseButtons: true");

        // ポータル管理「組織を作成」は Bootstrap モーダル化し、
        // 見出し帯・×・入力枠を持ち、フッターはキャンセル → 確定する
        String portalAdmin = read("templates/portal-admin/list.html");
        assertThat(portalAdmin).contains("id=\"orgCreateModal\"");
        String orgModal = portalAdmin.substring(portalAdmin.indexOf("id=\"orgCreateModal\""));
        assertBefore(orgModal, "modal-header", "orgCreateType");
        assertBefore(orgModal, "common.cancel", "orgCreateConfirmButton");
        assertThat(read("static/js/modules/portal-admin.js")).doesNotContain("swal-org-type");

        // キャンセルが無かったモーダル（経営レポート・マイ資格・資格マスタ等）は
        // キャンセル（左）→ 主ボタン（右）
        String reports = read("templates/management-reports/index.html");
        assertBefore(reports, "common.cancel", "save-report-template");
        assertBefore(reports.substring(reports.indexOf("report-version-modal")),
                "common.cancel", "save-report-version");
        String myCert = read("templates/my/certification-learning-skill-gap.html");
        assertBefore(myCert, "common.cancel", "submitMyCertificationApply()");
        assertBefore(myCert.substring(myCert.indexOf("my-plan-modal")),
                "common.cancel", "submitMyPlan()");
        String certGap = read("templates/certification-learning-skill-gap/list.html");
        assertBefore(certGap, "common.cancel", "saveCertificationMaster()");
        assertBefore(certGap.substring(certGap.indexOf("cert-gap-course-modal")),
                "common.cancel", "saveTrainingCourse()");

        // 同型横掃: ポータル（BP・顧客）と会計ジョブモーダルも閉じるが左
        String portalBp = read("templates/portal/bp/index.html");
        assertBefore(portalBp, "portal.close", "availabilitySaveButton");
        String portalCustomer = read("templates/portal/customer/index.html");
        assertBefore(portalCustomer, "portal.close", "rejectButton");
        assertBefore(portalCustomer, "rejectButton", "acceptButton");
        assertBefore(portalCustomer.substring(portalCustomer.indexOf("invoiceSaveButton") - 600),
                "portal.close", "invoiceSaveButton");
        String accounting = read("templates/accounting/integration.html");
        assertBefore(accounting.substring(accounting.indexOf("btnModalRetry") - 600),
                "accounting.btn.close", "btnModalRetry");
    }

    @Test
    void 一覧の主ボタンは青に統一_925() throws IOException {
        // 緑（案件）・ティール（顧客／リード／商機／組織／ユーザー）の
        // 見出し右の登録・作成ボタンを btn-primary に統一する
        assertThat(read("templates/project/list.html"))
                .contains("class=\"btn btn-primary shadow-sm\" id=\"project-new-button\"");
        assertThat(read("templates/customer/list.html"))
                .contains("id=\"btn-new-customer\" class=\"btn btn-primary shadow-sm\"");
        assertThat(read("templates/crm/leads.html"))
                .contains("class=\"btn btn-primary\" onclick=\"openLeadModal()\"");
        assertThat(read("templates/crm/opportunities.html"))
                .contains("class=\"btn btn-primary\" onclick=\"openOpportunityModal()\"");
        assertThat(read("templates/organization/list.html"))
                .contains("id=\"newOrganizationButton\" class=\"btn btn-primary shadow-sm\"");
        assertThat(read("templates/user/list.html"))
                .contains("class=\"btn btn-primary shadow-sm\" data-bs-toggle=\"modal\" data-bs-target=\"#userModal\"");
        // 同型横掃: 顧客詳細の活動記録追加・隔離ファイルの全て再検査（見出し右の主ボタン）
        assertThat(read("templates/customer/detail.html"))
                .contains("class=\"btn btn-primary shadow-sm\" data-bs-toggle=\"modal\" data-bs-target=\"#activityModal\"");
        assertThat(read("templates/file-quarantine/list.html"))
                .contains("id=\"rescanAll\" class=\"btn btn-primary\"");
    }
}
