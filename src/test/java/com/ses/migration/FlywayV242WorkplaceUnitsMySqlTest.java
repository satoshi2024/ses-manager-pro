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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V242（#1020）: 既存 m_workplace.organization_unit が m_workplace_unit へ移り、
 * 新表・profile/snapshot の新列・派遣管理メニューとHR権限が入ることを確認する。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV242WorkplaceUnitsMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v241")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 既存の組織単位が子の表へ移り派遣管理メニューが入る() throws Exception {
        flyway().target("240").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990241, '架空顧客V242')");
            statement.executeUpdate("INSERT INTO m_workplace "
                    + "(id, tenant_id, customer_id, name, address, organization_unit, phone, valid_from, valid_to, status) VALUES "
                    + "(990241, 'default', 990241, '架空事業所V242', '架空県架空市1-1', '架空開発部', '000-0000-0000', "
                    + "'2025-04-01', NULL, 'ACTIVE'),"
                    + "(990241, 'default', 990241, '組織単位なし事業所', NULL, NULL, NULL, '2025-04-01', NULL, 'ACTIVE'),"
                    + "(990243, 'default', 990241, '空白組織単位事業所', NULL, '  ', NULL, '2025-04-01', NULL, 'INACTIVE')");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            // organization_unit のある行だけが子の表へ移り、長の職名・電話はNULLのまま
            assertEquals(List.of("架空開発部|2025-04-01|ACTIVE|null|null"),
                    query(statement, "SELECT CONCAT(name, '|', valid_from, '|', status, '|', "
                            + "COALESCE(head_title, 'null'), '|', COALESCE(phone, 'null')) "
                            + "FROM m_workplace_unit WHERE workplace_id = 990241"));
            assertEquals(List.of("0"), query(statement,
                    "SELECT COUNT(*) FROM m_workplace_unit WHERE workplace_id IN (990241, 990243)"));
            // 旧列は消えない
            assertEquals(List.of("架空開発部"), query(statement,
                    "SELECT organization_unit FROM m_workplace WHERE id = 990241"));
            // 新表と新列
            for (String table : List.of("m_workplace_unit", "t_workplace_limitation_notice", "m_dispatch_office")) {
                assertEquals(List.of("1"), query(statement,
                        "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                                + "AND TABLE_NAME = '" + table + "'"), table);
            }
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_profile' "
                            + "AND COLUMN_NAME IN ('workplace_unit_id', 'dispatch_office_id')"));
            assertEquals(List.of("6"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_snapshot' "
                            + "AND COLUMN_NAME IN ('customer_name', 'dispatch_office_name', 'dispatch_office_address', "
                            + "'dispatch_office_phone', 'dispatch_license_number', 'organization_unit_phone')"));
            // 派遣管理メニューは管理者とHRだけ、HRのgroupに dispatch-management.*
            assertEquals(List.of("/dispatch-management|/api/dispatch-management|266"),
                    query(statement, "SELECT CONCAT(path_prefix, '|', api_prefix, '|', sort_order) "
                            + "FROM m_menu WHERE menu_key = 'dispatch-management'"));
            assertEquals(List.of("HR", "管理者"), query(statement,
                    "SELECT rm.role FROM t_role_menu rm JOIN m_menu m ON m.id = rm.menu_id "
                            + "WHERE m.menu_key = 'dispatch-management' ORDER BY rm.role"));
            assertTrue(query(statement,
                    "SELECT COUNT(*) FROM t_permission_group_action a "
                            + "JOIN m_permission_group g ON g.id = a.group_id "
                            + "WHERE g.group_key = 'role-hr' AND a.action_key = 'dispatch-management.*' "
                            + "AND a.deny_flag = 0").equals(List.of("1")));
            assertEquals(List.of("0"), query(statement,
                    "SELECT COUNT(*) FROM t_permission_group_action a "
                            + "JOIN m_permission_group g ON g.id = a.group_id "
                            + "WHERE g.group_key IN ('role-sales', 'role-manager', 'role-member') "
                            + "AND a.action_key = 'dispatch-management.*' AND a.deny_flag = 0"));
        }
    }

    private static List<String> query(Statement statement, String sql) throws Exception {
        List<String> values = new ArrayList<>();
        try (ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                values.add(String.valueOf(result.getString(1)));
            }
        }
        return values;
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .javaMigrations(new V74_3__crm_lead_search_key_nfkc());
    }
}
