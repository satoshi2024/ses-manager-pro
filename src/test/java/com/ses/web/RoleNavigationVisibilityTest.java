package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("5ロールナビゲーション可視性契約")
class RoleNavigationVisibilityTest {

    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    @Test
    @DisplayName("マイ勤怠メニューは要員ロールのみに表示制御される")
    void myTimesheetMenuIsRestrictedToMemberRole() throws IOException {
        String sidebarHtml = read("templates/layout/sidebar.html");

        assertTrue(sidebarHtml.contains("sec:authorize=\"hasRole('要員')\""));
        assertTrue(sidebarHtml.contains("allowedMenus.contains('my-timesheet')"));
    }

    @Test
    @DisplayName("横断検索ボタンとモーダルは要員ロールへ表示しない")
    void globalSearchIsHiddenFromMemberRole() throws IOException {
        String headerHtml = read("templates/layout/header.html");
        String baseHtml = read("templates/layout/base.html");
        String js = read("static/js/common.js");

        assertTrue(headerHtml.contains("sec:authorize=\"!hasRole('要員')\""));
        assertTrue(headerHtml.contains("id=\"global-search-btn\""));

        assertTrue(baseHtml.contains("sec:authorize=\"!hasRole('要員')\""));
        assertTrue(baseHtml.contains("id=\"globalSearchModal\""));

        assertTrue(js.contains("if (!$input.length || !$('#global-search-btn').length) return;"));
    }


    @Test
    @DisplayName("通知の全件リンクはtodo権限のあるロールだけに表示し、エラー画面の戻り先は要員ロールで分ける（#456）")
    void notificationAndErrorLinksAvoid403ForMemberRole() throws IOException {
        String headerHtml = read("templates/layout/header.html");
        assertTrue(headerHtml.contains("allowedMenus.contains('todo')"));
        String errorHtml = read("templates/error.html");
        assertTrue(errorHtml.contains("sec:authorize=\"hasRole('要員')\""));
        assertTrue(errorHtml.contains("@{/my/dashboard}"));
        assertTrue(errorHtml.contains("sec:authorize=\"!hasRole('要員')\""));
    }

    @Test
    @DisplayName("配下メニューの無いセクション見出しは表示しない（#457）")
    void emptySectionHeadingsAreHidden() throws IOException {
        String sidebarHtml = read("templates/layout/sidebar.html");
        // 見出しコンテナ自体の th:if に、中身の menu key が含まれていること
        // （前セクションの th:if を拾わないよう、直前の nav-section 開始タグだけを見る）
        assertTrue(sectionContainerCondition(sidebarHtml, "menu.section.sales")
                .contains("allowedMenus.contains('proposal')"));
        assertTrue(sectionContainerCondition(sidebarHtml, "menu.section.analytics")
                .contains("allowedMenus.contains('analytics')"));
    }

    private String sectionContainerCondition(String sidebarHtml, String sectionKey) {
        int heading = sidebarHtml.indexOf("#{" + sectionKey + "}");
        int container = sidebarHtml.lastIndexOf("<div class=\"nav-section\"", heading);
        assertTrue(container >= 0 && container < heading, sectionKey);
        return sidebarHtml.substring(container, sidebarHtml.indexOf('>', container));
    }

    private String read(String relative) throws IOException {
        return Files.readString(RESOURCE_ROOT.resolve(relative));
    }
}
