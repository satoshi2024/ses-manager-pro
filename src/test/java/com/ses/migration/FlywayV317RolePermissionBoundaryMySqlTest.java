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

/** V317（#1770・#1776）が標準の group だけに拒否を足し、個別に作った group の結果を変えないことを確認する。 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV317RolePermissionBoundaryMySqlTest {

    private static final String CUSTOM = "SELECT CONCAT_WS(':', a.action_key, a.deny_flag, a.deleted_flag) "
            + "FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id "
            + "WHERE g.group_key = 'ops-copy' ORDER BY a.action_key";

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v317")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 標準のgroupだけに拒否を足し個別のgroupは分けたactionへ同じ結果を写す() throws Exception {
        flyway().target("316").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement st = connection.createStatement()) {
            st.executeUpdate("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled) "
                    + "VALUES ('default', 'ops-copy', 'C', 1)");
            for (String row : List.of("'customer.update', 0, 0", "'contract.create', 1, 0", "'contract.update', 0, 0",
                    "'engineer.delete', 0, 0", "'contract.delete', 0, 1")) {
                st.executeUpdate("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                        + "SELECT tenant_id, id, " + row + " FROM m_permission_group WHERE group_key = 'ops-copy'");
            }
            // 標準の group に許可の行を手で足していた環境でも、拒否に変わる
            st.executeUpdate("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag) "
                    + "SELECT tenant_id, id, 'customer.update', 0, 0 FROM m_permission_group WHERE group_key = 'role-hr'");
        }

        flyway().target("317").load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement st = connection.createStatement()) {
            assertEquals(List.of("contract.create:1:0", "contract.delete:0:1", "contract.labor.create:1:0",
                    "contract.labor.update:0:0", "contract.update:0:0", "customer.update:0:0",
                    "customer.workplace.update:0:0", "engineer.delete:0:0", "engineer.detail.delete:0:0"), rows(st, CUSTOM));
            assertEquals(List.of("email.create", "email.delete", "email.update", "engineer.delete"), rows(st,
                    denied("role-sales", "'engineer', 'email'")));
            assertEquals(List.of("contract.create", "contract.delete", "contract.update",
                    "customer.create", "customer.delete", "customer.update",
                    "project.create", "project.delete", "project.update",
                    "proposal.create", "proposal.delete", "proposal.update"), rows(st,
                    denied("role-hr", "'customer', 'project', 'proposal', 'contract'")));
            assertEquals(List.of(), rows(st, denied("role-manager",
                    "'customer', 'project', 'proposal', 'contract', 'engineer', 'email'")), "マネージャーは変えない");
            assertEquals(List.of("true"), rows(st,
                    "SELECT config_value FROM m_system_config WHERE config_key = 'scope.sales-own-figures-only'"));
            assertEquals(List.of("false"), rows(st,
                    "SELECT config_value FROM m_system_config WHERE config_key = 'scope.sales-own-data-only'"));
        }
    }

    /** group の登録・変更・削除の拒否（原価閲覧等の既存の拒否は数えない）。 */
    private static String denied(String groupKey, String resources) {
        return "SELECT a.action_key FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id "
                + "WHERE g.group_key = '" + groupKey + "' AND a.deny_flag = 1 AND a.deleted_flag = 0 "
                + "AND SUBSTRING_INDEX(a.action_key, '.', 1) IN (" + resources + ") "
                + "AND SUBSTRING_INDEX(a.action_key, '.', -1) IN ('create', 'update', 'delete') ORDER BY a.action_key";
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
