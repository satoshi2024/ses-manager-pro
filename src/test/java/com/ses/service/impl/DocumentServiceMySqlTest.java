package com.ses.service.impl;

import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlGroup;
import org.springframework.test.context.transaction.TestTransaction;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 文書台帳の登録と、生成文書の新しい版の同じ試験（#1879）を、本番と同じ移行（Flyway）をした実 MySQL で通す。
 * 登録は独立した transaction で commit される。試験の transaction の中からは見えないため、試験の transaction は先に終える。
 */
@Tag("mysql")
@Testcontainers
@SqlGroup(@Sql(statements = {
        "DELETE FROM t_document_disposal_request",
        "DELETE FROM t_document_link",
        "DELETE FROM t_document_version",
        "DELETE FROM t_document"}))
class DocumentServiceMySqlTest extends DocumentServiceImplH2Test {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image()).withCommand("--skip-log-bin");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @BeforeEach
    void endTestTransaction() {
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }
}
