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
 * V244（#1022）: 苦情・教育訓練・キャリアコンサルティング・雇用安定措置の4表への列追加、
 * 教育訓練・相談の contract_id NULL可、契約FKのRESTRICT化、supersedes_event_idの一意制約。
 * UPDATE／DELETEはV84のtriggerが新列を含めて拒否し続けることも確かめる。
 * 実MySQL（Docker）が必要なため、Dockerの無い環境では実行されない。
 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV244DispatchRecordsMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v244")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 記録四表へ列が付き契約なし訓練とRESTRICTと不変性が保たれる() throws Exception {
        flyway().target("243").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (990244, 'default', '架空要員V244', '契約社員', 'Bench')");
            statement.executeUpdate("INSERT INTO m_customer (id, company_name) VALUES (990244, '架空顧客V244')");
            statement.executeUpdate("INSERT INTO t_project (id, project_name, customer_id) "
                    + "VALUES (990244, '架空案件V244', 990244)");
            statement.executeUpdate("INSERT INTO t_contract "
                    + "(id, engineer_id, project_id, customer_id, contract_type, start_date, end_date, status, "
                    + "selling_price, cost_price) VALUES "
                    + "(990244, 990244, 990244, 990244, '派遣', '2026-04-01', '2027-03-31', '稼動中', 100, 50)");
            // V244より前の形の既存行。値は推測で埋めず残ること
            statement.executeUpdate("INSERT INTO t_compliance_complaint_history "
                    + "(tenant_id, contract_id, worker_id, event_id, complaint_type, received_at, content) "
                    + "VALUES ('default', 990244, 990244, 'v244-old-complaint', 'CLIENT', '2026-06-01', '架空の苦情')");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of(LatestMigrationVersion.LATEST), query(statement,
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1"));
            // 新列がそろっている
            assertEquals(List.of("1"), query(statement, columnCount("t_compliance_complaint_history", "'case_id'")));
            assertEquals(List.of("8"), query(statement, columnCount("t_training_history",
                    "'started_at','ended_at','method','paid_flag','free_flag','category','at_hiring_flag','course_id'")));
            assertEquals(List.of("3"), query(statement, columnCount("t_career_consulting_history",
                    "'requested_on','consultant_name','method'")));
            assertEquals(List.of("7"), query(statement, columnCount("t_employment_stability_history",
                    "'record_kind','hearing_on','hearing_content','measure_type','implemented_on',"
                            + "'client_accepted','expected_period_band'")));
            // 既存行の新列はNULLのまま
            assertEquals(List.of("架空の苦情"), query(statement,
                    "SELECT content FROM t_compliance_complaint_history WHERE event_id='v244-old-complaint'"));
            assertEquals(List.of("1"), query(statement,
                    "SELECT COUNT(*) FROM t_compliance_complaint_history "
                            + "WHERE event_id='v244-old-complaint' AND case_id IS NULL"));

            // 契約なしの入職時訓練と相談が入る
            statement.executeUpdate("INSERT INTO t_training_history "
                    + "(tenant_id, contract_id, worker_id, event_id, training_date, started_at, ended_at, "
                    + "method, paid_flag, free_flag, category, at_hiring_flag, content) VALUES "
                    + "('default', NULL, 990244, 'v244-hiring-training', '2026-04-01', "
                    + "'2026-04-01 09:00:00', '2026-04-01 17:00:00', 'OFF_JT', 1, 1, 'SAFETY_HEALTH', 1, '架空の訓練')");
            statement.executeUpdate("INSERT INTO t_career_consulting_history "
                    + "(tenant_id, contract_id, worker_id, event_id, consulting_date, requested_on, "
                    + "consultant_name, method, content) VALUES "
                    + "('default', NULL, 990244, 'v244-consulting', '2026-04-02', '2026-03-25', "
                    + "'架空担当者', '対面', '架空の相談')");
            // 雇用安定措置の4号区分と期間区分
            statement.executeUpdate("INSERT INTO t_employment_stability_history "
                    + "(tenant_id, contract_id, worker_id, event_id, record_kind, measure_type, "
                    + "implemented_on, client_accepted, expected_period_band, action) VALUES "
                    + "('default', 990244, 990244, 'v244-measure', 'MEASURE', "
                    + "'CONTINUED_EMPLOYMENT_TRAINING', '2026-06-05', 1, 'A', '架空の措置')");
            // 値の範囲外はCHECKで拒否される
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_employment_stability_history "
                            + "(tenant_id, contract_id, worker_id, event_id, record_kind, measure_type, "
                            + "expected_period_band) VALUES "
                            + "('default', 990244, 990244, 'v244-bad-band', 'MEASURE', 'OTHER_MEASURE', 'D')"));
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_training_history "
                            + "(tenant_id, contract_id, worker_id, event_id, method) VALUES "
                            + "('default', NULL, 990244, 'v244-bad-method', 'REMOTE')"));

            // 同じ行への訂正は1件だけ（supersedes_event_idの一意制約）
            statement.executeUpdate("INSERT INTO t_training_history "
                    + "(tenant_id, contract_id, worker_id, event_id, event_type, supersedes_event_id, "
                    + "correction_reason, content) VALUES "
                    + "('default', NULL, 990244, 'v244-training-correct', 'CORRECTED', "
                    + "'v244-hiring-training', '架空の理由', '架空の訂正後訓練')");
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "INSERT INTO t_training_history "
                            + "(tenant_id, contract_id, worker_id, event_id, event_type, supersedes_event_id, "
                            + "correction_reason, content) VALUES "
                            + "('default', NULL, 990244, 'v244-training-correct-2', 'CORRECTED', "
                            + "'v244-hiring-training', '架空の理由', '架空の別訂正')"));

            // 記録のある契約はDBでも消せない（RESTRICT）
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "DELETE FROM t_contract WHERE id = 990244"));

            // 4表をまたぐ一覧のSQLが実MySQLでも動き、訂正で置き換わった行を出さない
            org.apache.ibatis.session.Configuration configuration =
                    new com.baomidou.mybatisplus.core.MybatisConfiguration(
                            new org.apache.ibatis.mapping.Environment("v244",
                                    new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(),
                                    new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true)));
            configuration.addInterceptor(new com.ses.config.MyBatisPlusConfig().mybatisPlusInterceptor());
            configuration.addMapper(com.ses.mapper.DispatchRecordListMapper.class);
            try (var session = new com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder()
                    .build(configuration).openSession()) {
                var page = session.getMapper(com.ses.mapper.DispatchRecordListMapper.class).selectEffectivePage(
                        com.ses.common.util.PageUtils.safePage(1, 2), "default", null, 990244L, null, null,
                        null, null, null, null);
                assertEquals(4, page.getTotal());
                assertEquals(List.of("v244-old-complaint", "v244-measure"), page.getRecords().stream()
                        .map(com.ses.dto.dispatch.DispatchRecordListKey::getEventId).toList());
            }

            // UPDATE／DELETEはtriggerが拒否する（新列の更新も含む）
            for (String table : List.of("t_compliance_complaint_history", "t_training_history",
                    "t_career_consulting_history", "t_employment_stability_history")) {
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "UPDATE " + table + " SET tenant_id = 'other' WHERE tenant_id = 'default'"), table);
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "DELETE FROM " + table + " WHERE tenant_id = 'default'"), table);
            }
            assertThrows(SQLException.class, () -> statement.executeUpdate(
                    "UPDATE t_training_history SET paid_flag = 0 WHERE event_id = 'v244-hiring-training'"));
        }
    }

    private static String columnCount(String table, String columns) {
        return "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = '" + table + "' AND COLUMN_NAME IN (" + columns + ")";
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
