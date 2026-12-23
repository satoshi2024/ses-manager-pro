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
 * V250（#1028）: 事業報告書の業務分類master・欄並び・下書き・確定snapshot・
 * 提出記録の新設、profileの業務分類列と顧客の関係派遣先の印、分類と欄並びの
 * seed、版と提出記録の一意制約。実MySQL（Docker）が必要なため、
 * Dockerの無い環境では実行されない。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV250DispatchAnnualReportMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v250")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 業務分類と欄並びとsnapshotと提出記録が入る() throws Exception {
        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection("");
             Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            assertEquals(List.of("5"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME IN ('m_dispatch_business_classification', "
                            + "'m_dispatch_report_field_layout', 't_dispatch_annual_report_draft', "
                            + "'t_dispatch_annual_report_snapshot', 't_dispatch_report_submission')"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND ((TABLE_NAME = 't_contract_compliance_profile' "
                            + "AND COLUMN_NAME = 'business_classification_code') "
                            + "OR (TABLE_NAME = 'm_customer' "
                            + "AND COLUMN_NAME = 'related_dispatch_client_flag'))"));
            // 分類seed: 2026・2027年度に75分類ずつ。10は情報処理・通信技術者
            assertEquals(List.of("150"), query(statement,
                    "SELECT COUNT(*) FROM m_dispatch_business_classification"));
            assertEquals(List.of("情報処理・通信技術者"), query(statement,
                    "SELECT name FROM m_dispatch_business_classification "
                            + "WHERE form_year = 2027 AND code = '10'"));
            // 欄並びseed: 様式第11号の9面と様式第12号-2
            assertEquals(List.of("20"), query(statement,
                    "SELECT COUNT(*) FROM m_dispatch_report_field_layout"));
            // 分類の一意制約: 同じ年度・番号は2件入らない
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO m_dispatch_business_classification "
                            + "(tenant_id, form_year, code, name, face_no, sort_order) "
                            + "VALUES ('default', 2027, '10', '重複', 3, 999)"));
            // 版の一意制約: 同じ事業所×年度×版は2件入らない
            String snapshotInsert = "INSERT INTO t_dispatch_annual_report_snapshot "
                    + "(tenant_id, dispatch_office_id, office_name, fiscal_year, form_year, "
                    + "version_no, period_start_date, period_end_date, june1_as_of_date, "
                    + "deadline_date, cells_json, source_hash, confirmed_at) "
                    + "VALUES ('default', 990250, '架空事業所V250', 2026, 2027, 1, "
                    + "'2026-04-01', '2027-03-31', '2027-06-01', '2027-06-30', "
                    + "'[]', 'v250-hash', '2027-04-01 00:00:00')";
            statement.executeUpdate(snapshotInsert);
            assertThrows(SQLException.class, () -> statement.executeUpdate(snapshotInsert));
            // 提出記録の一意制約と報告種類のCHECK
            String submissionInsert = "INSERT INTO t_dispatch_report_submission "
                    + "(tenant_id, dispatch_office_id, report_kind, fiscal_year, "
                    + "submitted_date, receipt_number) "
                    + "VALUES ('default', 990250, 'FORM11', 2026, '2027-06-01', '架空受付V250')";
            statement.executeUpdate(submissionInsert);
            assertThrows(SQLException.class, () -> statement.executeUpdate(submissionInsert));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_dispatch_report_submission "
                            + "(tenant_id, dispatch_office_id, report_kind, fiscal_year, "
                            + "submitted_date, receipt_number) "
                            + "VALUES ('default', 990250, 'FORM99', 2026, '2027-06-01', 'x')"));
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
