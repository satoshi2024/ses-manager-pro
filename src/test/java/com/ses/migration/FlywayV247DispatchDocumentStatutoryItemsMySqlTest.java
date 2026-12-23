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
 * V247（#1024）: 派遣先通知書・就業条件明示書・個別契約書の法定項目の列が
 * profile / snapshot / 派遣元事業所 / 交付記録へ追加され、既存行の値が残り、
 * 新しい列（既定文を含む）は空のままで、様式の版が2へ上がること
 * （既に2より上へ上げた環境の値は下げない）を確認する（実MySQL。ここでは書くだけ）。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV247DispatchDocumentStatutoryItemsMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v247")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 法定項目の列が追加され既存値が残り様式の版が上がる() throws Exception {
        flyway().target("246").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990247, 'default', '架空要員V247', '正社員', 'Bench')");
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990247, '架空顧客V247')");
            statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                    + "VALUES (990247, '架空案件V247', 990247)");
            statement.executeUpdate("INSERT INTO t_contract "
                    + "(id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                    + "selling_price, cost_price) VALUES "
                    + "(990247, 990247, 990247, 990247, '派遣', '2026-04-01', '2027-03-31', '稼動中', 100, 50)");
            statement.executeUpdate("INSERT INTO t_contract_compliance_profile "
                    + "(tenant_id, contract_id, responsibility_level) "
                    + "VALUES ('default', 990247, '権限あり')");
            statement.executeUpdate("INSERT INTO m_dispatch_office (id, tenant_id, name) "
                    + "VALUES (990247, 'default', '架空事業所V247')");
            // 様式の版: 1のままの環境と、既に3へ上げた環境の両方を確かめる
            statement.executeUpdate("INSERT INTO m_system_config (config_key, config_value, description) VALUES "
                    + "('compliance.template.DISPATCH_NOTICE.version', '1', '試験用'), "
                    + "('compliance.template.INDIVIDUAL_CONTRACT.version', '3', '試験用')");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            // profile の新しい5列
            assertEquals(List.of("5"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_profile' AND COLUMN_NAME IN "
                            + "('complaint_handling_detail', 'contract_termination_stability_detail', "
                            + "'dispute_prevention_detail', 'agreement_target_only_flag', "
                            + "'indefinite_or_over_60_only_flag')"));
            // snapshot の新しい7列（休憩の印字値と比較結果を含む）
            assertEquals(List.of("7"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_snapshot' AND COLUMN_NAME IN "
                            + "('complaint_handling_detail', 'contract_termination_stability_detail', "
                            + "'dispute_prevention_detail', 'agreement_target_only_flag', "
                            + "'indefinite_or_over_60_only_flag', 'break_details_snapshot', "
                            + "'notification_difference_detail')"));
            // 派遣元事業所の既定文3列と、交付記録の本人希望確認2列
            assertEquals(List.of("3"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 'm_dispatch_office' AND COLUMN_NAME IN "
                            + "('default_complaint_handling_detail', "
                            + "'default_contract_termination_stability_detail', "
                            + "'default_dispute_prevention_detail')"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_document_delivery' AND COLUMN_NAME IN "
                            + "('recipient_wish_confirmed_flag', 'recipient_wish_confirmed_date')"));
            // 既存の値は残り、新しい列は推測で埋められず空のまま
            assertEquals(List.of("権限あり"), query(statement,
                    "SELECT responsibility_level FROM t_contract_compliance_profile "
                            + "WHERE contract_id = 990247"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM t_contract_compliance_profile WHERE contract_id = 990247 "
                            + "AND complaint_handling_detail IS NULL "
                            + "AND contract_termination_stability_detail IS NULL "
                            + "AND dispute_prevention_detail IS NULL "
                            + "AND agreement_target_only_flag IS NULL "
                            + "AND indefinite_or_over_60_only_flag IS NULL"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM m_dispatch_office WHERE id = 990247 "
                            + "AND default_complaint_handling_detail IS NULL "
                            + "AND default_contract_termination_stability_detail IS NULL "
                            + "AND default_dispute_prevention_detail IS NULL"));
            // 様式の版: 無かった明示書は2、1だった通知書は2、3だった個別契約書は下げない
            assertEquals(List.of("2"), query(statement,
                    "SELECT config_value FROM m_system_config "
                            + "WHERE config_key = 'compliance.template.EMPLOYMENT_CONDITIONS_STATEMENT.version'"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT config_value FROM m_system_config "
                            + "WHERE config_key = 'compliance.template.DISPATCH_NOTICE.version'"));
            assertEquals(List.of("3"), query(statement,
                    "SELECT config_value FROM m_system_config "
                            + "WHERE config_key = 'compliance.template.INDIVIDUAL_CONTRACT.version'"));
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
