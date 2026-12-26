package com.ses.service.security;

import com.ses.config.GlobalControllerAdvice;
import com.ses.config.LoginUser;
import com.ses.entity.Menu;
import com.ses.entity.SysUser;
import com.ses.service.MenuCacheService;
import com.ses.test.SharedMySqlTestContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * #1509: 左ナビに出る項目（{@code allowedMenus}）の入口が403にならないことを、migration が作る実際の
 * {@code m_menu}・{@code t_role_menu}・権限グループで、全メニュー×全ロールについて確かめる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("mysql")
class SidebarMenuEntranceMySqlTest {

    private static final Map<String, String> ROLE_GROUPS = Map.of("管理者", "role-admin", "営業", "role-sales",
            "HR", "role-hr", "マネージャー", "role-manager", "要員", "role-member");
    private static final long USER_ID = 990509L;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "sidebar_menu_entrance");
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private GlobalControllerAdvice advice;
    @Autowired
    private MenuCacheService menuCache;
    @Autowired
    private MenuAccessService menuAccessService;

    @BeforeEach
    void insertUser() {
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (?, 'issue1509', 'x', '左ナビ確認', '営業', 1)", USER_ID);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id = ?", USER_ID);
        jdbc.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
    }

    @Test
    void 既定の権限グループでは左ナビの全項目の入口が403にならない() throws Exception {
        for (String role : ROLE_GROUPS.keySet()) {
            assignGroup(role);
            assertThat(assertNoForbiddenEntrance(role)).as(role).isNotEmpty();
        }
    }

    @Test
    void 全メニューを付けた場合も権限グループの有無によらず403になる項目を出さない() throws Exception {
        List<Map<String, Object>> original = jdbc.queryForList("SELECT role, menu_id FROM t_role_menu");
        try {
            jdbc.update("DELETE FROM t_role_menu WHERE role IN ('営業', 'HR', 'マネージャー', '要員')");
            for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
                jdbc.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, id FROM m_menu", role);
            }
            menuCache.invalidate();
            for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
                assignGroup(role);
                assertNoForbiddenEntrance(role);
                jdbc.update("DELETE FROM t_user_permission_group WHERE user_id = ?", USER_ID);
                List<String> visible = assertNoForbiddenEntrance(role);
                switch (role) {
                    case "営業" -> assertThat(visible).doesNotContain("accounting-integration", "management-report",
                            "certification-learning-skill-gap", "work-calendar", "compliance-gate",
                            "labor-contract-deadlines", "leaveManagement", "payroll");
                    case "HR" -> assertThat(visible).contains("work-calendar", "certification-learning-skill-gap")
                            .doesNotContain("accounting-integration", "management-report", "compliance-gate");
                    case "マネージャー" -> assertThat(visible).contains("accounting-integration", "management-report")
                            .doesNotContain("work-calendar", "compliance-gate", "payroll");
                    default -> assertThat(visible).contains("todo", "my-timesheet")
                            .doesNotContain("invoice", "engineer");
                }
            }
        } finally {
            jdbc.update("DELETE FROM t_role_menu");
            for (Map<String, Object> row : original) {
                jdbc.update("INSERT INTO t_role_menu (role, menu_id) VALUES (?, ?)", row.get("role"), row.get("menu_id"));
            }
            menuCache.invalidate();
        }
    }

    @Test
    void task権限の無いグループにはToDoを出さずベルの通知は残す() throws Exception {
        jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled) "
                + "VALUES ('default', 'sales-without-task', 'タスク無し', 1)");
        Long groupId = jdbc.queryForObject(
                "SELECT id FROM m_permission_group WHERE group_key = 'sales-without-task'", Long.class);
        try {
            jdbc.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag) "
                    + "SELECT a.tenant_id, ?, a.action_key, a.deny_flag FROM t_permission_group_action a "
                    + "JOIN m_permission_group g ON g.id = a.group_id WHERE g.group_key = 'role-sales' "
                    + "AND a.deleted_flag = 0 AND a.action_key NOT LIKE 'task.%'", groupId);
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id) VALUES ('default', ?, ?)",
                    USER_ID, groupId);

            assertThat(assertNoForbiddenEntrance("営業")).doesNotContain("todo").contains("project");
            assertThat(status("/todo", "営業")).isEqualTo(403);
            assertThat(status("/api/notifications", "営業")).isEqualTo(200);
        } finally {
            jdbc.update("DELETE FROM t_user_permission_group WHERE group_id = ?", groupId);
            jdbc.update("DELETE FROM t_permission_group_action WHERE group_id = ?", groupId);
            jdbc.update("DELETE FROM m_permission_group WHERE id = ?", groupId);
        }
    }

    @Test
    void 設定画面で選べないメニューはロールの制限と一致しcompliance_gateは付けられる() {
        assertThat(menuAccessService.unopenableMenuKeys("営業")).contains("accounting-integration", "management-report",
                        "work-calendar", "labor-contract-deadlines", "user", "my-timesheet")
                .doesNotContain("compliance-gate", "project", "todo");
        assertThat(menuAccessService.unopenableMenuKeys("HR")).contains("accounting-integration", "management-report")
                .doesNotContain("compliance-gate", "work-calendar", "payroll", "labor-contract-deadlines");
        assertThat(menuAccessService.unopenableMenuKeys("マネージャー")).contains("work-calendar", "payroll")
                .doesNotContain("compliance-gate", "accounting-integration", "labor-contract-deadlines");
    }

    /** 左ナビに出る全メニューの入口を開き、403が無いことを確かめて、出たメニューを返す。 */
    private List<String> assertNoForbiddenEntrance(String role) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(user(role));
        List<String> visible = advice.allowedMenus(user(role), new MockHttpServletRequest());
        List<String> forbidden = new ArrayList<>();
        for (Menu menu : menuCache.getAllMenus()) {
            if (visible.contains(menu.getMenuKey()) && status(menu.getPathPrefix(), role) == 403) {
                forbidden.add(menu.getMenuKey());
            }
        }
        assertThat(forbidden).as("左ナビに出るのに403になるメニュー（%s）", role).isEmpty();
        return visible;
    }

    private int status(String path, String role) throws Exception {
        return mockMvc.perform(get(path).with(authentication(user(role)))).andReturn().getResponse().getStatus();
    }

    private void assignGroup(String role) {
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id = ?", USER_ID);
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id) "
                + "SELECT 'default', ?, id FROM m_permission_group WHERE group_key = ?", USER_ID, ROLE_GROUPS.get(role));
    }

    private static Authentication user(String role) {
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        SysUser sysUser = new SysUser();
        sysUser.setId(USER_ID);
        sysUser.setUsername("issue1509");
        sysUser.setRole(role);
        return UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(sysUser, authorities, "default"), null, authorities);
    }
}
