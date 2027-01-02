package com.ses.service.security;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.ses.dto.user.PermissionAssignmentDto;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-UI-A 3: 権限グループの割当の一覧（設定 tenant の利用者だけ・絞込み・件数の上限・本人の印）と、利用者管理の画面の tab、
 * V210 の group の名称の直し（seed の文言のままの行だけ。説明は変えない）を確かめる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class PermissionGroupAssignmentH2Test {

    @Autowired
    private PermissionGroupManagementService service;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    private String prefix;
    private long sales;
    private long admin;

    @BeforeEach
    void setUp() {
        prefix = "entui" + System.nanoTime();
        sales = user(prefix + "-sales", "営業", "default", 0);
        admin = user(prefix + "-admin", "管理者", "default", 0);
        user(prefix + "-other-tenant", "管理者", "tenant-other", 0);
        user(prefix + "-deleted", "管理者", "default", 1);
        // 共有H2では、他のテストが固定の利用者IDで残した割当と、採番されたIDが重なることがある
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id IN (?, ?)", sales, admin);
        assign(sales, 2);
        assign(admin, 6);
        assign(admin, 1);
        TenantTestSecurity.bindAs(admin, prefix + "-admin", "default", "管理者");
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    @Test
    void 一覧は設定tenantの削除されていない利用者だけを出し本人の行に印を付ける() {
        IPage<PermissionAssignmentDto> page = service.pageAssignments(1, 20, prefix, null);

        assertThat(page.getRecords()).extracting(PermissionAssignmentDto::getUserId).containsExactlyInAnyOrder(sales, admin);
        assertThat(page.getRecords()).filteredOn(row -> row.getUserId() == admin).singleElement().satisfies(row -> {
            assertThat(row.isSelf()).isTrue();
            assertThat(row.getGroupIds()).containsExactlyInAnyOrder(6L, 1L);
        });
        assertThat(page.getRecords()).filteredOn(row -> row.getUserId() == sales).singleElement().satisfies(row -> {
            assertThat(row.isSelf()).isFalse();
            assertThat(row.getGroupIds()).containsExactly(2L);
        });
        assertThat(service.pageAssignments(1, 20, prefix, "営業").getTotal()).isEqualTo(1);
        assertThat(service.pageAssignments(1, 20, "氏名" + prefix, null).getTotal()).as("氏名でも絞れる").isEqualTo(2);
        assertThat(service.pageAssignments(0, 100000, prefix, null).getSize()).isEqualTo(100);
    }

    @Test
    void 割当の一覧のAPIはパスワードを返さず人数のAPIは本番以外では数えない() throws Exception {
        String json = mockMvc.perform(get("/api/permission-groups/assignments").param("keyword", prefix)
                        .with(SecurityMockMvcRequestPostProcessors.authentication(
                                TenantTestSecurity.authentication(admin, prefix + "-admin", "default", "管理者"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json).doesNotContain("password").doesNotContain("secret-hash");
        mockMvc.perform(get("/api/permission-groups/privacy-administrators")
                        .with(SecurityMockMvcRequestPostProcessors.authentication(
                                TenantTestSecurity.authentication(admin, prefix + "-admin", "default", "管理者"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(false));
    }

    @Test
    void 割当の一覧と担当の人数は管理者以外を全て拒む() throws Exception {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            for (String path : List.of("/api/permission-groups", "/api/permission-groups/assignments",
                    "/api/permission-groups/privacy-administrators", "/user/list")) {
                mockMvc.perform(get(path).with(SecurityMockMvcRequestPostProcessors.authentication(
                                TenantTestSecurity.authentication(sales, prefix + "-sales", "default", role))))
                        .andExpect(status().isForbidden());
            }
        }
        TenantTestSecurity.clear();
        mockMvc.perform(get("/api/permission-groups/assignments")
                        .with(SecurityMockMvcRequestPostProcessors.anonymous()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 利用者管理の画面に割当のtabを出し文言をkeyのまま出さない() throws Exception {
        String html = mockMvc.perform(get("/user/list").with(SecurityMockMvcRequestPostProcessors.authentication(
                        TenantTestSecurity.authentication(admin, prefix + "-admin", "default", "管理者"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(html).contains("id=\"permission-groups-tab\"", "id=\"privacyAdministratorCount\"",
                "id=\"permissionGroupModal\"", "/js/modules/user-permission-groups.js", "権限グループの割当て");
        Matcher raw = Pattern.compile("permissionGroup\\.[A-Za-z0-9_.]+").matcher(html);
        assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
    }

    @Test
    void V210は既定のgroupの名称を業務の言葉に直し変えられた名称は残す() throws Exception {
        jdbc.update("UPDATE m_permission_group SET group_name = '独自の名称' WHERE id = 2");
        String script = new String(getClass().getResourceAsStream("/sql/schema-enterprise-admin-h2.sql").readAllBytes(),
                StandardCharsets.UTF_8);
        for (String statement : script.replaceAll("(?m)^--.*$", "").split(";")) {
            if (statement.contains("UPDATE m_permission_group")) {
                jdbc.update(statement.trim());
            }
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT group_key, group_name FROM m_permission_group WHERE tenant_id = 'default' ORDER BY id");
        assertThat(rows).extracting(row -> row.get("group_key") + "=" + row.get("group_name")).containsExactly(
                "role-admin=管理者（標準）", "role-sales=独自の名称", "role-hr=HR（標準）", "role-manager=マネージャー（標準）",
                "role-member=要員（標準）", "privacy-admin=個人情報の管理（管理者専用）",
                "health-officer=健康診断・面接指導の担当", "stress-check-operator=ストレスチェック実施の事務",
                "gl-viewer=会計閲覧");
        // MySQL の本体（V210）と H2 の変種の文が同じである。説明（description）は変えない（運用で書き足した内容を消さない）
        String migration = new String(getClass().getResourceAsStream(
                "/db/migration/V210__enterprise_admin_screens.sql").readAllBytes(), StandardCharsets.UTF_8);
        assertThat(updates(migration)).isEqualTo(updates(script)).hasSize(6)
                .noneMatch(statement -> statement.contains("description"));
    }

    private static List<String> updates(String script) {
        return java.util.Arrays.stream(script.replaceAll("(?m)^--.*$", "").split(";")).map(String::trim)
                .filter(statement -> statement.startsWith("UPDATE m_permission_group")).toList();
    }

    private long user(String username, String role, String tenant, int deleted) {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'secret-hash', ?, ?, 1, ?, ?)", username, "氏名" + username, role, tenant, deleted);
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        return id == null ? 0L : id;
    }

    private void assign(long userId, long groupId) {
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", userId, groupId);
    }
}
