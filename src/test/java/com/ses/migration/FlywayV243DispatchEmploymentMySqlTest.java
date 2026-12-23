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
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V243（#1021）: 派遣労働者の雇用条件の履歴表ができ、既存の保険の自由入力値が
 * migration後もそのまま読めることを確認する。
 * 保険3種の理由・提出予定日の列はV84でprofile／worker snapshotの両方に既にあるため、
 * V243では足さず、列がそろっていることだけを確かめる。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV243DispatchEmploymentMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v243")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 雇用条件の履歴表ができ既存の保険自由入力値が残る() throws Exception {
        flyway().target("242").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990243, 'default', '架空要員V243', '契約社員', 'Bench')");
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990243, '架空顧客V243')");
            statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                    + "VALUES (990243, '架空案件V243', 990243)");
            statement.executeUpdate("INSERT INTO t_contract "
                    + "(id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                    + "selling_price, cost_price) VALUES "
                    + "(990243, 990243, 990243, 990243, '派遣', '2026-04-01', '2027-03-31', '稼動中', 100, 50)");
            // 選択式へ変える前の自由入力値
            statement.executeUpdate("INSERT INTO t_contract_compliance_profile "
                    + "(tenant_id, contract_id, health_insurance_status) "
                    + "VALUES ('default', 990243, '加入済み')");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            // 新表と列
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_engineer_dispatch_employment'"));
            assertEquals(List.of("7"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_engineer_dispatch_employment' AND COLUMN_NAME IN "
                            + "('engineer_id', 'employment_term_type', 'employment_start_date', "
                            + "'employment_end_date', 'continuous_employment_start_date', 'valid_from', 'valid_to')"));
            // 保険の理由・提出予定日の列はprofile／worker snapshotの両方にある
            for (String table : List.of("t_contract_compliance_profile",
                    "t_contract_compliance_worker_snapshot")) {
                assertEquals(List.of("9"), query(statement,
                        "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                                + "AND TABLE_NAME = '" + table + "' AND COLUMN_NAME IN "
                                + "('health_insurance_status', 'health_insurance_missing_reason', "
                                + "'health_insurance_expected_date', 'pension_insurance_status', "
                                + "'pension_insurance_missing_reason', 'pension_insurance_expected_date', "
                                + "'employment_insurance_status', 'employment_insurance_missing_reason', "
                                + "'employment_insurance_expected_date')"), table);
            }
            // 自由入力の既存値は消えていない
            assertEquals(List.of("加入済み"), query(statement,
                    "SELECT health_insurance_status FROM t_contract_compliance_profile "
                            + "WHERE contract_id = 990243"));
            // 有期の行が入り、無期／有期以外の値はCHECKで拒否される
            statement.executeUpdate("INSERT INTO t_engineer_dispatch_employment "
                    + "(tenant_id, engineer_id, employment_term_type, employment_start_date, "
                    + "employment_end_date, continuous_employment_start_date, valid_from, valid_to) VALUES "
                    + "('default', 990243, 'FIXED_TERM', '2026-04-01', '2027-03-31', '2025-04-01', "
                    + "'2026-04-01', '2027-03-31')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_engineer_dispatch_employment "
                            + "(tenant_id, engineer_id, employment_term_type, valid_from) VALUES "
                            + "('default', 990243, '正社員', '2027-04-01')"));
            // 存在しない要員への行はFKで拒否される
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_engineer_dispatch_employment "
                            + "(tenant_id, engineer_id, employment_term_type, valid_from) VALUES "
                            + "('default', 999999, 'INDEFINITE', '2027-04-01')"));
            assertTrue(query(statement,
                    "SELECT COUNT(*) FROM t_engineer_dispatch_employment WHERE engineer_id = 990243")
                    .equals(List.of("1")));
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
