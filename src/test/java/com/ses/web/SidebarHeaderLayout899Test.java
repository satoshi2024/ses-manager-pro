package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #899 左ナビ・ヘッダー再編の契約テスト。
 * 項目の増減なし（68項目）・並び順・「よく使う」のロール条件・
 * ヘッダー右上の並びとアカウントメニューの集約を固定する。
 * どのロールに何が見えるか（sec:authorize / menu key 条件）は変えない前提。
 */
@DisplayName("#899 左ナビ・ヘッダー再編契約")
class SidebarHeaderLayout899Test {

    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    /** #899「今の項目の一覧」68項目の href 集合。 */
    private static final Set<String> EXPECTED_HREFS = Set.of(
            "/copilot/chat", "/dashboard",
            "/my/timesheet", "/my/attendance", "/my/leave", "/my/dashboard", "/my/profile",
            "/my/payroll", "/my/expenses", "/my/certification-learning-skill-gap",
            "/my/one-on-ones", "/my/surveys", "/my/lifecycle", "/my/assets",
            "/engineer/list", "/lifecycle", "/asset/list", "/certification-learning-skill-gap",
            "/customer/list", "/crm/leads", "/crm/opportunities", "/project/list",
            "/project-ingestion", "/candidate/list", "/resume-ingestion",
            "/bp-availability/list", "/bp-availability-ingestion", "/bp-company/list",
            "/proposal/kanban", "/quotation", "/sales-order", "/acceptance",
            "/contract/list", "/contract-document", "/document/list", "/work-record",
            "/work-record/attendance", "/leave", "/approval/inbox", "/approval/routes",
            "/engineer-change-requests", "/invoice", "/reconciliation", "/expenses",
            "/one-on-ones", "/surveys", "/payroll", "/analytics", "/sales-performance",
            "/management-reports", "/monthly-closing", "/compliance", "/todo",
            "/ai/matching", "/ai/evaluation", "/email/template/list", "/organization",
            "/management-accounting", "/accounting/integration", "/compliance-gate",
            "/portal-admin", "/user/list", "/work-calendar", "/system-config",
            "/system-config/issuer-profile", "/file-quarantine", "/audit-log", "/privacy/holds");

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
    @DisplayName("左ナビ項目は68件で増減なし、「よく使う」は重ね出し12件だけ")
    void navItemsAreUnchanged68() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<NavItem> all = navItems(sidebar);
        List<NavItem> base = all.stream()
                .filter(i -> !i.attrs().contains("data-nav-favorite")).toList();
        List<NavItem> favorites = all.stream()
                .filter(i -> i.attrs().contains("data-nav-favorite")).toList();

        assertThat(base).hasSize(68);
        assertThat(new TreeSet<>(base.stream().map(NavItem::href).toList()))
                .isEqualTo(new TreeSet<>(EXPECTED_HREFS));
        // 営業・マネージャー・HR の各4件。管理者・要員には出さない条件が付く
        assertThat(favorites).hasSize(12);
        assertThat(favorites).allSatisfy(i ->
                assertThat(i.attrs()).contains("!hasRole('管理者')"));
        assertThat(sidebar).contains("menu.section.favorites");
    }

    @Test
    @DisplayName("見出しと項目の並びが仕事の流れ順になっている")
    void navOrderFollowsWorkflow() throws IOException {
        String sidebar = read("templates/layout/sidebar.html");
        List<String> order = List.of(
                "/dashboard", "/todo", "/approval/inbox",
                "menu.section.favorites",
                "menu.section.myDaily", "/my/timesheet", "/my/leave", "/my/expenses",
                "menu.section.myInfo", "/my/payroll", "/my/profile",
                "menu.section.myProcedures", "/my/one-on-ones", "/my/lifecycle",
                "menu.section.sales", "/project/list", "/proposal/kanban", "/ai/matching",
                "/project-ingestion", "/customer/list", "/crm/opportunities", "/crm/leads",
                "menu.section.talent", "/engineer/list", "/bp-availability/list",
                "/bp-company/list", "/candidate/list", "/resume-ingestion",
                "menu.section.contract", "/quotation", "/sales-order", "/contract/list",
                "/contract-document", "/compliance-gate", "/document/list",
                "menu.section.workAttendance", "/work-record", "/acceptance",
                "/engineer-change-requests",
                "menu.section.billing", "/invoice", "/reconciliation", "/expenses",
                "/monthly-closing", "/payroll", "/accounting/integration",
                "menu.section.hrDevelopment", "/lifecycle", "/one-on-ones", "/surveys",
                "/asset/list",
                "menu.section.analytics", "/analytics", "/sales-performance",
                "/management-accounting", "/management-reports", "/compliance",
                "/ai/evaluation", "/copilot/chat",
                "menu.section.adminSettings", "/user/list", "/organization", "/portal-admin",
                "/work-calendar", "/email/template/list", "/system-config",
                "/file-quarantine", "/audit-log", "/privacy/holds");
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
        // 要員3 + 通常8 = 11見出し
        assertThat(countOccurrences(sidebar, "data-bs-toggle=\"collapse\"")).isEqualTo(11);
        assertThat(countOccurrences(sidebar, "sidebar-section-toggle")).isEqualTo(11);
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
