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

/**
 * V246（#1026）: 労使協定台帳・派遣先待遇情報・待遇の説明記録の表と、
 * 明示書2種を含む文書種別ができ、待遇方式の旧自由入力文字が
 * migration後もそのまま読めることを確認する（実MySQL。ここでは書くだけ）。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV246LaborAgreementTreatmentMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v246")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 待遇の表と文書種別ができ旧待遇方式の文字が残る() throws Exception {
        flyway().target("243").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990246, 'default', '架空要員V246', '正社員', 'Bench')");
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990246, '架空顧客V246')");
            statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                    + "VALUES (990246, '架空案件V246', 990246)");
            statement.executeUpdate("INSERT INTO t_contract "
                    + "(id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                    + "selling_price, cost_price) VALUES "
                    + "(990246, 990246, 990246, 990246, '派遣', '2026-04-01', '2027-03-31', '稼動中', 100, 50)");
            // 選択式へ変える前の自由入力値
            statement.executeUpdate("INSERT INTO t_contract_compliance_profile "
                    + "(tenant_id, contract_id, treatment_scheme) "
                    + "VALUES ('default', 990246, '協定方式（旧）')");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            // 新しい3表
            assertEquals(List.of("3"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME IN ('m_labor_agreement', 't_client_treatment_info', "
                            + "'t_treatment_explanation_history')"));
            // 雇用条件への待遇値の列追加
            assertEquals(List.of("9"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_engineer_dispatch_employment' AND COLUMN_NAME IN "
                            + "('salary_raise_flag', 'retirement_allowance_flag', 'bonus_flag', "
                            + "'wage_determination_detail', 'leave_detail', 'complaint_handling_detail', "
                            + "'explanation_contact_detail', 'agreement_target_flag', 'labor_agreement_id')"));
            // profile / snapshot / 交付記録への列追加
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_profile' "
                            + "AND COLUMN_NAME = 'labor_agreement_id'"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_contract_compliance_snapshot' AND COLUMN_NAME IN "
                            + "('labor_agreement_id', 'labor_agreement_valid_to')"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME = 't_document_delivery' AND COLUMN_NAME = 'engineer_id'"));
            // 文書種別5種（協定書・派遣先情報は3年。明示書2種と説明資料は V279 で5年。#1520）と catalog 行
            assertEquals(List.of("CLIENT_TREATMENT_INFO:3", "DISPATCH_TREATMENT_STATEMENT:5",
                    "HIRING_TREATMENT_STATEMENT:5", "LABOR_AGREEMENT:3", "TREATMENT_EXPLANATION_MATERIAL:5"),
                    query(statement, "SELECT CONCAT(code, ':', retention_years) FROM m_document_type WHERE code IN "
                            + "('HIRING_TREATMENT_STATEMENT', 'DISPATCH_TREATMENT_STATEMENT', "
                            + "'LABOR_AGREEMENT', 'CLIENT_TREATMENT_INFO', "
                            + "'TREATMENT_EXPLANATION_MATERIAL') ORDER BY code"));
            assertEquals(List.of("5"), query(statement,
                    "SELECT COUNT(*) FROM m_pii_data_element WHERE data_element_id IN "
                            + "('DOCUMENT:HIRING_TREATMENT_STATEMENT', "
                            + "'DOCUMENT:DISPATCH_TREATMENT_STATEMENT', 'DOCUMENT:LABOR_AGREEMENT', "
                            + "'DOCUMENT:CLIENT_TREATMENT_INFO', "
                            + "'DOCUMENT:TREATMENT_EXPLANATION_MATERIAL')"));
            // 説明の記録は追記専用で、1つの記録への訂正は1件だけ
            statement.executeUpdate("INSERT INTO t_treatment_explanation_history "
                    + "(id, tenant_id, engineer_id, requested_date) VALUES (990246, 'default', 990246, '2026-06-01')");
            String correction = "INSERT INTO t_treatment_explanation_history "
                    + "(tenant_id, engineer_id, requested_date, correction_of_id, correction_reason) "
                    + "VALUES ('default', 990246, '2026-06-01', 990246, '架空の理由')";
            statement.executeUpdate(correction);
            assertThrows(SQLException.class, () -> statement.executeUpdate(correction));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "UPDATE t_treatment_explanation_history SET content = 'x' WHERE id = 990246"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "DELETE FROM t_treatment_explanation_history WHERE id = 990246"));
            // 自由入力の既存値は消えていない
            assertEquals(List.of("協定方式（旧）"), query(statement,
                    "SELECT treatment_scheme FROM t_contract_compliance_profile "
                            + "WHERE contract_id = 990246"));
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
