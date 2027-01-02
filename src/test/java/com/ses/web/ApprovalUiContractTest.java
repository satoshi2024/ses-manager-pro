package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** A1のdesktop/390px共通契約。実ブラウザ幅はDemoで確認し、markup回帰を自動化する。 */
class ApprovalUiContractTest {
    /** #1902: BP支払の税の保存は、画面を開いた時の版を送る。 */
    @Test
    void bpTaxModalSendsShownVersion() throws Exception {
        assertThat(read("static/js/modules/invoice.js")).contains(
                "dataset.version = bp.version != null ? String(bp.version) : ''",
                "version: shownVersion ? Number(shownVersion) : null");
    }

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
        // 基線既存の陳腐化（PR #663 本次起因ではない）: 32cdc91c0 で「再開を申請」から改名された
        // 現行文言（messages.properties の closing.btn.reopenRequest とテンプレート）に合わせる。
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
    void 一覧と詳細は申請種別と対象名を出し競合を成功にしない() throws Exception {
        // #617: 種別は対象種別で代用せず、対象は契約番号・要員名などを優先する。
        String js = read("static/js/modules/approval.js");
        assertThat(js).contains("r.requestTypeLabel", "r.targetLabel", "approvalRequestTypeLabel(data)",
                "approvalTargetDisplay(data)", "approvalUserDisplay(data.applicantId, data.applicantName)",
                "approvalFormatDateTime(data.requestedAt)");
        assertThat(js).doesNotContain("r.targetType || r.requestType", "data.targetType || data.requestType");
        // #769: 申請者・履歴の氏名はサーバーDTOの氏名を優先する（他組織・無効・退社者でも #ID にしない）。
        assertThat(js).contains("approvalUserDisplay(r.applicantId, r.applicantName)",
                "approvalUserDisplay(a.approverUserId, a.approverName)",
                "approvalUserDisplay(a.delegatedFrom, a.delegatedFromName)");
        for (String page : new String[] {"templates/approval/inbox.html", "templates/approval/requests.html"}) {
            assertThat(read(page)).contains("approval.create.requestType", "approval.table.type");
        }
        // #628: conflict は成功toastではなく、閉じるまで残るダイアログで未適用を伝える。
        assertThat(js).contains("result.status === 'conflict'", "approval.action.conflict",
                "承認対象が変更されたため適用されませんでした。申請者に再申請を依頼してください。");
        int conflictAt = js.indexOf("result.status === 'conflict'");
        int successAt = js.indexOf("SES.toast.success(SES.i18n.t('approval.action.done'");
        assertThat(conflictAt).isGreaterThanOrEqualTo(0);
        assertThat(successAt).isGreaterThan(conflictAt);
    }

    @Test
    void 受信箱に汎用JSONでの申請作成入口を出さない() throws Exception {
        // self review（高）: 種別・差分JSONを自由入力する作成モーダルが、専用画面の
        // 権限・業務検査を迂回する汎用APIへの入口になっていた。申請は対象業務の画面から。
        assertThat(read("templates/approval/inbox.html")).doesNotContain("approvalCreateModal");
        assertThat(read("static/js/modules/approval.js"))
                .doesNotContain("createApprovalRequest", "approvalCreateForm");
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

    @Test
    void 承認ルートはステップビルダーで作れて受信箱は自分の番と全体を切り替えられる() throws Exception {
        // #1138: JSON手書きではなく段・種類・相手（氏名選択）で作り、JSONは詳細設定に残す。
        String routesHtml = read("templates/approval/routes.html");
        String routesJs = read("static/js/modules/approval-routes.js");
        assertThat(routesHtml).contains("approvalStepBuilderRows", "approvalStepAdd",
                "approvalStepAddParallel", "#{approval.routes.stepBuilderHint}",
                "approvalStepLoadJson");
        assertThat(routesJs).contains("function initApprovalStepBuilder",
                "function syncApprovalStepsJson", "parallelGroup: stepNo",
                "/api/permission-groups", "approvalUserLabel(u)");
        // #1139: 受信箱は既定で自分の番のみ、全体表示へ切り替えられ、承認者が出る。
        String inboxHtml = read("templates/approval/inbox.html");
        String approvalJs = read("static/js/modules/approval.js");
        assertThat(inboxHtml).contains("approvalInboxScope", "#{approval.inbox.scopeMine}",
                "#{approval.inbox.scopeAll}", "#{approval.table.currentApprover}");
        assertThat(approvalJs).contains("currentApproverNames", "approval.inbox.myTurn",
                "approval.detail.notMyTurn");
    }

    private String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }

    /** #667: 英語表示でも対象種別・差分・履歴・ルートのステップ／責任者／見出しが日本語固定にならない。 */
    @Test
    void 承認画面の表示名は文言keyで引く() throws Exception {
        String js = read("static/js/modules/approval.js");
        String routes = read("static/js/modules/approval-routes.js");
        String html = read("templates/approval/routes.html");
        assertThat(js).contains("approval.targetType.MONTHLY_CLOSING", "approval.targetType.BP_BANK_ACCOUNT",
                "approval.diffValue.CLOSED", "approval.historyAction.withdraw", "approval.diff.changed",
                "approval.history.step", "approval.history.actor", "approval.history.delegatedFrom");
        assertThat(js).doesNotContain("APPROVAL_TARGET_LABELS", "APPROVAL_DIFF_VALUE_LABELS",
                "APPROVAL_ACTION_LABELS", ">変更</span>", "'ステップ '", "'担当者: '");
        assertThat(routes).contains("approval.approverType.ORGANIZATION_MANAGER",
                "approval.approverType.FINANCE_MANAGER", "approval.routes.stepLabel",
                "approval.routes.responsibilitiesEmpty", "routeApproverValueLabel(s)",
                "approvalRoleLabel(r.applicantRoleCondition)");
        assertThat(routes).doesNotContain("'ステップ' +", ">削除</button>", "toast.success('責任者割当てを登録しました')");
        assertThat(html).contains("#{approval.routes.tools}", "#{approval.routes.listTitle}",
                "#{approval.routes.listSubtitle}", "#{approval.routes.responsibilitySection}",
                "#{approval.routes.responsibilityType}", "#{approval.routes.type}",
                "#{approval.routes.user}", "#{approval.routes.period}", "#{approval.routes.targetRoute}",
                "#{approval.approverType.FINANCE_MANAGER}");
        assertThat(html).doesNotContain("<h2 class=\"h5 mb-0\">承認ルート一覧</h2>",
                "<h2 class=\"h5 mb-0\">承認責任者の割当て</h2>", "<label class=\"form-label\">対象ルート</label>");

        // 画面が引く表示名keyは4言語すべてにあり、英語は日本語のままになっていない
        java.util.Set<String> keys = new java.util.TreeSet<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("'(approval\\.(?:targetType|diffValue|historyAction|approverType)\\.[A-Za-z_]+)'")
                .matcher(js + routes);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        keys.addAll(java.util.List.of("approval.diff.changed", "approval.history.step",
                "approval.history.actor", "approval.history.delegate", "approval.history.delegatedFrom",
                "approval.routes.tools", "approval.routes.listTitle", "approval.routes.listSubtitle",
                "approval.routes.stepLabel", "approval.routes.responsibilitiesEmpty",
                "approval.routes.responsibilitySaved", "approval.requestTypeVariant.contractCancel",
                "approval.diffLabel.contractStatus", "approval.diffLabel.leaveType"));
        assertThat(keys).hasSizeGreaterThan(40);
        java.util.Map<String, java.util.Properties> bundles = new java.util.LinkedHashMap<>();
        for (String bundle : java.util.List.of("messages", "messages_en", "messages_ko", "messages_zh_CN")) {
            java.util.Properties properties = new java.util.Properties();
            try (var reader = new java.io.InputStreamReader(
                    getClass().getResourceAsStream("/" + bundle + ".properties"),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            bundles.put(bundle, properties);
            for (String key : keys) {
                assertThat(properties.getProperty(key)).as(bundle + ": " + key).isNotBlank();
            }
        }
        for (String key : keys) {
            assertThat(bundles.get("messages_en").getProperty(key))
                    .as(key).doesNotMatch(".*[\\u3040-\\u30ff\\u4e00-\\u9fff].*");
        }
    }

    /** #1524: 契約管理の画面名（稼働中）と承認画面・管理者手順書の表記を揃える。 */
    @Test
    void 承認画面の差分で稼動中は契約管理と同じ表示名へ変換する() throws Exception {
        String js = read("static/js/modules/approval.js");
        assertThat(js).contains("'稼動中': 'contract.status.active'");
        String guide = java.nio.file.Files.readString(
                java.nio.file.Path.of("docs/delivery/admin-guide.md"), StandardCharsets.UTF_8);
        assertThat(guide).contains("「稼働中」になります").doesNotContain("「稼動中」");
    }

    /** #1526: 承認画面の変更差分で、契約状態の4つすべてが契約管理と同じ文言keyへ変換される。 */
    @Test
    void 承認画面の差分で契約状態の4つすべてが文言keyへ変換される() throws Exception {
        String js = read("static/js/modules/approval.js");
        java.util.List<String> keys = java.util.List.of(
                "contract.status.preparing", "contract.status.active",
                "contract.status.ended", "contract.status.cancelled");
        assertThat(js).contains(
                "'準備中': 'contract.status.preparing'",
                "'稼動中': 'contract.status.active'",
                "'終了': 'contract.status.ended'",
                "'解約': 'contract.status.cancelled'");
        java.util.Map<String, java.util.Properties> bundles = new java.util.LinkedHashMap<>();
        for (String bundle : java.util.List.of("messages", "messages_en", "messages_ko", "messages_zh_CN")) {
            java.util.Properties properties = new java.util.Properties();
            try (var reader = new java.io.InputStreamReader(
                    getClass().getResourceAsStream("/" + bundle + ".properties"),
                    StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            bundles.put(bundle, properties);
            for (String key : keys) {
                assertThat(properties.getProperty(key)).as(bundle + ": " + key).isNotBlank();
            }
        }
        for (String key : keys) {
            assertThat(bundles.get("messages_en").getProperty(key))
                    .as(key).doesNotMatch(".*[\\u3040-\\u30ff\\u4e00-\\u9fff].*");
        }
    }
}
