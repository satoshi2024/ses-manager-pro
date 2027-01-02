package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #899 左ナビ・ヘッダー再編の契約テスト。
 * 項目の増減なし（68項目。#986・#987 で2項目を足して71項目）・並び順・「よく使う」のロール条件・
 * ヘッダー右上の並びとアカウントメニューの集約を固定する。
 * どのロールに何が見えるか（sec:authorize / menu key 条件）は変えない前提。
 */
@DisplayName("#899 左ナビ・ヘッダー再編契約")
class SidebarHeaderLayout899Test {

    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    /** #899「今の項目の一覧」68項目の href 集合。 */
    private static final Set<String> EXPECTED_HREFS = Set.of(
            "/copilot/chat", "/dashboard", "/dispatch-management",
            "/my/timesheet", "/my/attendance", "/my/leave", "/my/dashboard", "/my/profile", "/my/treatment-statements",
            "/my/payroll", "/my/expenses", "/my/certification-learning-skill-gap",
            "/my/interviews", "/my/one-on-ones", "/my/surveys", "/my/lifecycle", "/my/assets", "/profile/health",
            "/interview/list", "/labor-contract-deadlines", "/health", "/health/checkups",
            "/health/doctor-interviews", "/health/stress-checks",
            "/engineer/list", "/lifecycle", "/asset/list", "/certification-learning-skill-gap",
            "/customer/list", "/crm/leads", "/crm/opportunities", "/project/list",
            "/project-ingestion", "/candidate/list", "/resume-ingestion",
            "/bp-availability/list", "/bp-availability-ingestion", "/bp-company/list",
            "/proposal/kanban", "/quotation", "/sales-order", "/acceptance",
            "/contract/list", "/contract-document", "/document/list", "/work-record",
            "/work-record/attendance", "/work-record/overtime-agreements", "/leave", "/approval/inbox", "/approval/routes",
            "/engineer-change-requests", "/invoice", "/reconciliation", "/expenses",
            "/one-on-ones", "/surveys", "/payroll", "/analytics", "/sales-performance",
            "/management-reports", "/monthly-closing", "/compliance", "/todo",
            "/ai/matching", "/ai/evaluation", "/email/template/list", "/organization",
            "/management-accounting", "/accounting/integration", "/compliance-gate",
            "/general-ledger/entries", "/general-ledger/books", "/general-ledger/bank-statements",
            "/general-ledger/comparison", "/general-ledger/switch", "/general-ledger/fixed-assets", "/general-ledger/year-end",
            "/general-ledger/etax", "/general-ledger/eltax", "/general-ledger/closing", "/general-ledger/documents",
            "/general-ledger/settings", "/portal-admin", "/user/list", "/work-calendar", "/system-config",
            "/system-config/issuer-profile", "/file-quarantine", "/audit-log", "/privacy/holds",
            "/document/disposal", "/privacy/policies");

    private record NavItem(String href, String attrs) {
    }

    private List<NavItem> navItems(String sidebar) {
        List<NavItem> items = new ArrayList<>();
        Matcher m = Pattern.compile("<li\\b([^>]*)>(.*?)</li>", Pattern.DOTALL).matcher(sidebar);
        while (m.find()) {
            Matcher href = Pattern.compile("th:href=\"@\\{([^}]*)}\"").matcher(m.group(2));
            if (href.find()) {
                items.add(new NavItem(href.group(1), m.group(1)));
            }
        }
        return items;
    }

    @Test
    @DisplayName("左ナビ項目は93件（#1574 で正式な帳簿への切り替え1件、#1580 でeLTAX・地方税の申告1件、#1536 で人事・育成の自分の健康を外し要員向けのみ、#1566 で会計帳簿4件、#1573 で銀行明細1件、#1574 でfreeeとの比較1件、#1575/#1576 で固定資産・決算2件、#1579 で書類・調査用出力1件追加）、「よく使う」は重ね出し11件だけ")
    void navItemsAreUnchanged71() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<NavItem> all = navItems(sidebar);
        List<NavItem> base = all.stream()
                .filter(i -> !i.attrs().contains("data-nav-favorite")).toList();
        List<NavItem> favorites = all.stream()
                .filter(i -> i.attrs().contains("data-nav-favorite")).toList();

        assertThat(base).hasSize(93);
        assertThat(new TreeSet<>(base.stream().map(NavItem::href).toList()))
                .isEqualTo(new TreeSet<>(EXPECTED_HREFS));
        // 営業4件・マネージャー3件（#1536で承認を外す）・HR4件。管理者・要員には出さない条件が付く
        assertThat(favorites).hasSize(11);
        assertThat(favorites).allSatisfy(i ->
                assertThat(i.attrs()).contains("!hasRole('管理者')"));
        assertThat(sidebar).contains("menu.section.favorites");
    }

    @Test
    @DisplayName("見出しと項目の並びが仕事の流れ順になっている")
    void navOrderFollowsWorkflow() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<String> order = List.of(
                "/dashboard", "/my/dashboard", "/todo", "/approval/inbox", "/approval/routes",
                "menu.section.favorites",
                "menu.section.myDaily", "/my/timesheet", "/my/attendance", "/my/leave", "/my/expenses",
                "menu.section.myInfo", "/my/payroll", "/my/profile", "/my/certification-learning-skill-gap", "/my/treatment-statements", "/profile/health", "/my/assets",
                "menu.section.myProcedures", "/my/interviews", "/my/one-on-ones", "/my/surveys", "/my/lifecycle",
                "menu.section.sales", "/project/list", "/proposal/kanban", "/interview/list", "/ai/matching",
                "/project-ingestion", "/customer/list", "/crm/opportunities", "/crm/leads",
                "menu.section.talent", "/engineer/list", "/bp-availability/list",
                "/bp-availability-ingestion", "/bp-company/list", "/candidate/list", "/resume-ingestion",
                "menu.section.contract", "/quotation", "/sales-order", "/contract/list",
                "/contract-document", "/compliance-gate", "/document/list", "/document/disposal",
                "menu.section.workAttendance", "/work-record", "/work-record/attendance", "/work-record/overtime-agreements", "/leave", "/acceptance",
                "/engineer-change-requests",
                "menu.section.billing", "/invoice", "/reconciliation", "/expenses",
                "/monthly-closing", "/payroll", "/accounting/integration",
                "menu.section.generalLedger", "menu.gl.group.daily", "/general-ledger/entries", "/general-ledger/books",
                "/general-ledger/bank-statements", "menu.gl.group.monthly", "/general-ledger/closing",
                "/general-ledger/fixed-assets", "/general-ledger/year-end", "menu.gl.group.filing",
                "/general-ledger/etax", "/general-ledger/eltax", "/general-ledger/documents", "/general-ledger/settings",
                "menu.gl.group.migration", "/general-ledger/comparison", "/general-ledger/switch",
                "menu.section.hrDevelopment", "/lifecycle", "/labor-contract-deadlines", "/certification-learning-skill-gap", "/one-on-ones", "/surveys",
                "/health", "/health/checkups", "/health/doctor-interviews", "/health/stress-checks",
                "/asset/list",
                "menu.section.analytics", "/analytics", "/sales-performance",
                "/management-accounting", "/management-reports", "/compliance",
                "/ai/evaluation", "/copilot/chat",
                "menu.section.adminSettings", "/user/list", "/organization", "/portal-admin",
                "/work-calendar", "/email/template/list", "@{/system-config}", "/system-config/issuer-profile",
                "/file-quarantine", "/audit-log", "/privacy/holds", "/privacy/policies");
        int prev = -1;
        for (String token : order) {
            // 「よく使う」の重ね出しより後ろ（本来の場所）で探す
            int idx = sidebar.indexOf(token, prev + 1);
            assertThat(idx).as(token).isGreaterThan(prev);
            prev = idx;
        }
        // 表示名変更は AI機能 → AIマッチング のみ
        assertThat(sidebar).contains("AIマッチング").doesNotContain("AI機能");
        // 左ナビ下のアカウント欄は廃止
        assertThat(sidebar).doesNotContain("sidebar-footer");
    }

    @Test
    @DisplayName("見出しは畳めて、今の画面の見出しだけ開く")
    void sectionsAreCollapsible() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        // 要員3 + 通常9（会計帳簿を含む） = 12見出し
        assertThat(countOccurrences(sidebar, "data-bs-toggle=\"collapse\"")).isEqualTo(12);
        assertThat(countOccurrences(sidebar, "sidebar-section-toggle")).isEqualTo(12);
        assertThat(sidebar).contains("aria-controls=\"nav-section-sales\"")
                .contains("th:attr=\"aria-expanded=${currentNavKey == '/project'")
                .contains("id=\"nav-section-billing\"");
    }

    @Test
    @DisplayName("ヘッダー右上は通信状態・検索・新規作成・通知・アバターの順で、アカウントは1か所")
    void headerOrderAndAccountMenu() throws IOException {
        String header = read("templates/layout/header.html");
        List<String> order = List.of(
                "id=\"pwa-status\"", "id=\"global-search-btn\"", "id=\"quickAddDropdown\"",
                "id=\"notificationDropdown\"", "id=\"profileDropdown\"");
        int prev = -1;
        for (String token : order) {
            int idx = header.indexOf(token);
            assertThat(idx).as(token).isGreaterThan(prev);
            prev = idx;
        }
        // 日時・言語/テーマの単独ボタンはヘッダーから消える
        assertThat(header).doesNotContain("header-datetime", "languageDropdown");
        // アカウントメニューに集約（JS が使う id は残す）
        assertThat(header).contains(
                "id=\"open-password-modal\"", "securitySettingsAvailable",
                "header.account.language", "header.account.display",
                "id=\"theme-toggle-btn\"", "id=\"theme-icon-light\"", "id=\"theme-icon-dark\"",
                "currentRoleName", "@{/logout}", "menu.logout");
        // 言語は4つとも今の行き先のまま
        assertThat(countOccurrences(header, "langSwitchBase")).isEqualTo(4);
        // 通知・新規作成・検索の表示条件は今のまま
        assertThat(header).contains("sec:authorize=\"!hasRole('要員')\"")
                .contains("allowedMenus.contains('engineer')");
    }


    /** 各項目の可視条件（sec:authorize|th:if）。#899 前後で不変であることの固定（本人の面談予定は要員のみ）。 */
    private static final Map<String, String> EXPECTED_CONDITIONS = Map.ofEntries(
            Map.entry("/dashboard", "|${allowedMenus != null and allowedMenus.contains('dashboard')}"),
            Map.entry("/my/dashboard", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myDashboard')}"),
            Map.entry("/todo", "|${allowedMenus != null and allowedMenus.contains('todo')}"),
            Map.entry("/approval/inbox", "|${allowedMenus != null and allowedMenus.contains('approval')}"),
            Map.entry("/approval/routes", "hasRole('管理者')|${allowedMenus != null and allowedMenus.contains('approval')}"),
            Map.entry("/my/timesheet", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('my-timesheet')}"),
            Map.entry("/my/attendance", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('my-timesheet')}"),
            Map.entry("/my/leave", "hasAnyRole('要員', '営業', 'HR', 'マネージャー')|${allowedMenus != null and allowedMenus.contains('myLeave')}"),
            Map.entry("/my/expenses", "hasAnyRole('要員', '営業', 'HR', 'マネージャー')|${allowedMenus != null and allowedMenus.contains('myExpenses')}"),
            Map.entry("/my/payroll", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myPayroll')}"),
            Map.entry("/my/profile", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myProfile')}"),
            Map.entry("/my/treatment-statements", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myTreatmentStatements')}"),
            Map.entry("/my/certification-learning-skill-gap", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myCertificationLearningGap')}"),
            Map.entry("/my/assets", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('my-assets')}"),
            Map.entry("/my/interviews", "hasRole('要員')|"),
            Map.entry("/my/one-on-ones", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myOneOnOnes')}"),
            Map.entry("/my/surveys", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('mySurveys')}"),
            Map.entry("/my/lifecycle", "hasRole('要員')|${allowedMenus != null and allowedMenus.contains('myLifecycle')}"),
            Map.entry("/project/list", "|${allowedMenus != null and allowedMenus.contains('project')}"),
            Map.entry("/proposal/kanban", "|${allowedMenus != null and allowedMenus.contains('proposal')}"),
            Map.entry("/ai/matching", "|${allowedMenus != null and allowedMenus.contains('ai')}"),
            Map.entry("/project-ingestion", "|${allowedMenus != null and allowedMenus.contains('project-ingestion')}"),
            Map.entry("/customer/list", "|${allowedMenus != null and allowedMenus.contains('customer')}"),
            Map.entry("/crm/opportunities", "|${allowedMenus != null and allowedMenus.contains('crm-opportunity')}"),
            Map.entry("/crm/leads", "|${allowedMenus != null and allowedMenus.contains('crm-lead')}"),
            Map.entry("/engineer/list", "|${allowedMenus != null and allowedMenus.contains('engineer')}"),
            Map.entry("/bp-availability/list", "|${allowedMenus != null and allowedMenus.contains('bp-availability')}"),
            Map.entry("/bp-availability-ingestion", "|${allowedMenus != null and allowedMenus.contains('bp-availability-ingestion')}"),
            Map.entry("/bp-company/list", "|${allowedMenus != null and allowedMenus.contains('bp-company')}"),
            Map.entry("/candidate/list", "|${allowedMenus != null and allowedMenus.contains('candidate')}"),
            Map.entry("/resume-ingestion", "|${allowedMenus != null and allowedMenus.contains('resume-ingestion')}"),
            Map.entry("/quotation", "|${allowedMenus != null and allowedMenus.contains('quotation')}"),
            Map.entry("/sales-order", "|${allowedMenus != null and allowedMenus.contains('sales-order')}"),
            Map.entry("/contract/list", "|${allowedMenus != null and allowedMenus.contains('contract')}"),
            Map.entry("/contract-document", "|${allowedMenus != null and allowedMenus.contains('contract-document')}"),
            Map.entry("/compliance-gate", "|${allowedMenus != null and allowedMenus.contains('compliance-gate')}"),
            Map.entry("/document/list", "|${allowedMenus != null and allowedMenus.contains('document-archive')}"),
            Map.entry("/document/disposal", "hasRole('管理者')|${allowedMenus != null and allowedMenus.contains('document-archive')}"),
            Map.entry("/privacy/policies", "|${allowedMenus != null and allowedMenus.contains('privacy-retention') and privacyPolicyMenuAllowed == true}"),
            Map.entry("/work-record", "|${allowedMenus != null and allowedMenus.contains('work-record')}"),
            Map.entry("/work-record/attendance", "hasAnyRole('管理者','HR','マネージャー')|${allowedMenus != null and allowedMenus.contains('work-record')}"),
            Map.entry("/work-record/overtime-agreements", "hasAnyRole('管理者','HR')|${allowedMenus != null and allowedMenus.contains('work-record')}"),
            Map.entry("/leave", "hasAnyRole('管理者','HR','マネージャー')|${allowedMenus != null and allowedMenus.contains('leaveManagement')}"),
            Map.entry("/acceptance", "|${allowedMenus != null and allowedMenus.contains('acceptance')}"),
            Map.entry("/engineer-change-requests", "|${allowedMenus != null and allowedMenus.contains('engineerChangeRequests')}"),
            Map.entry("/invoice", "|${allowedMenus != null and allowedMenus.contains('invoice')}"),
            Map.entry("/reconciliation", "|${allowedMenus != null and allowedMenus.contains('reconciliation')}"),
            Map.entry("/expenses", "|${allowedMenus != null and allowedMenus.contains('expenseManagement')}"),
            Map.entry("/monthly-closing", "|${allowedMenus != null and allowedMenus.contains('monthly-closing')}"),
            Map.entry("/payroll", "|${allowedMenus != null and allowedMenus.contains('payroll')}"),
            Map.entry("/accounting/integration", "|${allowedMenus != null and allowedMenus.contains('accounting-integration')}"),
            Map.entry("/general-ledger/entries", "|"),
            Map.entry("/general-ledger/books", "|"),
            Map.entry("/general-ledger/bank-statements", "|"),
            Map.entry("/general-ledger/comparison", "|"),
            Map.entry("/general-ledger/switch", "|"),
            Map.entry("/general-ledger/fixed-assets", "|"),
            Map.entry("/general-ledger/year-end", "|"),
            Map.entry("/general-ledger/etax", "|"),
            Map.entry("/general-ledger/eltax", "|"),
            Map.entry("/general-ledger/closing", "|"),
            Map.entry("/general-ledger/documents", "|"),
            Map.entry("/general-ledger/settings", "|"),
            Map.entry("/lifecycle", "|${allowedMenus != null and allowedMenus.contains('lifecycle')}"),
            Map.entry("/certification-learning-skill-gap", "|${allowedMenus != null and allowedMenus.contains('certification-learning-skill-gap')}"),
            Map.entry("/one-on-ones", "|${allowedMenus != null and allowedMenus.contains('oneOnOneManagement')}"),
            Map.entry("/surveys", "|${allowedMenus != null and allowedMenus.contains('surveyManagement')}"),
            Map.entry("/asset/list", "|${allowedMenus != null and allowedMenus.contains('asset-management')}"),
            Map.entry("/analytics", "|${allowedMenus != null and allowedMenus.contains('analytics')}"),
            Map.entry("/sales-performance", "|${allowedMenus != null and allowedMenus.contains('sales-performance')}"),
            Map.entry("/management-accounting", "|${allowedMenus != null and allowedMenus.contains('management-accounting')}"),
            Map.entry("/management-reports", "|${allowedMenus != null and allowedMenus.contains('management-report')}"),
            Map.entry("/compliance", "|${allowedMenus != null and allowedMenus.contains('compliance')}"),
            Map.entry("/dispatch-management", "|${allowedMenus != null and allowedMenus.contains('dispatch-management')}"),
            Map.entry("/ai/evaluation", "|${allowedMenus != null and allowedMenus.contains('ai-evaluation')}"),
            Map.entry("/copilot/chat", "|${allowedMenus != null and allowedMenus.contains('management-copilot')}"),
            Map.entry("/user/list", "|${allowedMenus != null and allowedMenus.contains('user')}"),
            Map.entry("/organization", "|${allowedMenus != null and allowedMenus.contains('organization')}"),
            Map.entry("/portal-admin", "|${allowedMenus != null and allowedMenus.contains('portal-admin')}"),
            Map.entry("/work-calendar", "|${allowedMenus != null and allowedMenus.contains('work-calendar')}"),
            Map.entry("/email/template/list", "|${allowedMenus != null and allowedMenus.contains('email')}"),
            Map.entry("/system-config", "|${allowedMenus != null and allowedMenus.contains('system-config')}"),
            Map.entry("/system-config/issuer-profile", "|${allowedMenus != null and allowedMenus.contains('system-config')}"),
            Map.entry("/file-quarantine", "|${allowedMenus != null and allowedMenus.contains('file-quarantine')}"),
            Map.entry("/audit-log", "|${allowedMenus != null and allowedMenus.contains('audit-log')}"),
            Map.entry("/privacy/holds", "|${allowedMenus != null and allowedMenus.contains('privacy-retention') and privacyHoldMenuAllowed == true}"),
            Map.entry("/interview/list", "|${allowedMenus != null and allowedMenus.contains('interview')}"),
            Map.entry("/labor-contract-deadlines", "|${allowedMenus != null and allowedMenus.contains('labor-contract-deadlines')}"),
            Map.entry("/health", "|${allowedMenus != null and allowedMenus.contains('health-worker')}"),
            Map.entry("/health/checkups", "|${allowedMenus != null and allowedMenus.contains('health-checkup')}"),
            Map.entry("/health/doctor-interviews", "|${allowedMenus != null and allowedMenus.contains('health-doctor-interview')}"),
            Map.entry("/health/stress-checks", "|${allowedMenus != null and allowedMenus.contains('health-stress-check')}"));

    @Test
    @DisplayName("93項目の可視条件（ロール・menu key）が変わっていない")
    void navItemConditionsAreUnchanged() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        Map<String, String> actual = navItems(sidebar).stream()
                .filter(i -> !i.attrs().contains("data-nav-favorite"))
                .collect(Collectors.toMap(NavItem::href, i -> {
                    Matcher sec = Pattern.compile("sec:authorize=\"([^\"]*)\"").matcher(i.attrs());
                    Matcher th = Pattern.compile("th:if=\"([^\"]*)\"").matcher(i.attrs());
                    return (sec.find() ? sec.group(1) : "") + "|" + (th.find() ? th.group(1) : "");
                }, (a, b) -> a + "\n" + b));
        // #1536: 自分の健康は要員の「自分の情報」のみ残し、制限セッション対応の条件を付ける
        assertThat(actual.remove("/profile/health"))
                .isEqualTo("hasRole('要員')|${profileHealthAvailable}");
        assertThat(actual).isEqualTo(EXPECTED_CONDITIONS);
    }

    @Test
    @DisplayName("よく使うは営業4件・マネージャー3件・HR4件で優先順位どおり、本来項目と同じ menu key 条件")
    void favoritesFollowRolePriority() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<NavItem> favorites = navItems(sidebar).stream()
                .filter(i -> i.attrs().contains("data-nav-favorite")).toList();
        assertThat(favorites.stream().map(NavItem::href).toList()).containsExactly(
                "/project/list", "/proposal/kanban", "/ai/matching", "/bp-availability/list",
                "/work-record", "/acceptance", "/monthly-closing",
                "/engineer/list", "/candidate/list", "/work-record", "/lifecycle");
        assertThat(favorites.subList(0, 4)).allSatisfy(i -> assertThat(i.attrs())
                .contains("hasRole('営業') and !hasRole('管理者')"));
        assertThat(favorites.subList(4, 7)).allSatisfy(i -> assertThat(i.attrs())
                .contains("hasRole('マネージャー') and !hasRole('管理者') and !hasRole('営業')"));
        assertThat(favorites.subList(7, 11)).allSatisfy(i -> assertThat(i.attrs())
                .contains("hasRole('HR') and !hasRole('管理者') and !hasRole('営業') and !hasRole('マネージャー')"));
        // 本来項目と同じ th:if（menu key 条件）
        Map<String, String> baseThIf = navItems(sidebar).stream()
                .filter(i -> !i.attrs().contains("data-nav-favorite"))
                .collect(Collectors.toMap(NavItem::href, i -> {
                    Matcher th = Pattern.compile("th:if=\"([^\"]*)\"").matcher(i.attrs());
                    return th.find() ? th.group(1) : "";
                }, (a, b) -> a));
        assertThat(favorites).allSatisfy(i -> {
            Matcher th = Pattern.compile("th:if=\"([^\"]*)\"").matcher(i.attrs());
            assertThat(th.find() ? th.group(1) : "").isEqualTo(baseThIf.get(i.href()));
        });
        // 0件なら見出しも出ない: よく使う各ブロックの外側 th:if が中身キーOR
        assertThat(sidebar).contains("menu.section.favorites");
        assertThat(countOccurrences(sidebar, "#{menu.section.favorites}")).isEqualTo(3);
    }

    @Test
    @DisplayName("collapse の対象 id・aria・開閉条件が対応している")
    void collapseTargetsCorrespond() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        Matcher toggles = Pattern.compile(
                "data-bs-target=\"#(nav-section-[a-z-]+)\" aria-controls=\"(nav-section-[a-z-]+)\""
                        + " aria-expanded=\"false\" th:attr=\"aria-expanded=\\$\\{([^}]*)}\"").matcher(sidebar);
        int count = 0;
        while (toggles.find()) {
            count++;
            assertThat(toggles.group(2)).isEqualTo(toggles.group(1));
            String condition = toggles.group(3);
            // 対応する collapse 本体の show 条件が aria-expanded と同じ式
            assertThat(sidebar).contains("id=\"" + toggles.group(1) + "\" th:classappend=\"${("
                    + condition + ") ? 'show' : ''}\"");
        }
        assertThat(count).isEqualTo(12);
    }

    @Test
    @DisplayName("アカウントメニュー内部の順序・言語・ログアウトと CSS 境界")
    void accountMenuInternalsAndCss() throws IOException {
        String header = read("templates/layout/header.html");
        String menu = header.substring(header.indexOf("account-menu"));
        List<String> order = List.of("currentRoleName", "id=\"open-password-modal\"",
                "securitySettingsAvailable", "header.account.language",
                "header.account.display", "id=\"theme-toggle-btn\"", "@{/logout}", "menu.logout");
        int prev = -1;
        for (String token : order) {
            int idx = menu.indexOf(token);
            assertThat(idx).as(token).isGreaterThan(prev);
            prev = idx;
        }
        for (String lang : List.of("'ja'", "'en'", "'zh-CN'", "'ko'")) {
            assertThat(header).contains("langSwitchBase} + " + lang);
        }
        assertThat(header).contains("th:action=\"@{/logout}\" method=\"post\"")
                .contains("_csrf.parameterName")
                .contains("data-bs-auto-close=\"outside\"");
        String css = read("static/css/common.css");
        assertThat(css).contains(".pwa-status[data-state=\"online\"]")
                .contains("width: 240px")
                .contains("@media (min-width: 992px)")
                .contains("@media (max-width: 767.98px)")
                .contains("width: 260px")
                .contains("[data-bs-theme=\"light\"] .dropdown-menu-dark .dropdown-item-text")
                // 矢印キー用の dropdown-item 併記でボタンの枠線・背景・文字色が消えないこと
                // （Bootstrap の .dropdown-item が .btn より後で勝つため変数で戻す）
                .contains(".top-header .account-menu .btn.dropdown-item {")
                .contains("border: var(--bs-btn-border-width) solid var(--bs-btn-border-color);")
                .contains("background-color: var(--bs-btn-bg) !important;")
                .contains(".top-header .account-menu .btn.dropdown-item:hover")
                .contains("background-color: var(--bs-btn-hover-bg) !important;")
                .contains(".top-header .account-language-row .btn.dropdown-item.active")
                .contains("background-color: var(--accent-blue) !important;")
                .contains("color: #fff !important;");
        // 言語4つ＋表示ボタンは矢印キー移動のため dropdown-item を併記する
        assertThat(countOccurrences(header, "btn-outline-secondary flex-fill text-nowrap dropdown-item"))
                .isEqualTo(4);
        assertThat(header).contains("justify-content-center gap-2 dropdown-item\" type=\"button\" id=\"theme-toggle-btn\"");
        // menu.ai はバンドル側も新名称（表示はバンドルが勝つ）
        assertThat(read("messages.properties")).contains("menu.ai=AIマッチング");
        assertThat(read("messages_en.properties")).contains("menu.ai=AI Matching");
        assertThat(read("messages_ko.properties")).contains("menu.ai=AI 매칭");
        assertThat(read("messages_zh_CN.properties")).contains("menu.ai=AI匹配");
    }

    private int countOccurrences(String text, String token) {
        int count = 0;
        for (int i = text.indexOf(token); i >= 0; i = text.indexOf(token, i + token.length())) {
            count++;
        }
        return count;
    }

    private String read(String relative) throws IOException {
        return Files.readString(RESOURCE_ROOT.resolve(relative));
    }
}
