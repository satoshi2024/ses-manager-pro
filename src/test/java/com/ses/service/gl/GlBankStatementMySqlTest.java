package com.ses.service.gl;

import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlGroup;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 入出金明細の照合と1入金の分割の同じ試験を、本番と同じ移行（Flyway）をした実 MySQL で通す。
 * 親の試験は毎回データを消して作り直し、必須の列も省く。この使い捨ての DB に限り、追記のみの trigger を外し、
 * 外部キーと strict mode を緩める。権限の seed は Flyway が入れるため、H2 用の script は流さない。
 */
@Tag("mysql")
@Testcontainers
@SqlGroup(@Sql(statements = {
        "DROP TRIGGER IF EXISTS trg_gl_line_no_delete",
        "DROP TRIGGER IF EXISTS trg_gl_entry_no_delete",
        "DROP TRIGGER IF EXISTS trg_gl_entry_no_update",
        "DROP TRIGGER IF EXISTS trg_gl_master_history_no_delete",
        "DROP TRIGGER IF EXISTS trg_gl_period_event_no_delete"}))
class GlBankStatementMySqlTest extends GlBankStatementH2IntegrationTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image()).withCommand(
            "--skip-log-bin", "--sql-mode=ONLY_FULL_GROUP_BY");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + "?sessionVariables=foreign_key_checks=0");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("spring.flyway.enabled", () -> "true");
    }
}
