package com.ses.web;

import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 通知からのタスク作成は、本人の通知一覧に出る通知だけを受け付ける。データは架空。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class TaskFromNotificationVisibilityH2Test {

    private static final long MANAGER = 97101L;
    private static final long SALES = 97102L;
    private static final long ADMIN = 97103L;
    /** 営業とマネージャーが持つ menu。 */
    private static final String SHARED_MENU = "tfn-shared";
    /** マネージャーだけが持つ menu。 */
    private static final String MANAGER_MENU = "tfn-manager";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private long orgA;
    private long orgB;

    @BeforeEach
    void setUp() {
        insertUser(MANAGER, "マネージャー");
        insertUser(SALES, "営業");
        insertUser(ADMIN, "管理者");
        orgA = insertOrganization("TFN-A");
        orgB = insertOrganization("TFN-B");
        jdbc.update("INSERT INTO t_user_organization (tenant_id, user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES ('default', ?, ?, 1, '2020-01-01', 0)", MANAGER, orgA);
        insertMenu(SHARED_MENU, "営業", "マネージャー");
        insertMenu(MANAGER_MENU, "マネージャー");
    }

    @Test
    void 組織Aのマネージャーは組織B宛の通知からタスクを作れない() throws Exception {
        long id = insertNotification("default", null, orgB, SHARED_MENU);

        assertNotFound(MANAGER, "マネージャー", id);
    }

    @Test
    void menuの権限が無いロールはその通知からタスクを作れない() throws Exception {
        long id = insertNotification("default", null, null, MANAGER_MENU);

        assertNotFound(SALES, "営業", id);
    }

    @Test
    void 他人宛と他tenantの通知からは管理者でもタスクを作れない() throws Exception {
        long others = insertNotification("default", MANAGER, orgA, SHARED_MENU);
        long otherTenant = insertNotification("tfn-other", null, null, SHARED_MENU);

        assertNotFound(SALES, "営業", others);
        assertNotFound(ADMIN, "管理者", others);
        assertNotFound(ADMIN, "管理者", otherTenant);
    }

    @Test
    void 一覧に出ている通知からはタスクを作れる() throws Exception {
        assertCreated(MANAGER, "マネージャー", insertNotification("default", null, orgA, SHARED_MENU));
        // 本人宛は、発行時の組織が今の範囲の外でも一覧に出る。
        assertCreated(MANAGER, "マネージャー", insertNotification("default", MANAGER, orgB, SHARED_MENU));
        assertCreated(SALES, "営業", insertNotification("default", null, orgB, SHARED_MENU));
        assertCreated(ADMIN, "管理者", insertNotification("default", null, orgB, MANAGER_MENU));
    }

    private void assertNotFound(long userId, String role, long notificationId) throws Exception {
        assertListed(userId, role, notificationId, false);
        create(userId, role, notificationId)
                .andExpect(status().isNotFound())
                .andExpect(content().string(not(containsString("架空の本文"))));
        assertThat(taskCount(userId)).isZero();
    }

    private void assertCreated(long userId, String role, long notificationId) throws Exception {
        int before = taskCount(userId);
        assertListed(userId, role, notificationId, true);
        create(userId, role, notificationId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("架空の題名" + notificationId))
                .andExpect(jsonPath("$.data.description").value("架空の本文"))
                .andExpect(jsonPath("$.data.assigneeUserId").value(userId));
        assertThat(taskCount(userId)).isEqualTo(before + 1);
    }

    /** タスクを作れるかどうかが、一覧に出るかどうかと一致することを同じ通知で確かめる。 */
    private void assertListed(long userId, String role, long notificationId, boolean listed) throws Exception {
        String title = "\"架空の題名" + notificationId + "\"";
        mockMvc.perform(get("/api/notifications/page").param("size", "100").param("type", "TFN_TEST")
                        .with(login(userId, role)))
                .andExpect(status().isOk())
                .andExpect(content().string(listed ? containsString(title) : not(containsString(title))));
    }

    private ResultActions create(long userId, String role, long notificationId) throws Exception {
        return mockMvc.perform(post("/api/tasks/from-notification/" + notificationId)
                .with(login(userId, role)).with(csrf()));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor login(long userId, String role) {
        return SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(userId, "tfn-" + userId, "default", role));
    }

    private int taskCount(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_task WHERE requester_user_id = ?", Integer.class, userId);
    }

    private void insertUser(long id, String role) {
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, ?, 'pass', '通知テスト', ?, 1, 'default', 0)", id, "tfn-" + id, role);
    }

    private long insertOrganization(String code) {
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 97100, ?, ?, '部門', '2020-01-01', '有効')", code, code);
        return jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
    }

    private void insertMenu(String key, String... roles) {
        jdbc.update("INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) VALUES (?, ?, ?, ?, 999)",
                key, key, "/" + key, "/api/" + key);
        for (String role : roles) {
            jdbc.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, id FROM m_menu WHERE menu_key = ?", role, key);
        }
    }

    private long insertNotification(String tenantId, Long recipientUserId, Long organizationId, String menuKey) {
        String dedupeKey = "tfn-" + java.util.UUID.randomUUID();
        jdbc.update("INSERT INTO t_notification (tenant_id, type, title, message, menu_key, organization_id, recipient_user_id, dedupe_key) "
                + "VALUES (?, 'TFN_TEST', '仮', '架空の本文', ?, ?, ?, ?)",
                tenantId, menuKey, organizationId, recipientUserId, dedupeKey);
        long id = jdbc.queryForObject("SELECT id FROM t_notification WHERE dedupe_key = ?", Long.class, dedupeKey);
        jdbc.update("UPDATE t_notification SET title = ? WHERE id = ?", "架空の題名" + id, id);
        return id;
    }
}
