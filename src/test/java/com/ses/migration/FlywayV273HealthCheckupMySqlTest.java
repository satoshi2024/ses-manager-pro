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
 * V273（#1261）: 特定業務の健診（SPECIFIC）は年2回実施するため、同一年度の2件目も
 * 登録できることを実MySQLで確認する。H2のschemaだけ式が直っていてV273が古いまま、
 * という取りこぼし（再レビュー高1）を防ぐためのテスト。
 * あわせて、既存のJOINテンプレートへ必須タスクが自動で足されないこと（中1）も確認する。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV273HealthCheckupMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v273")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 特定業務健診は同一年度に2件登録でき既存JOINテンプレートへ必須タスクは足されない() throws Exception {
        flyway().target("272").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO m_permission_group (group_key, group_name, tenant_id) "
                    + "VALUES ('v281-other-tenant', '別tenant', 'other-v281')");
            // V273適用前からある既存のJOINテンプレート
            statement.executeUpdate("INSERT INTO m_lifecycle_template "
                    + "(id, template_type, name, version_no, status, valid_from) VALUES "
                    + "(990273, 'JOIN', '架空入社テンプレートV273', 990273, 'ACTIVE', '2026-04-01')");
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990273, 'default', '架空要員V273', '契約社員', 'Bench')");
            statement.executeUpdate("INSERT INTO t_health_worker "
                    + "(id, tenant_id, worker_type, engineer_id, display_name, specific_work_flag) VALUES "
                    + "(990273, 'default', 'ENGINEER', 990273, '架空要員V273', 1)");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            // 既存JOINテンプレートへ雇入時健診の必須タスクは自動で入らない（管理者が画面で足す）
            assertEquals(List.of("0"), query(statement,
                    "SELECT COUNT(*) FROM m_lifecycle_template_task "
                            + "WHERE template_id = 990273 AND task_code = 'JOIN_HEALTH_CHECKUP'"));

            // 特定業務は年2回: 同一年度の1件目（受診済み）と2件目（予定）の両方が入る
            statement.executeUpdate("INSERT INTO t_health_checkup "
                    + "(tenant_id, worker_id, checkup_type, fiscal_year, status, taken_date) VALUES "
                    + "('default', 990273, 'SPECIFIC', 2026, 'TAKEN', '2026-05-10')");
            statement.executeUpdate("INSERT INTO t_health_checkup "
                    + "(tenant_id, worker_id, checkup_type, fiscal_year, status, due_date) VALUES "
                    + "('default', 990273, 'SPECIFIC', 2026, 'UNBOOKED', '2026-11-10')");
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM t_health_checkup WHERE worker_id = 990273 "
                            + "AND checkup_type = 'SPECIFIC' AND fiscal_year = 2026 AND deleted_flag = 0"));
            // SPECIFIC行のactive_slotはNULL（生成列の式がH2 schemaと一致している証拠）
            assertEquals(List.of("2"), query(statement,
                    "SELECT COUNT(*) FROM t_health_checkup WHERE worker_id = 990273 "
                            + "AND checkup_type = 'SPECIFIC' AND active_slot IS NULL"));

            // SPECIFIC以外は従来どおり同一年度1件まで（定期健診の2件目は一意制約で拒否）
            statement.executeUpdate("INSERT INTO t_health_checkup "
                    + "(tenant_id, worker_id, checkup_type, fiscal_year, status) VALUES "
                    + "('default', 990273, 'PERIODIC', 2026, 'UNBOOKED')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_health_checkup "
                            + "(tenant_id, worker_id, checkup_type, fiscal_year, status) VALUES "
                            + "('default', 990273, 'PERIODIC', 2026, 'UNBOOKED')"));

            // V281（#1534）: 全 tenant の CHEST_XRAY が '20,25,30,35' に更新され、他6項目は '35' のまま
            assertEquals(List.of("default:20,25,30,35", "other-v281:20,25,30,35"), query(statement,
                    "SELECT CONCAT(tenant_id, ':', omit_always_ages) FROM m_health_checkup_item "
                            + "WHERE item_code = 'CHEST_XRAY' ORDER BY tenant_id"));
            assertEquals(List.of("ANEMIA:35", "CREATININE:35", "ECG:35", "GLUCOSE:35", "LIPID:35", "LIVER:35"),
                    query(statement, "SELECT CONCAT(item_code, ':', omit_always_ages) FROM m_health_checkup_item "
                            + "WHERE tenant_id = 'default' AND item_code IN "
                            + "('ANEMIA', 'LIVER', 'LIPID', 'GLUCOSE', 'ECG', 'CREATININE') ORDER BY item_code"));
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
