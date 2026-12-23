package com.ses.migration;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import db.migration.V74_3__crm_lead_search_key_nfkc;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** V241 が既存の DB の全 tenant の role-admin へ privacy.* の許可行を入れ、他の group の行を変えないことを確認する（#1017）。 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV241PrivacyRoleAdminMySqlTest {

    private static final String OTHER_GROUPS = "SELECT CONCAT_WS(':', a.id, a.tenant_id, a.group_id, a.action_key, a.deny_flag, "
            + "a.deleted_flag, a.updated_at) FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id "
            + "WHERE NOT (g.group_key = 'role-admin' AND a.action_key = 'privacy.*') ORDER BY a.id";
    private static final String ROLE_ADMIN = "SELECT CONCAT_WS(':', g.tenant_id, a.tenant_id, a.deny_flag, a.deleted_flag) "
            + "FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id "
            + "WHERE g.group_key = 'role-admin' AND a.action_key = 'privacy.*' ORDER BY g.tenant_id";

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v241")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 既存の全tenantのrole_adminだけを許可へ変え他のgroupの行は変えない() throws Exception {
        flyway().target("240").load().migrate();
        List<String> before;
        try (Connection connection = MYSQL.createConnection(""); Statement st = connection.createStatement()) {
            assertEquals(List.of("default:default:1:0"), rows(st, ROLE_ADMIN), "V240 までは V191 の拒否行");
            // tenant-a: 拒否行が論理削除済み、tenant-b: privacy.* の行が無い
            st.executeUpdate("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled) VALUES "
                    + "('tenant-a', 'role-admin', 'A', 1), ('tenant-b', 'role-admin', 'B', 1), ('tenant-b', 'ops-copy', 'C', 1)");
            st.executeUpdate("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                    + "SELECT tenant_id, id, 'privacy.*', 1, 1 FROM m_permission_group WHERE tenant_id = 'tenant-a'");
            st.executeUpdate("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                    + "SELECT tenant_id, id, 'privacy.*', 1, 0 FROM m_permission_group WHERE group_key = 'ops-copy'");
            before = rows(st, OTHER_GROUPS);
        }

        Flyway latest = flyway().target("241").load();
        latest.migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement st = connection.createStatement()) {
            assertEquals(List.of("default:default:0:0", "tenant-a:tenant-a:0:0", "tenant-b:tenant-b:0:0"),
                    rows(st, ROLE_ADMIN));
            assertEquals(before, rows(st, OTHER_GROUPS), "他の group と他の action の行は変えない");
        }
    }

    private static List<String> rows(Statement st, String sql) throws Exception {
        List<String> rows = new ArrayList<>();
        try (ResultSet result = st.executeQuery(sql)) {
            while (result.next()) {
                rows.add(result.getString(1));
            }
        }
        return rows;
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .javaMigrations(new V74_3__crm_lead_search_key_nfkc());
    }
}
