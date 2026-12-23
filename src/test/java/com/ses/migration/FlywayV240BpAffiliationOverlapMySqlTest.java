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
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** V240 が既存の所属の重なりを次の開始日の前日で閉じ、終了日なしの所属を要員ごとに1行だけにすることを確認する（#1002）。 */
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class FlywayV240BpAffiliationOverlapMySqlTest {

    private static final String INSERT =
            "INSERT INTO t_engineer_bp_affiliation (engineer_id, bp_company_id, valid_from, valid_to, deleted_flag) VALUES ";

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_v240")
            .withUsername("root")
            .withPassword("ses");

    @Test
    void 既存の重なりを次の開始日の前日で閉じ終了日なしの所属を一意にする() throws Exception {
        flyway().target("239").load().migrate();
        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            statement.executeUpdate(INSERT
                    // 3社とも終了日なし
                    + "(990001,1,'2026-01-01',NULL,0),(990001,2,'2026-04-01',NULL,0),(990001,3,'2026-07-01',NULL,0),"
                    // 終了日が次の開始日に掛かる行と、間の空いた行
                    + "(990002,1,'2026-01-01','2026-05-31',0),(990002,2,'2026-05-01','2026-06-30',0),(990002,3,'2026-08-01',NULL,0),"
                    // 論理削除した行は、次の所属として数えず、値も変えない
                    + "(990003,1,'2026-01-01',NULL,0),(990003,2,'2026-02-01',NULL,1)");
        }

        flyway().load().migrate();

        try (Connection connection = MYSQL.createConnection(""); Statement statement = connection.createStatement()) {
            assertEquals(List.of("2026-03-31", "2026-06-30", "null"), ends(statement, 990001));
            assertEquals(List.of("2026-04-30", "2026-06-30", "null"), ends(statement, 990002));
            assertEquals(List.of("null", "null"), ends(statement, 990003));
            assertThrows(SQLIntegrityConstraintViolationException.class,
                    () -> statement.executeUpdate(INSERT + "(990001,4,'2026-09-01',NULL,0)"));
        }
    }

    private static List<String> ends(Statement statement, long engineerId) throws Exception {
        List<String> ends = new ArrayList<>();
        try (ResultSet result = statement.executeQuery("SELECT valid_to FROM t_engineer_bp_affiliation WHERE engineer_id = "
                + engineerId + " ORDER BY valid_from")) {
            while (result.next()) {
                ends.add(String.valueOf(result.getString(1)));
            }
        }
        return ends;
    }

    private static FluentConfiguration flyway() {
        return Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .javaMigrations(new V74_3__crm_lead_search_key_nfkc());
    }
}
