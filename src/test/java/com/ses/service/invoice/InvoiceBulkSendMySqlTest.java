package com.ses.service.invoice;

import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 請求書の一括送付の同じ試験を、本番と同じ移行（Flyway）をした実 MySQL で通す（#1894）。
 * H2 は readOnly の transaction の書き込みと lock を断らないため、確認の画面が全て失敗する不具合を見つけられなかった。
 */
@Tag("mysql")
@Testcontainers
class InvoiceBulkSendMySqlTest extends InvoiceBulkSendIntegrationTest {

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
