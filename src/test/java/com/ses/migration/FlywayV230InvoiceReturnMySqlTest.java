package com.ses.migration;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V230（#823/#824）を実MySQLで検証する。H2では見えない次の3点を対象にする。
 * <ul>
 *   <li>t_invoice.status ENUMへ返還済が追加され、返還時のUPDATEがstrict modeで通る</li>
 *   <li>既存明細へ請求権（active_work_record_id）がbackfillされ、一意制約で二重請求を止める</li>
 *   <li>有効な返還請求書は原請求書ごとに1枚だけ（生成列の一意制約）</li>
 *   <li>単一法人で legal_entity.{id}.address だけ設定された環境でも、
 *       company.name / company.invoice-registration-number がプロフィールへ残る</li>
 * </ul>
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV230InvoiceReturnMySqlTest {

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v230_return")
            .withUsername("root")
            .withPassword("ses");

    private static long insertAndGetId(Statement statement, String sql) throws SQLException {
        statement.executeUpdate(sql, Statement.RETURN_GENERATED_KEYS);
        try (ResultSet keys = statement.getGeneratedKeys()) {
            assertTrue(keys.next(), sql);
            return keys.getLong(1);
        }
    }

    @Test
    void V229からV230への移行で返還と二重請求防止が実MySQLで働く() throws Exception {
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .target("229")
                .load()
                .migrate();

        long invoiceId;
        long workRecordId;
        try (Connection connection = MYSQL.createConnection("");
             Statement statement = connection.createStatement()) {
            // 単一法人の環境にする（既存組織は無効化し、法人777001の組織だけを残す）。
            statement.executeUpdate("UPDATE m_organization_unit SET deleted_flag = 1");
            statement.executeUpdate("INSERT INTO m_organization_unit"
                    + " (legal_entity_id, code, name, type, valid_from, status, deleted_flag)"
                    + " VALUES (777001, 'V230-ROOT', '組織名（推定名称）', '事業部', '2020-01-01', '有効', 0)");
            // legal_entity.{id}.address だけ設定され、名称・登録番号は company.* にある環境。
            statement.executeUpdate("INSERT INTO m_system_config (config_key, config_value) VALUES"
                    + " ('legal_entity.777001.address', '法人別住所')"
                    + " ON DUPLICATE KEY UPDATE config_value = VALUES(config_value)");
            statement.executeUpdate("INSERT INTO m_system_config (config_key, config_value) VALUES"
                    + " ('company.name', '株式会社移行テスト'),"
                    + " ('company.address', '旧住所'),"
                    + " ('company.invoice-registration-number', 'T1234567890123')"
                    + " ON DUPLICATE KEY UPDATE config_value = VALUES(config_value)");

            long customerId = insertAndGetId(statement,
                    "INSERT INTO m_customer (company_name, deleted_flag) VALUES ('V230顧客', 0)");
            long engineerId = insertAndGetId(statement,
                    "INSERT INTO t_engineer (full_name, employment_type, status)"
                            + " VALUES ('V230要員', '正社員', 'Bench')");
            long projectId = insertAndGetId(statement,
                    "INSERT INTO t_project (project_name, customer_id, status)"
                            + " VALUES ('V230案件', " + customerId + ", '募集中')");
            long contractId = insertAndGetId(statement,
                    "INSERT INTO t_contract (contract_no, engineer_id, project_id, customer_id,"
                            + " start_date, selling_price, cost_price, status, acceptance_required)"
                            + " VALUES ('V230-C1', " + engineerId + ", " + projectId + ", " + customerId
                            + ", '2026-01-01', 600000, 300000, '稼動中', 1)");
            workRecordId = insertAndGetId(statement,
                    "INSERT INTO t_work_record (contract_id, work_month, actual_hours, billing_amount, status)"
                            + " VALUES (" + contractId + ", '2026-07', 160.00, 600000, '確定')");
            invoiceId = insertAndGetId(statement,
                    "INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total,"
                            + " status, deleted_flag)"
                            + " VALUES ('INV-V230-0001', " + customerId
                            + ", '2026-07', 600000, 60000, 660000, '送付済', 0)");
            statement.executeUpdate(
                    "INSERT INTO t_invoice_item (invoice_id, work_record_id, description, amount)"
                            + " VALUES (" + invoiceId + ", " + workRecordId + ", '旧形明細', 600000)");
        }

        // V230 の時点に固定する。V239（#858 部分返還）が有効な返還請求書の一意制約を
        // 撤廃するため、最新まで適用すると下の一意制約の確認が成り立たない。
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .target("230")
                .load()
                .migrate();

        try (Connection connection = MYSQL.createConnection("");
             Statement statement = connection.createStatement()) {
            // 既存明細へ請求権がbackfillされている。
            try (ResultSet rs = statement.executeQuery(
                    "SELECT active_work_record_id FROM t_invoice_item WHERE invoice_id = " + invoiceId)) {
                assertTrue(rs.next());
                assertEquals(workRecordId, rs.getLong(1));
            }
            // 同じ実績への請求権は2つ持てない（二重請求のDB防壁）。
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_invoice_item (invoice_id, work_record_id, active_work_record_id,"
                            + " line_type, amount) VALUES (" + invoiceId + ", " + workRecordId + ", "
                            + workRecordId + ", 'BASE', 1)"));

            // 返還済へのUPDATEがENUMで通る（V230前はstrict modeで必ず失敗した）。
            statement.executeUpdate(
                    "UPDATE t_invoice SET status = '返還済' WHERE id = " + invoiceId);
            try (ResultSet rs = statement.executeQuery(
                    "SELECT status FROM t_invoice WHERE id = " + invoiceId)) {
                assertTrue(rs.next());
                assertEquals("返還済", rs.getString(1));
            }

            // 有効な返還請求書は原請求書ごとに1枚だけ。
            long customerId;
            try (ResultSet rs = statement.executeQuery(
                    "SELECT customer_id FROM t_invoice WHERE id = " + invoiceId)) {
                assertTrue(rs.next());
                customerId = rs.getLong(1);
            }
            String returnInsert = "INSERT INTO t_invoice (invoice_no, customer_id, billing_month,"
                    + " subtotal, tax, total, status, invoice_type, original_invoice_id, deleted_flag)"
                    + " VALUES ('%s', " + customerId + ", '2026-08', -600000, -60000, -660000,"
                    + " '未送付', 'RETURN', " + invoiceId + ", 0)";
            statement.executeUpdate(String.format(returnInsert, "INV-V230-R1"));
            assertThrows(SQLException.class,
                    () -> statement.executeUpdate(String.format(returnInsert, "INV-V230-R2")));

            // 移行seed: 名称はcompany.name、住所は法人別、登録番号はcompany.*が残る。
            try (ResultSet rs = statement.executeQuery(
                    "SELECT legal_name, address_line1, registration_number FROM t_issuer_profile"
                            + " WHERE legal_entity_id = 777001 AND deleted_flag = 0")) {
                assertTrue(rs.next(), "単一法人のプロフィールが移行されているはず");
                assertEquals("株式会社移行テスト", rs.getString(1));
                assertEquals("法人別住所", rs.getString(2));
                assertEquals("T1234567890123", rs.getString(3));
            }
        }
    }
}
