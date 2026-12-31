package com.ses.web;

import com.ses.config.GlobalControllerAdvice;
import com.ses.controller.api.AiEvaluationApiController;
import com.ses.controller.page.AiEvaluationPageController;
import com.ses.controller.page.AiPageController;
import com.ses.service.MenuCacheService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.GetMapping;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ブラウザ実機監査で見つかった UI/サイドバー/プロファイル境界不具合の回帰テスト。
 */
@DisplayName("QA fixes UI & profile boundary contract tests")
class QaFixesUiContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("サイドバーのアイコン・人事労務グループ・業務表現統一が保たれている")
    void sidebarStructureAndCopy_areConsistent() throws Exception {
        String sidebar = read("templates/layout/sidebar.html");

        assertThat(sidebar).doesNotContain("承認route", "派遣コンプライアンスG2");
        assertThat(sidebar).contains("menu.section.hrDevelopment", "人事・育成");

        // 雇用勤怠管理・休暇管理・承認ルートにアイコンがあること
        int attendanceIdx = sidebar.indexOf("menu.attendanceManagement");
        int leaveIdx = sidebar.indexOf("menu.leaveManagement");
        assertThat(attendanceIdx).isPositive();
        assertThat(leaveIdx).isPositive();
        assertThat(sidebar.substring(Math.max(0, attendanceIdx - 120), attendanceIdx)).contains("bi-");
        assertThat(sidebar.substring(Math.max(0, leaveIdx - 120), leaveIdx)).contains("bi-");

        // #899: 経費・給与は 請求・精算、1on1・サーベイは 人事・育成 セクション配下に配置すること
        int billingIdx = sidebar.indexOf("menu.section.billing");
        int hrIdx = sidebar.indexOf("menu.section.hrDevelopment");
        int analyticsIdx = sidebar.indexOf("menu.section.analytics");
        assertThat(billingIdx).isPositive().isLessThan(hrIdx);
        assertThat(hrIdx).isLessThan(analyticsIdx);
        String billingBlock = sidebar.substring(billingIdx, hrIdx);
        assertThat(billingBlock).contains("/expenses", "/payroll");
        String hrBlock = sidebar.substring(hrIdx, analyticsIdx);
        assertThat(hrBlock).contains("/one-on-ones", "/surveys");

        String salesBlock = sidebar.substring(sidebar.indexOf("menu.section.sales"),
                sidebar.indexOf("menu.section.talent"));
        assertThat(salesBlock).doesNotContain("/expenses", "/one-on-ones", "/surveys", "/payroll");
    }

    @Test
    @DisplayName("提案モーダル見出しID・ToDoタイトル・検索連携・N+1回避契約が維持される")
    void uiTemplatesAndJsContracts_matchFixes() throws Exception {
        String kanbanHtml = read("templates/proposal/kanban.html");
        assertThat(kanbanHtml).contains("id=\"proposalModalLabel\"");

        String todoHtml = read("templates/todo/list.html");
        assertThat(todoHtml).contains("<title th:text=\"#{todo.title}\">");
        assertThat(todoHtml).doesNotContain("<title><span", " - SES Manager Pro</title>");

        String headerHtml = read("templates/layout/header.html");
        assertThat(headerHtml).contains("text-nowrap flex-shrink-0")
                .contains("notification.unreadCount")
                .doesNotContain("unread messages");

        String projectJs = read("static/js/modules/project.js");
        assertThat(projectJs).contains("/project/detail?id=", "Array.isArray(proj.skills)");

        String acceptanceJs = read("static/js/modules/acceptance.js");
        assertThat(acceptanceJs).contains("document.getElementById('acceptanceWorkMonth')")
                .contains("document.getElementById('searchForm').addEventListener('submit'")
                .doesNotContain("workMonthEl.addEventListener('change'");

        String commonJs = read("static/js/common.js");
        assertThat(commonJs).contains("pageRange: function")
                .contains("notification.unreadCount")
                .doesNotContain("unread messages");

        String gateJs = read("static/js/modules/compliance-gate.js");
        assertThat(gateJs).contains("付与権限:")
                .contains("gate-capability-details")
                .contains("canManageExternalReview", "canVerify", "canManageActive", "canViewEventHistory")
                .doesNotContain("capabilities: ${active");

        String customerDetailHtml = read("templates/customer/detail.html");
        assertThat(customerDetailHtml).contains("bg-tertiary rounded border border-theme")
                .doesNotContain("bg-dark rounded border border-secondary");

        String assetAccountsJs = read("static/js/modules/asset-accounts.js");
        assertThat(assetAccountsJs).contains("text-nowrap btn-confirm-revoke");

        String ganttHtml = read("templates/contract/gantt.html");
        assertThat(ganttHtml).contains("id=\"btn-reload-gantt\"")
                .contains("id=\"gantt-sidebar\"")
                .contains("text-nowrap");

        String dashboardHtml = read("templates/dashboard/index.html");
        assertThat(dashboardHtml).contains("col-xl-4")
                .doesNotContain("col-xl-3");

        String salesOrderJs = read("static/js/modules/sales-order.js");
        assertThat(salesOrderJs).contains("status-success", "status-danger", "btn-open-detail");

        String auditLogJs = read("static/js/modules/audit-log.js");
        assertThat(auditLogJs).contains("formatAuditDateTime", "confirmationSourceLabel")
                .doesNotContain("bg-info border-info text-dark");

        String inventoryJs = read("static/js/modules/asset-inventory.js");
        assertThat(inventoryJs).contains("assetStatusLabel", "runStatusLabel")
                .doesNotContain("DISCREPANCY (差異あり)");

        String dashboardJs = read("static/js/modules/dashboard.js");
        // #810: text-wrap だとスマホ幅で単語途中改行の縦長カプセルになるため text-nowrap に変更
        // （表側は内部スクロールで吸収する。#757 の方式は廃止）。
        assertThat(dashboardJs).contains("btn-outline-info text-nowrap rounded-pill px-2 py-1")
                .doesNotContain("btn-outline-info border-0");

        String messagesProps = read("messages.properties");
        assertThat(messagesProps).contains("salesPerf.activeContractCount=稼働中契約数")
                .contains("notification.unreadCount=")
                .contains("cpp.document.preview=透かし付きプレビュー")
                .doesNotContain("confidential", "承認route");

        // Round 5 UI 一貫性・レイアウト・文言修正契約
        String workRecordHtml = read("templates/work-record/list.html");
        String workRecordJs = read("static/js/modules/work-record.js");
        assertThat(workRecordHtml).contains("common.actions");
        assertThat(workRecordJs).contains("colspan=\"9\"", "renderWorkRecordActions", "actions-cell-")
                .doesNotContain("btn-success py-0 px-1", "btn-warning py-0 px-1");

        String quotationJs = read("static/js/modules/quotation.js");
        assertThat(quotationJs).contains("quotationStatusBadge", "btn-outline-info", "btn-outline-danger", "text-end text-nowrap")
                .doesNotContain("text-right", "btn-sm btn-info", "btn-sm btn-danger");

        for (String approvalPage : new String[]{"templates/approval/inbox.html", "templates/approval/requests.html"}) {
            assertThat(read(approvalPage)).contains("card-footer d-flex justify-content-between align-items-center d-none");
        }
        assertThat(read("static/js/modules/approval.js")).contains("footer.addClass('d-none')", "footer.removeClass('d-none')");

        String invoiceJs = read("static/js/modules/invoice.js");
        assertThat(invoiceJs).contains("invoiceStatusBadge", "invoice.btn.voidRequest", "invoice.btn.bpConfirmPaymentRequest",
                        "invoice.btn.bpChangePaymentRequest", "text-end text-nowrap")
                .doesNotContain("text-right", "SES.i18n.t('approval.request'", "btn-sm btn-info", "btn-sm btn-primary", "btn-sm btn-danger");

        assertThat(read("templates/one-on-ones/index.html")).doesNotContain("confidential");
        assertThat(read("static/js/modules/one-on-one-management.js")).doesNotContain("confidential");

        String surveyJs = read("static/js/modules/survey-management.js");
        assertThat(surveyJs).contains("surveyStatusBadge", "survey-state-btn", "survey.questionType.scale1_5");

        String crmLeadsJs = read("static/js/modules/crm-leads.js");
        assertThat(crmLeadsJs).contains("lead-actions d-flex flex-wrap", "btn-outline-primary", "addClass('d-none')")
                .doesNotContain("btn-sm btn-info");

        assertThat(commonJs).contains("notification-item-unread", "notification-items-scroll")
                .doesNotContain("bg-secondary bg-opacity-50");

        String approvalNotificationJava = Files.readString(
                Path.of("src/main/java/com/ses/service/approval/ApprovalNotificationService.java"),
                StandardCharsets.UTF_8);
        assertThat(approvalNotificationJava).contains("notification.title.APPROVAL_CONFIG_GAP").doesNotContain("承認route");

        // Round 6 UI・i18n・審美回帰契約
        assertThat(commonJs).contains("Array.isArray(args[0])", "formatDateTime");
        assertThat(read("static/css/common.css")).contains(":not(.form-control):not(.form-select):not(textarea):not(input)");
        assertThat(read("static/js/modules/expense-management.js"))
                .contains("SES.pagination.infoText(", "btn-outline-success text-nowrap")
                .doesNotContain("SES.i18n.t('common.pageInfo'");
        assertThat(read("static/js/modules/my-expenses.js"))
                .contains("SES.pagination.infoText(")
                .doesNotContain("SES.i18n.t('common.pageInfo'");
        assertThat(messagesProps)
                .contains("attendance.reopen=再オープン", "portalAdmin.tab.sessions=セッション",
                        "portalAdmin.users.email=メールアドレス", "document.status.archived=アーカイブ済")
                .doesNotContain("attendance.reopen=再open", "portalAdmin.tab.sessions=session", "portalAdmin.users.email=email");
        assertThat(workRecordJs).contains("min(820px, 94vw)", "max-height: 55vh");
        assertThat(read("templates/analytics/staffing-heatmap.html")).contains("th:first-child", "D: 需要FTE / S: 供給FTE / BC: 待機原価",
                "#{staffing.heatmap.legendUnits}");
        // #437: 凡例・セル内ラベルは表示言語に追随する（日本語ハードコードに戻さない）
        assertThat(read("static/js/modules/staffing-heatmap.js"))
                .contains("staffing.heatmap.shortfall", "staffing.heatmap.gap", "staffing.heatmap.surplus")
                .doesNotContain("'不足 '", "'差 '", "' / 余 '");
        assertThat(read("static/js/modules/staffing-scenario.js")).contains("window.__saaSaving = false", "syncPairToMulti");
        assertThat(read("static/js/modules/engineer-change-requests.js")).contains(".replace(/\\.change$/, '')", "status-badge");
        assertThat(surveyJs).contains("scrollIntoView", "aggregate-card");
        assertThat(read("static/js/modules/reconciliation.js"))
                .contains("reconciliation.score", "align-top")
                .doesNotContain("badge bg-dark border border-secondary ms-1\">score ");
        assertThat(read("static/js/modules/todo.js"))
                .contains("bg-body-secondary text-body border", "btn-outline-success text-nowrap")
                .doesNotContain("badge bg-dark border border-secondary text-light");
        assertThat(inventoryJs).contains("bg-body-secondary text-body border").doesNotContain("<span class=\"badge bg-dark\">");

        // Round 7 取込・ステータス絞込み回帰契約
        assertThat(read("templates/resume-ingestion/list.html"))
                .contains("value=\"取込待ち\"", "value=\"抽出中\"", "value=\"要確認\"",
                        "value=\"確定済\"", "value=\"却下\"", "value=\"失敗\"");
        assertThat(read("templates/resume-ingestion/review.html"))
                .contains("value=\"男性\"", "value=\"女性\"", "value=\"ネイティブ\"", "value=\"正社員\"");
        for (String ingestionJsPath : new String[]{
                "static/js/modules/resume-ingestion.js",
                "static/js/modules/project-ingestion.js",
                "static/js/modules/bp-availability-ingestion.js"}) {
            assertThat(read(ingestionJsPath)).contains("hasInProgress", "row.errorMessage", "3000");
        }
        assertThat(read("templates/bp-availability/list.html"))
                .contains("value=\"未確認\"", "value=\"提案可能\"", "value=\"失効\"", "value=\"要員化済\"", "value=\"却下\"");
        for (String approvalPage : new String[]{"templates/approval/inbox.html", "templates/approval/requests.html"}) {
            assertThat(read(approvalPage))
                    .contains("id=\"approvalStatus\"", "value=\"withdrawn\"", "value=\"conflict\"");
        }
        assertThat(read("static/js/modules/approval.js")).doesNotContain(".finally(").contains(".always(");
        assertThat(read("templates/invoice/list.html"))
                .contains("id=\"invoiceStatusFilter\"", "id=\"bpPaymentStatusFilter\"",
                        "value=\"未送付\"", "value=\"送付済\"", "value=\"一部入金\"", "value=\"入金済\"",
                        "value=\"未払\"", "value=\"支払済\"");
        assertThat(read("templates/todo/list.html"))
                .contains("id=\"taskStatusFilter\"", "value=\"NOT_STARTED\"", "value=\"IN_PROGRESS\"",
                        "value=\"COMPLETED\"", "value=\"CANCELLED\"",
                        // #435: 件名検索・優先度・担当者・期限超過の絞り込みと多言語化
                        "id=\"taskKeywordFilter\"", "id=\"taskPriorityFilter\"", "id=\"taskAssigneeFilter\"",
                        "id=\"taskOverdueFilter\"", "#{todo.task.tab.tasks}", "#{todo.task.col.title}");
        assertThat(read("static/js/modules/todo.js"))
                .contains("params.keyword", "params.priority", "params.assigneeUserId", "params.overdue",
                        "todo.task.status.notStarted", "todo.task.msg.created");

        // 一覧フィルターは選択変更で自動検索せず、絞り込み/検索ボタン押下時のみ検索する
        assertThat(read("static/js/modules/resume-ingestion.js")).doesNotContain("$('#filterStatus').on('change'");
        assertThat(read("static/js/modules/project-ingestion.js")).doesNotContain("$('#filterStatus').on('change'");
        assertThat(read("static/js/modules/bp-availability-ingestion.js")).doesNotContain("$('#filterStatus').on('change'");
        assertThat(read("static/js/modules/bp-availability.js")).doesNotContain("$('#filterStatus').on('change'");
        assertThat(read("static/js/modules/approval.js")).doesNotContain("$('#approvalStatus').on('change'");
        assertThat(read("static/js/modules/todo.js"))
                .doesNotContain("addEventListener('change', () => loadTasks");
        assertThat(read("templates/work-record/list.html")).doesNotContain("id=\"workMonth\" onchange=")
                .doesNotContain("id=\"workRecordStatus\" onchange=");
        assertThat(read("static/js/modules/attendance-management.js")).doesNotContain("month.addEventListener('change', loadDiscrepancy)");

        assertThat(read("templates/invoice/list.html")).contains("id=\"btnSearchInvoice\"", "id=\"btnSearchBpPayment\"");
        assertThat(read("static/js/modules/invoice.js"))
                .doesNotContain("getElementById('billingMonth').addEventListener('change'")
                .doesNotContain("getElementById('invoiceStatusFilter')?.addEventListener('change'")
                .doesNotContain("getElementById('filterOverdue').addEventListener('change'")
                .doesNotContain("getElementById('bpWorkMonth').addEventListener('change'")
                .doesNotContain("getElementById('bpPaymentStatusFilter')?.addEventListener('change'")
                .contains("getElementById('searchForm')?.addEventListener('submit'");

        assertThat(read("templates/accounting/integration.html")).contains("id=\"btnSearchJobs\"", "id=\"btnSearchMappings\"");
        assertThat(read("static/js/modules/accounting-integration.js"))
                .doesNotContain("$('#jobStatusFilter, #jobTypeFilter').on('change'")
                .doesNotContain("$('#mappingConnSelect, #mappingTypeFilter').on('change'")
                .contains("$('#searchForm').on('submit'", "$('#btnSearchMappings').on('click'");

        // 遷移先の無い通知も、ベルから1件ずつ既読にできること（PR #1015 review）。
        assertThat(read("static/js/common.js")).contains("notification-mark-read\" data-id=", "find('.notification-mark-read').on('click'");

        assertThat(read("templates/asset/accounts.html")).contains("id=\"btnFilterAccounts\"");
        assertThat(read("static/js/modules/asset-accounts.js"))
                .doesNotContain("$('#filterSystemSelect, #filterStatusSelect').on('change'")
                .contains("$('#btnFilterAccounts').on('click'");
    }

    @Test
    @DisplayName("全Thymeleafテンプレートに生の\\uXXXXエスケープが残っていないこと")
    void allTemplates_containNoLiteralUnicodeEscapes() throws Exception {
        java.util.regex.Pattern unicodeEscape = java.util.regex.Pattern.compile("\\\\u[0-9a-fA-F]{4}");
        Path templatesRoot = RESOURCES.resolve("templates");
        List<String> offending = new java.util.ArrayList<>();
        try (var stream = Files.walk(templatesRoot)) {
            for (Path p : stream.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".html")).toList()) {
                String content = Files.readString(p, StandardCharsets.UTF_8);
                if (unicodeEscape.matcher(content).find()) {
                    offending.add(templatesRoot.relativize(p).toString());
                }
            }
        }
        assertThat(offending).as("HTML属性・本文に生 \\uXXXX が含まれるテンプレート").isEmpty();
    }

    @Test
    @DisplayName("AI評価ページとメニューは API と同じく test/dev 限定であり prod では隠される")
    void aiEvaluation_isRestrictedToTestAndDevLikeApi() {
        Profile apiProfile = AiEvaluationApiController.class.getAnnotation(Profile.class);
        Profile pageProfile = AiEvaluationPageController.class.getAnnotation(Profile.class);
        assertThat(apiProfile).isNotNull();
        assertThat(pageProfile).isNotNull();
        assertThat(pageProfile.value()).containsExactlyInAnyOrder(apiProfile.value());

        boolean aiPageHasEvaluation = Arrays.stream(AiPageController.class.getDeclaredMethods())
                .anyMatch(m -> m.isAnnotationPresent(GetMapping.class)
                        && Arrays.asList(m.getAnnotation(GetMapping.class).value()).contains("/evaluation"));
        assertThat(aiPageHasEvaluation).isFalse();

        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        MenuCacheService menuCacheService = mock(MenuCacheService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCacheService);
        when(menuCacheService.getAllMenus()).thenReturn(java.util.stream.Stream.of("dashboard", "ai-evaluation", "engineer")
                .map(key -> {
                    com.ses.entity.Menu menu = new com.ses.entity.Menu();
                    menu.setMenuKey(key);
                    menu.setPathPrefix("/" + key);
                    menu.setApiPrefix("/api/dashboard");
                    return menu;
                }).toList());

        com.ses.service.security.AuthorizationService authorizationService =
                mock(com.ses.service.security.AuthorizationService.class);
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
        ObjectProvider<com.ses.service.security.AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider));
        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");
        ReflectionTestUtils.setField(advice, "environment", prodEnv);

        UsernamePasswordAuthenticationToken adminAuth = new UsernamePasswordAuthenticationToken(
                "daily-admin2", "pw", List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        List<String> prodMenus = advice.allowedMenus(adminAuth, new MockHttpServletRequest());
        assertThat(prodMenus).contains("dashboard", "engineer").doesNotContain("ai-evaluation");

        // 新規ルートもサイドバーでアクティブ化されること
        assertThat(advice.currentNavKey(new MockHttpServletRequest("GET", "/copilot/chat"))).isEqualTo("/copilot");
        assertThat(advice.currentNavKey(new MockHttpServletRequest("GET", "/security/settings"))).isEqualTo("/security");
    }


    @Test
    @DisplayName("#219 候補者氏名検索のプレースホルダーは氏名のみを示す（スキルは別欄）")
    void candidateSearchPlaceholder_matchesNameOnlySearch() throws Exception {
        String ja = read("messages.properties");
        assertThat(ja).contains("candidate.search.placeholder=氏名で検索");
        assertThat(ja).doesNotContain("candidate.search.placeholder=氏名・スキルで検索");
        // スキル概要欄が別にあることが前提
        assertThat(read("templates/candidate/list.html")).contains("id=\"searchSkill\"");
    }


    @Test
    @DisplayName("#220 候補者編集時はモーダル見出し・ボタンが編集用文言になる")
    void candidateModalTitle_switchesForEdit() throws Exception {
        assertThat(read("templates/candidate/list.html"))
                .contains("id=\"candidateModalTitle\"", "id=\"candidateSaveLabel\"");
        assertThat(read("static/js/modules/candidate.js"))
                .contains("'candidate.edit'", "'common.update'", "candidateModalTitle");
    }


    @Test
    @DisplayName("#221 エンジニアとして登録ボタンは入社ステージのみ表示する")
    void candidateConvertButton_onlyForHiredStage() throws Exception {
        String js = read("static/js/modules/candidate.js");
        assertThat(js).contains("$('#btn-convert-engineer').toggleClass('d-none', !(c.currentStage === '入社'");
        assertThat(js).doesNotContain("(c.currentStage === '入社' || c.currentStage === '内定') && !c.convertedEngineerId) {\n        $('#btn-convert-engineer')");
    }


    @Test
    @DisplayName("#222 候補者保存は送信中にボタンを無効化し二重送信を防ぐ")
    void candidateSave_preventsDoubleSubmit() throws Exception {
        String html = read("templates/candidate/list.html");
        assertThat(html).contains("id=\"candidateSaveBtn\"");
        // 保存ボタンは1つだけ（#220のラベル切替と#222の無効化が同じボタンに効くこと。
        // 入れ子buttonの取り残しで2つ並ぶ回帰を防ぐ）。
        assertThat(html.split("onclick=\"saveCandidate\\(\\)\"", -1)).hasSize(2);
        assertThat(html).contains("id=\"candidateSaveBtn\" class=\"btn btn-primary bg-gradient-blue border-0 shadow-sm px-4\" onclick=\"saveCandidate()\"");
        String js = read("static/js/modules/candidate.js");
        assertThat(js).contains("if (candidateSaving) return;")
                .contains("$('#candidateSaveBtn').prop('disabled', true)")
                .contains("candidateSaving = false;");
    }


    @Test
    @DisplayName("#223 候補者変換の遷移URLに氏名・スキル概要を載せない")
    void candidateConversionPrefill_doesNotPutPiiInUrl() throws Exception {
        String candidateJs = read("static/js/modules/candidate.js");
        String engineerJs = read("static/js/modules/engineer.js");
        assertThat(candidateJs).doesNotContain("prefillName", "prefillSkillSummary");
        assertThat(engineerJs).doesNotContain("prefillName", "prefillSkillSummary")
                .contains("/convert-to-engineer");
    }


    @Test
    @DisplayName("#225 請求・支払画面は tab=bp-payment と invoiceId の遷移を受け付ける")
    void invoiceDeepLink_opensBpPaymentTabAndReminderModal() throws Exception {
        String js = read("static/js/modules/invoice.js");
        assertThat(js).contains("urlParams.get('tab')", "urlParams.get('invoiceId')",
                "getElementById('bpWorkMonth')", "getElementById('bp-payment-tab')",
                "loadBpPayments();", "openReminderModal(data.data.id, data.data.invoiceNo)");
    }


    @Test
    @DisplayName("#226 月次締めの申請ボタンは何を申請するか分かる文言にする")
    void monthlyClosingButtons_nameTheRequest() throws Exception {
        String html = read("templates/monthly-closing/list.html");
        assertThat(html).contains("#{closing.btn.confirmRequest}", "#{closing.btn.reopenRequest}")
                .doesNotContain("#{approval.request}");
        assertThat(read("messages.properties"))
                .contains("closing.btn.confirmRequest=締めを申請", "closing.btn.reopenRequest=締め解除を申請");
    }


    @Test
    @DisplayName("#227 休暇管理は再表示成功でエラーを消しサーバーの理由を表示する")
    void leaveManagement_clearsErrorOnSuccessAndShowsServerMessage() throws Exception {
        String js = read("static/js/modules/leave-management.js");
        // サーバーの理由は SES.errorText が Error.message・文字列をそのまま返すことで表示される（#1673）。
        assertThat(js).contains("clearError();\n            render(data.data || []);",
                "SES.errorText(error, t('leave.error', '休暇の処理に失敗しました'))",
                "read() が投げる Error にはサーバーの理由が入っているため、そのまま表示する（#227）");
    }


    @Test
    @DisplayName("#228 休暇残数は分そのままではなく日数と時間で表示する")
    void leaveBalance_showsDaysAndHours() throws Exception {
        String js = read("static/js/modules/leave-management.js");
        assertThat(js).contains("formatBalance(b.balanceMinutes)", "mins / 480", "(mins / 60).toFixed(1)")
                .doesNotContain("b.balanceMinutes : 0");
    }


    @Test
    @DisplayName("#229 休暇申請0件の月は空表示メッセージを出す")
    void leaveManagement_showsEmptyMessage() throws Exception {
        assertThat(read("static/js/modules/leave-management.js"))
                .contains("leave.empty", "colspan=\"7\"");
        assertThat(read("messages.properties")).contains("leave.empty=該当する休暇申請はありません");
    }


    @Test
    @DisplayName("#231 システム設定の説明文に開発用の記述を残さない")
    void systemConfigDescriptions_useBusinessWording() throws Exception {
        String migration = Files.readString(
                Path.of("src/main/resources/db/migration/V213__system_config_description_wording.sql"),
                StandardCharsets.UTF_8);
        // 新しい説明文（SET側）に開発用語が無いこと。旧文はWHERE側の照合にだけ残る。
        for (String line : migration.lines().filter(l -> l.startsWith("SET description")).toList()) {
            assertThat(line).doesNotContain("S15", "design §", "calculator", "G6", "segment", "version", "user", "provider", "バッチ");
        }
        assertThat(migration).contains("経費の会計連携の方法", "匿名性を守るため", "休暇残数の管理方法",
                "ポータル利用規約の現在の版", "資金不足の警告で先読みする月数");
    }

    @Test
    @DisplayName("#798: 候補者変換の紐付けは非同期前に候補者IDを退避し失敗を通知する")
    void candidateConversionLink_capturesCandidateIdBeforeAsync() throws Exception {
        String engineerJs = read("static/js/modules/engineer.js");
        assertThat(engineerJs).contains("const targetCandidateId = prefillCandidateId;");
        assertThat(engineerJs).contains("encodeURIComponent(targetCandidateId) + '/converted-engineer'");
        assertThat(engineerJs).doesNotContain("'/api/candidates/' + prefillCandidateId");
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
