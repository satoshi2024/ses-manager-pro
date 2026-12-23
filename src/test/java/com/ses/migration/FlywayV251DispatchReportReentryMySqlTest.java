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
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V251（#1027/#1028）: V250の既存行がある状態から上げ、確定snapshotに64KBを超えるJSONが入ること、
 * 論理削除した提出記録と賃金月次を入れ直せて、有効な行の重複は拒むこと。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV251DispatchReportReentryMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v251")
            .withUsername("root")
            .withPassword("ses");

    private static final String SUBMISSION = "INSERT INTO t_dispatch_report_submission "
            + "(dispatch_office_id, report_kind, fiscal_year, submitted_date, receipt_number) "
            + "VALUES (990251, 'FORM11', 2026, '2027-06-01', '架空受付V251')";

    @Test
    void 大きいsnapshotが入り削除した行を入れ直せる() throws Exception {
        flyway().target("250").load().migrate();
        try (Connection connection = MYSQL.createConnection("");
             Statement statement = connection.createStatement()) {
            statement.executeUpdate(SUBMISSION);
            statement.executeUpdate("UPDATE t_dispatch_report_submission SET deleted_flag=1");
            statement.executeUpdate("INSERT INTO t_engineer (full_name, employment_type, status) "
                    + "VALUES ('架空要員V251', '正社員', 'Bench')");
            String wage = "INSERT INTO t_dispatch_wage_monthly "
                    + "(engineer_id, target_month, wage_amount, labor_hours, source, import_key, deleted_flag) "
                    + "SELECT id, '2026-04', 1, 1, 'CSV', 'v251-key', %d FROM t_engineer "
                    + "WHERE full_name='架空要員V251'";
            statement.executeUpdate(wage.formatted(1));

            flyway().load().migrate();

            try (ResultSet result = statement.executeQuery(
                    "SELECT COUNT(*), COALESCE(SUM(subject_attribution = 'NOT_ATTRIBUTABLE'), 0) "
                            + "FROM m_pii_data_element WHERE data_element_id='DOCUMENT:LABOR_AGREEMENT'")) {
                result.next();
                assertTrue(result.getInt(1) > 0);
                assertEquals(result.getInt(1), result.getInt(2));
            }
            statement.executeUpdate(SUBMISSION);
            assertThrows(SQLException.class, () -> statement.executeUpdate(SUBMISSION));
            statement.executeUpdate(wage.formatted(0));

            String json = "[\"" + "あ".repeat(100_000) + "\"]";
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO t_dispatch_annual_report_snapshot "
                            + "(dispatch_office_id, office_name, fiscal_year, form_year, version_no, "
                            + "period_start_date, period_end_date, june1_as_of_date, deadline_date, "
                            + "cells_json, source_hash, confirmed_at) "
                            + "VALUES (990251, '架空事業所V251', 2026, 2027, 1, '2026-04-01', '2027-03-31', "
                            + "'2027-06-01', '2027-06-30', ?, 'v251-hash', '2027-04-01 00:00:00')")) {
                insert.setString(1, json);
                insert.executeUpdate();
            }
            try (ResultSet result = statement.executeQuery(
                    "SELECT CHAR_LENGTH(cells_json) FROM t_dispatch_annual_report_snapshot "
                            + "WHERE dispatch_office_id=990251")) {
                result.next();
                assertEquals(json.length(), result.getInt(1));
            }
        }
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .javaMigrations(new V74_3__crm_lead_search_key_nfkc());
    }
}
