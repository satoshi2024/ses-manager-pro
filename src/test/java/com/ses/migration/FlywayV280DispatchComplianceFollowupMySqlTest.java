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
 * V278〜V280（#1519・#1520・#1523）: 既存の行がある実MySQLで、協定の締結時の年度・
 * 待遇の書類の保存期限・マージン率等の公開の記録が、決めたとおりに移ることを確認する。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV280DispatchComplianceFollowupMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v280")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 既存の協定と文書と公開の記録が移る() throws Exception {
        flyway().target("277").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            insertAgreements(statement);
            insertDocuments(statement);
            insertSnapshots(statement);
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            // V278: 締結したときの年度は、いまの年度の欄の値。空の協定は空のまま。
            assertEquals(List.of("2026", "null"), query(statement,
                    "SELECT concluded_wage_fiscal_year FROM m_labor_agreement "
                            + "WHERE id IN (990280, 990281) ORDER BY id"));
            statement.executeUpdate(wageCheck("EQUAL_OR_ABOVE"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(wageCheck("UNKNOWN")));

            // V279: 起算の規則
            assertEquals(List.of("DISPATCH_END", "RESIGNATION_DATE", "RESIGNATION_DATE"), query(statement,
                    "SELECT retention_start_rule FROM m_document_type WHERE code IN "
                            + "('DISPATCH_TREATMENT_STATEMENT', 'HIRING_TREATMENT_STATEMENT', "
                            + "'TREATMENT_EXPLANATION_MATERIAL') ORDER BY code"));
            assertEquals(List.of(
                    "990280:null",          // 在職中の雇入れ時明示書
                    "990281:2028-03-31",    // 退職日 2025-03-31 の3年後
                    "990282:2035-01-01",    // 今の期限のほうが遅い
                    "990283:2029-06-01",    // 廃棄済みは変えない
                    "990284:null",          // 派遣中の派遣時明示書
                    "990285:2028-06-30",    // 派遣の終わり 2025-06-30 の3年後
                    "990286:2029-06-01"),   // 別の種別は変えない
                    query(statement, "SELECT CONCAT(id, ':', COALESCE(retention_until, 'null')) "
                            + "FROM t_document WHERE id BETWEEN 990280 AND 990286 ORDER BY id"));

            // V280: 公開日かURLのある記録だけが移り、種類は推測しない。
            assertEquals(List.of(
                    "990280:UNSPECIFIED:2027-04-15:https://example.invalid/a:架空公開者",
                    "990281:UNSPECIFIED:null:https://example.invalid/b:null"), query(statement,
                    "SELECT CONCAT_WS(':', snapshot_id, place_type, COALESCE(published_date, 'null'), "
                            + "published_url, COALESCE(published_by_name, 'null')) "
                            + "FROM t_dispatch_margin_publication ORDER BY snapshot_id"));
            // 1つの確定snapshotに2か所目を付けられる。決めた種類以外は入らない。
            statement.executeUpdate(publication("JINZAI_SERVICE_SITE"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM t_dispatch_margin_publication WHERE snapshot_id = 990280"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(publication("BLOG")));
        }
    }

    private static String wageCheck(String result) {
        return "INSERT INTO t_labor_agreement_wage_check "
                + "(labor_agreement_id, fiscal_year, confirmed_date, result) "
                + "VALUES (990280, 2027, '2027-03-01', '" + result + "')";
    }

    private static String publication(String placeType) {
        return "INSERT INTO t_dispatch_margin_publication (snapshot_id, place_type, published_date) "
                + "VALUES (990280, '" + placeType + "', '2027-04-20')";
    }

    private static void insertAgreements(Statement statement) throws SQLException {
        statement.executeUpdate("INSERT INTO m_dispatch_office (id, tenant_id, name) "
                + "VALUES (990280, 'default', '架空事業所V280')");
        statement.executeUpdate("INSERT INTO m_labor_agreement "
                + "(id, dispatch_office_id, valid_from, valid_to, counterparty_type, general_wage_fiscal_year) "
                + "VALUES (990280, 990280, '2026-04-01', '2028-03-31', 'MAJORITY_UNION', 2026), "
                + "(990281, 990280, '2026-04-01', '2028-03-31', 'MAJORITY_UNION', NULL)");
    }

    private static void insertDocuments(Statement statement) throws SQLException {
        statement.executeUpdate("INSERT INTO t_engineer "
                + "(id, tenant_id, full_name, employment_type, status, resigned_at) VALUES "
                + "(990280, 'default', '架空要員V280在職', '正社員', 'Bench', NULL), "
                + "(990281, 'default', '架空要員V280退職', '正社員', 'Bench', '2025-03-31')");
        statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990280, '架空顧客V280')");
        statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                + "VALUES (990280, '架空案件V280', 990280)");
        statement.executeUpdate("INSERT INTO t_contract "
                + "(id, tenant_id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                + "selling_price, cost_price) VALUES "
                + "(990280, 'default', 990280, 990280, 990280, '派遣', '2025-04-01', '2099-03-31', '稼動中', 100, 50), "
                + "(990281, 'default', 990281, 990280, 990280, '派遣', '2024-07-01', '2025-06-30', '終了', 100, 50)");
        document(statement, 990280, "HIRING_TREATMENT_STATEMENT", "CONFIRMED", "2029-06-01", 990280, null);
        document(statement, 990281, "TREATMENT_EXPLANATION_MATERIAL", "CONFIRMED", "2027-06-01", 990281, null);
        document(statement, 990282, "HIRING_TREATMENT_STATEMENT", "AMENDED", "2035-01-01", 990281, null);
        document(statement, 990283, "HIRING_TREATMENT_STATEMENT", "DISPOSED", "2029-06-01", 990280, null);
        document(statement, 990284, "DISPATCH_TREATMENT_STATEMENT", "CONFIRMED", "2029-06-01", 990280, 990280L);
        document(statement, 990285, "DISPATCH_TREATMENT_STATEMENT", "CONFIRMED", "2027-06-01", 990281, 990281L);
        document(statement, 990286, "LABOR_AGREEMENT", "CONFIRMED", "2029-06-01", 990280, null);
    }

    private static void document(Statement statement, long id, String type, String status, String until,
                                 long engineerId, Long contractId) throws SQLException {
        statement.executeUpdate("INSERT INTO t_document "
                + "(id, document_no, document_type, direction, status, retention_until) VALUES "
                + "(" + id + ", 'V280-" + id + "', '" + type + "', 'ISSUED', '" + status + "', '" + until + "')");
        statement.executeUpdate("INSERT INTO t_document_link (document_id, target_type, target_id) "
                + "VALUES (" + id + ", 'ENGINEER', " + engineerId + ")");
        if (contractId != null) {
            statement.executeUpdate("INSERT INTO t_document_version "
                    + "(document_id, version_no, storage_key, original_name, sha256, source_type, "
                    + "business_key, version_discriminator) VALUES (" + id + ", 1, 'v280-" + id
                    + "', 'v280.pdf', '" + "0".repeat(64) + "', 'COMPLIANCE_DELIVERY_RENDITION', "
                    + "'COMPLIANCE:" + contractId + ":DISPATCH_TREATMENT_STATEMENT:v1', 'v1')");
        }
    }

    private static void insertSnapshots(Statement statement) throws SQLException {
        String columns = "INSERT INTO t_dispatch_margin_snapshot "
                + "(id, dispatch_office_id, office_name, fiscal_year, period_start_month, period_end_month, "
                + "version_no, worker_count_as_of, worker_count_basis, source_hash, confirmed_at, "
                + "published_date, published_url, published_by_name) VALUES ";
        statement.executeUpdate(columns
                + "(990280, 990280, '架空事業所V280', 2026, '2026-04', '2027-03', 1, '2027-03-31', 'LATEST', 'h', "
                + "'2027-04-01 00:00:00', '2027-04-15', 'https://example.invalid/a', '架空公開者'), "
                + "(990281, 990280, '架空事業所V280', 2026, '2026-04', '2027-03', 2, '2027-03-31', 'LATEST', 'h', "
                + "'2027-04-01 00:00:00', NULL, 'https://example.invalid/b', NULL), "
                + "(990282, 990280, '架空事業所V280', 2026, '2026-04', '2027-03', 3, '2027-03-31', 'LATEST', 'h', "
                + "'2027-04-01 00:00:00', NULL, NULL, NULL)");
    }

    private static List<String> query(Statement statement, String sql) throws SQLException {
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
