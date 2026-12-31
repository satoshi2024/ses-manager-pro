package com.ses.migration;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * #1689: V306 が既存の確認JSON（attendance.discrepancy.confirmed）を専用表へ移し、
 * 件数と内容が移行前後で一致すること。壊れたJSONは移行で消えず旧行に残ること。
 */
@Tag("mysql")
@Testcontainers
class FlywayV306AttendanceDiscrepancyConfirmationMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v306_discrepancy")
            .withUsername("root")
            .withPassword("ses");

    @BeforeEach
    void resetDisposableSchema() throws Exception {
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            dropObjects(statement, "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()",
                    "DROP TABLE IF EXISTS `%s`");
            dropObjects(statement, "SELECT table_name FROM information_schema.views WHERE table_schema = DATABASE()",
                    "DROP VIEW IF EXISTS `%s`");
            dropObjects(statement, "SELECT routine_name FROM information_schema.routines WHERE routine_schema = DATABASE()",
                    "DROP PROCEDURE IF EXISTS `%s`");
            dropObjects(statement, "SELECT event_name FROM information_schema.events WHERE event_schema = DATABASE()",
                    "DROP EVENT IF EXISTS `%s`");
            statement.execute("SET FOREIGN_KEY_CHECKS = 1");
        }
    }

    private static void dropObjects(Statement statement, String namesSql, String dropSql) throws Exception {
        java.util.List<String> names = new java.util.ArrayList<>();
        try (ResultSet objects = statement.executeQuery(namesSql)) {
            while (objects.next()) names.add(objects.getString(1));
        }
        for (String name : names) {
            statement.execute(String.format(dropSql, name.replace("`", "``")));
        }
    }

    private static Flyway flywayAt(String target) {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private static String queryString(Statement statement, String sql) throws Exception {
        try (ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static int queryInt(Statement statement, String sql) throws Exception {
        try (ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    @Test
    void 既存JSONの確認が件数と内容そのまま専用表へ移る() throws Exception {
        flywayAt("305").migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO t_engineer (id, tenant_id, full_name, employment_type, status) "
                    + "VALUES (168901, 'default', '移行要員1', '正社員', 'Bench'), "
                    + "(168902, 'tenant-b', '移行要員2', '正社員', 'Bench')");
            String json = "["
                    + "{\"engineerId\":168901,\"workMonth\":\"2026-08\",\"reason\":\"理由1\","
                    + "\"confirmedAt\":\"2026-08-10T12:34:56.123456\",\"confirmedBy\":\"42\"},"
                    + "{\"engineerId\":168902,\"workMonth\":\"2026-08\",\"reason\":\"理由2\","
                    + "\"confirmedAt\":\"2026-08-11T09:00\",\"confirmedBy\":\"43\"},"
                    + "{\"engineerId\":168901,\"workMonth\":\"2026-07\",\"reason\":\"先月の理由\","
                    + "\"confirmedAt\":\"2026-07-10T12:00:00\",\"confirmedBy\":\"42\"},"
                    // 旧コードの LocalDateTime.now().toString() は小数9桁になる。
                    // 6桁に切って移り、NULLにならないこと（PR #1702 review 中1）。
                    + "{\"engineerId\":168901,\"workMonth\":\"2026-06\",\"reason\":\"小数9桁の理由\","
                    + "\"confirmedAt\":\"2026-06-10T07:32:08.856656113\",\"confirmedBy\":\"44\"}"
                    + "]";
            statement.execute("INSERT INTO m_system_config (config_key, config_value, description) VALUES "
                    + "('attendance.discrepancy.confirmed', '" + json + "', '旧JSON') "
                    + "ON DUPLICATE KEY UPDATE config_value = VALUES(config_value)");
        }

        flywayAt("306").migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(4, queryInt(statement,
                    "SELECT COUNT(*) FROM t_attendance_discrepancy_confirmation"),
                    "移行前後で件数が一致する");
            assertEquals("default", queryString(statement,
                    "SELECT tenant_id FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-08'"));
            assertEquals("tenant-b", queryString(statement,
                    "SELECT tenant_id FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168902 AND work_month = '2026-08'"),
                    "tenantは要員の所有tenant");
            assertEquals("理由1", queryString(statement,
                    "SELECT reason FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-08'"));
            assertEquals("42", queryString(statement,
                    "SELECT confirmed_by FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-08'"));
            assertEquals("2026-08-10 12:34:56.123456", queryString(statement,
                    "SELECT DATE_FORMAT(confirmed_at, '%Y-%m-%d %H:%i:%s.%f') "
                            + "FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-08'"));
            assertEquals("先月の理由", queryString(statement,
                    "SELECT reason FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-07'"));
            assertEquals("2026-06-10 07:32:08.856656", queryString(statement,
                    "SELECT DATE_FORMAT(confirmed_at, '%Y-%m-%d %H:%i:%s.%f') "
                            + "FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-06'"),
                    "小数9桁は6桁に切って移り、NULLにならない");
            assertEquals("44", queryString(statement,
                    "SELECT confirmed_by FROM t_attendance_discrepancy_confirmation "
                            + "WHERE engineer_id = 168901 AND work_month = '2026-06'"));
        }
    }

    @Test
    void 壊れたJSONは移行で消えず旧行に残る() throws Exception {
        flywayAt("305").migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO m_system_config (config_key, config_value, description) VALUES "
                    + "('attendance.discrepancy.confirmed', '{broken json', '旧JSON') "
                    + "ON DUPLICATE KEY UPDATE config_value = VALUES(config_value)");
        }

        flywayAt("306").migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(0, queryInt(statement,
                    "SELECT COUNT(*) FROM t_attendance_discrepancy_confirmation"));
            assertEquals("{broken json", queryString(statement,
                    "SELECT config_value FROM m_system_config "
                            + "WHERE config_key = 'attendance.discrepancy.confirmed'"),
                    "元の値は変わらず手で復旧できる");
            assertNull(queryString(statement,
                    "SELECT NULL FROM t_attendance_discrepancy_confirmation LIMIT 1"));
        }
    }
}
