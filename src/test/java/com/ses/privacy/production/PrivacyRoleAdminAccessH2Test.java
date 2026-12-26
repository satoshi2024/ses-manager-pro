package com.ses.privacy.production;

import com.ses.config.OidcSecurityProperties;
import com.ses.service.security.AuthorizationService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * #1017: 管理者（標準）の group（role-admin）のままの管理者が、個人情報の画面・API・左の menu を使えること、
 * 他の role・group の無い管理者・緊急の口座には開かないことを、実際の filter・group の評価を通して確かめる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class PrivacyRoleAdminAccessH2Test {

    private static final List<String> PAGES = List.of("/privacy/holds", "/privacy/policies");
    private static final List<String> APIS = List.of("/api/privacy/holds", "/api/privacy/policies", "/api/privacy/catalog");
    private static final Map<String, Integer> ROLE_GROUPS = Map.of("営業", 2, "HR", 3, "マネージャー", 4, "要員", 5);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private OidcSecurityProperties oidcProperties;
    @Autowired
    private AuthorizationService authorizationService;

    private Set<String> originalBreakGlass;
    private String prefix;

    @BeforeEach
    void setUp() {
        originalBreakGlass = oidcProperties.getBreakGlassUsernames();
        prefix = "issue1017-" + System.nanoTime();
    }

    @AfterEach
    void tearDown() {
        oidcProperties.setBreakGlassUsernames(originalBreakGlass);
        TenantTestSecurity.clear();
    }

    @Test
    void role_adminの管理者は個人情報の画面とAPIを開けて左のmenuに出る() throws Exception {
        User admin = user("standard", "管理者", 1);

        for (String path : APIS) {
            assertThat(call(path, admin).getStatus()).as(path).isEqualTo(200);
        }
        for (String path : PAGES) {
            MockHttpServletResponse page = call(path, admin);
            assertThat(page.getStatus()).as(path).isEqualTo(200);
            assertThat(page.getContentAsString(StandardCharsets.UTF_8)).as(path)
                    .contains("href=\"/privacy/holds\"", "href=\"/privacy/policies\"");
        }
    }

    @Test
    void 管理者以外のroleは画面もAPIも403のまま() throws Exception {
        for (Map.Entry<String, Integer> role : ROLE_GROUPS.entrySet()) {
            User other = user("role-" + role.getValue(), role.getKey(), role.getValue());
            assertForbidden(other);
        }
        // role が管理者でなければ、role-admin の group へ誤って割り当てられていても開かない
        assertForbidden(user("wrong-group", "営業", 1));
    }

    @Test
    void groupの無い管理者は403のままでmenuにも出ない() throws Exception {
        User withoutGroup = user("no-group", "管理者", null);

        assertForbidden(withoutGroup);
        MockHttpServletResponse page = call("/audit-log", withoutGroup);
        assertThat(page.getStatus()).isEqualTo(200);
        assertThat(page.getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("href=\"/privacy/holds\"", "href=\"/privacy/policies\"");
    }

    @Test
    void 緊急の口座はrole_adminに所属していても使えない() throws Exception {
        User emergency = user("emergency", "管理者", 1);
        Authentication authentication = TenantTestSecurity.authentication(emergency.id(), emergency.name(), "default", "管理者");
        SecurityContextHolder.getContext().setAuthentication(authentication);
        assertThat(authorizationService.isAllowed(authentication, "privacy.hold.view")).as("緊急の口座にする前").isTrue();

        oidcProperties.setBreakGlassUsernames(Set.of(emergency.name()));

        for (String action : List.of("privacy.hold.view", "privacy.hold.manage", "privacy.policy.view", "privacy.catalog.view")) {
            assertThat(authorizationService.isAllowed(authentication, action)).as(action).isFalse();
        }
        // 緊急の手続の外の session は、権限の判定の前に filter が終わらせる（401）
        for (String path : APIS) {
            assertThat(call(path, emergency).getStatus()).as(path).isIn(401, 403);
        }
    }

    /** #1482: 管理者が健康担当（health-officer / stress-check-operator）を兼務しても privacy を操作できる。 */
    @Test
    void role_adminの管理者に健康担当groupを追加してもprivacyの画面とAPIを開ける() throws Exception {
        User adminWithHealth = user("admin-health", "管理者", 1);
        assignGroup(adminWithHealth.id(), 7);
        assignGroup(adminWithHealth.id(), 8);

        for (String path : APIS) {
            assertThat(call(path, adminWithHealth).getStatus()).as(path).isEqualTo(200);
        }
        for (String path : PAGES) {
            MockHttpServletResponse page = call(path, adminWithHealth);
            assertThat(page.getStatus()).as(path).isEqualTo(200);
            assertThat(page.getContentAsString(StandardCharsets.UTF_8)).as(path)
                    .contains("href=\"/privacy/holds\"", "href=\"/privacy/policies\"");
        }

        // 健康担当単独の管理者や非管理者は、privacy.* の deny を外しても引き続き 403。
        User healthOnlyAdmin = user("health-only-admin", "管理者", 7);
        assignGroup(healthOnlyAdmin.id(), 8);
        assertForbidden(healthOnlyAdmin);

        User hrWithHealth = user("hr-health", "HR", 3);
        assignGroup(hrWithHealth.id(), 7);
        assignGroup(hrWithHealth.id(), 8);
        assertForbidden(hrWithHealth);
    }

    private void assignGroup(long userId, int groupId) {
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", userId, groupId);
    }

    private void assertForbidden(User user) throws Exception {
        for (String path : APIS) {
            assertThat(call(path, user).getStatus()).as(user.name() + " " + path).isEqualTo(403);
        }
        for (String path : PAGES) {
            assertThat(call(path, user).getStatus()).as(user.name() + " " + path).isEqualTo(403);
        }
    }

    private MockHttpServletResponse call(String path, User user) throws Exception {
        return mockMvc.perform(get(path).with(SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(user.id(), user.name(), "default", user.role()))))
                .andReturn().getResponse();
    }

    private User user(String suffix, String role, Integer groupId) {
        String name = prefix + "-" + suffix;
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'x', ?, ?, 1, 'default', 0)", name, name, role);
        long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, name);
        if (groupId != null) {
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', ?, ?, CURRENT_TIMESTAMP, 0)", id, groupId);
        }
        return new User(id, name, role);
    }

    private record User(long id, String name, String role) {
    }
}
