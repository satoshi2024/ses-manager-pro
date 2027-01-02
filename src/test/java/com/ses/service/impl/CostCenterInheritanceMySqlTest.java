package com.ses.service.impl;

import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 原価部門の引き継ぎ（#1892）の同じ試験を、本番と同じ移行（Flyway）をした実 MySQL で通す。
 * 表は Flyway が作るため、親の H2 用の script は流さない。
 */
@Tag("mysql")
@Testcontainers
@Sql(statements = "SELECT 1")
class CostCenterInheritanceMySqlTest extends CostCenterInheritanceH2Test {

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
}
