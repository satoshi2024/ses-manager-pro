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
 * V249（#1027）: 賃金月次 t_dispatch_wage_monthly と確定snapshot
 * t_dispatch_margin_snapshot の新設、CSV再取込の冪等キーと版の一意制約、
 * 税込換算・期限の設定seed。実MySQL（Docker）が必要なため、
 * Dockerの無い環境では実行されない。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV249DispatchMarginMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v249")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 賃金月次と確定snapshotと設定seedが入る() throws Exception {
        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                            + "AND TABLE_NAME IN ('t_dispatch_wage_monthly', 't_dispatch_margin_snapshot')"));
            // 設定seed（税込み初期値・税率・期限1か月）
            assertEquals(List.of("1", "true", "10"), query(statement,
                    "SELECT config_value FROM m_system_config WHERE config_key IN "
                            + "('dispatch.margin.fee-tax-included', 'dispatch.margin.fee-tax-rate-percent', "
                            + "'dispatch.margin.deadline-months') ORDER BY config_key"));

            // CSV再取込の冪等キー: 同じimport_keyは2件入らない。手入力（NULL）は複数入る。
            statement.executeUpdate("INSERT INTO t_dispatch_wage_monthly "
                    + "(tenant_id, engineer_id, target_month, wage_amount, labor_hours, source, import_key) "
                    + "VALUES ('default', 990249, '2026-04', 300000, 160, 'CSV', 'v249-key')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_dispatch_wage_monthly "
                            + "(tenant_id, engineer_id, target_month, wage_amount, labor_hours, source, import_key) "
                            + "VALUES ('default', 990249, '2026-04', 300000, 160, 'CSV', 'v249-key')"));
            statement.executeUpdate("INSERT INTO t_dispatch_wage_monthly "
                    + "(tenant_id, engineer_id, target_month, wage_amount, labor_hours, source) "
                    + "VALUES ('default', 990249, '2026-04', 10000, 0, 'MANUAL')");
            // 入れ方の値域と金額のCHECK
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_dispatch_wage_monthly "
                            + "(tenant_id, engineer_id, target_month, wage_amount, labor_hours, source) "
                            + "VALUES ('default', 990249, '2026-05', -1, 160, 'MANUAL')"));

            // 版の一意制約: 同じ事業所×年度×版は2件入らない。
            String snapshotInsert = "INSERT INTO t_dispatch_margin_snapshot "
                    + "(tenant_id, dispatch_office_id, office_name, fiscal_year, period_start_month, "
                    + "period_end_month, version_no, worker_count_as_of, worker_count_basis, source_hash, "
                    + "confirmed_at) VALUES ('default', 990249, '架空事業所V249', 2026, '2026-04', '2027-03', "
                    + "1, '2027-06-01', 'JUNE1', 'v249-hash', '2027-04-01 00:00:00')";
            statement.executeUpdate(snapshotInsert);
            assertThrows(SQLException.class, () -> statement.executeUpdate(snapshotInsert));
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
