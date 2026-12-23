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

/**
 * V248（#1023）: 派遣元管理台帳21項目の列が profile / snapshot / 交付記録へ追加され、
 * 既存行の値が残り、新しい列は空のままで、台帳の様式の版が2へ上がることを確認する
 * （実MySQL。ここでは書くだけ）。
 *
 * <p>V248 は V249（#1027）の後に欠番を埋める形で足した。V249適用済みのDBでは
 * out-of-order 適用が必要（runbook参照）。LatestMigrationVersion は249のまま。</p>
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV248DispatchLedgerMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v248")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 台帳の列が追加され既存値が残り様式の版が上がる() throws Exception {
        flyway().target("247").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990248, 'default', '架空要員V248', '正社員', 'Bench')");
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990248, '架空顧客V248')");
            statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                    + "VALUES (990248, '架空案件V248', 990248)");
            statement.executeUpdate("INSERT INTO t_contract "
                    + "(id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                    + "selling_price, cost_price) VALUES "
                    + "(990248, 990248, 990248, 990248, '派遣', '2026-04-01', '2027-03-31', '稼動中', 100, 50)");
            statement.executeUpdate("INSERT INTO t_contract_compliance_profile "
                    + "(tenant_id, contract_id, overtime_yearly_limit) "
                    + "VALUES ('default', 990248, 360)");
            // 台帳の様式の版が1の環境
            statement.executeUpdate("INSERT INTO m_system_config (config_key, config_value, description) VALUES "
                    + "('compliance.template.DISPATCH_LEDGER.version', '1', '試験用')");
        }
        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals("249", LatestMigrationVersion.LATEST);
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM flyway_schema_history "
                            + "WHERE version = '248' AND success = 1"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM flyway_schema_history "
                            + "WHERE version = '249' AND success = 1"));
            // profile / snapshot の就業日以外の就業の定め
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_profile' "
                            + "AND COLUMN_NAME = 'holiday_work_detail'"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_snapshot' "
                            + "AND COLUMN_NAME = 'holiday_work_detail'"));
            // 交付記録の台帳hashと保存期限
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_document_delivery' AND COLUMN_NAME IN "
                            + "('ledger_content_hash', 'ledger_retention_due_date')"));
            // 既存の値は残り、新しい列は推測で埋められず空のまま
            assertEquals(List.of("360"), query(statement,
                    "SELECT overtime_yearly_limit FROM t_contract_compliance_profile "
                            + "WHERE contract_id = 990248"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM t_contract_compliance_profile WHERE contract_id = 990248 "
                            + "AND holiday_work_detail IS NULL"));
            // 台帳の様式の版は2へ上がる
            assertEquals(List.of("2"), query(statement,
                    "SELECT config_value FROM m_system_config "
                            + "WHERE config_key = 'compliance.template.DISPATCH_LEDGER.version'"));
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
