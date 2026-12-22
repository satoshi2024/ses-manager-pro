package com.ses.test;

import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.Container.ExecResult;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 標準構成の {@code @SpringBootTest} 実 MySQL テスト間で共有するシングルトン MySQL コンテナ。
 *
 * <p>JVM 内で 1 回だけコンテナを起動して Flyway 既定マイグレーション（{@code classpath:db/migration}）を適用し、
 * その状態を {@code mysqldump} テンプレートとして保存する。各テストクラスには独立した新規データベースへ
 * テンプレートを復元して渡すため、クラス単位のコンテナ冷起動・全量 Flyway 再適用コストを削減しつつ分離を維持する。</p>
 *
 * <p>前提: {@code -Pmysql-tests} は逐次実行であり、{@link ContainerBoundContextCloseListener} が
 * 各クラス終了時に Spring context と HikariCP pool を閉じる。</p>
 */
public final class SharedMySqlTestContainer {

    private static final String TEMPLATE_DB = "ses_template";
    private static final String TEMPLATE_DUMP = "/tmp/ses_template.sql";
    private static final String USERNAME = "root";
    private static final String PASSWORD = "ses";

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private static MySQLContainer<?> container;
    private static RuntimeException initializationFailure;
    private static String previousDatabase;

    private SharedMySqlTestContainer() {
    }

    /**
     * テンプレート DB から新規の隔離データベースを作成し、Spring datasource / Flyway property を登録する。
     */
    public static synchronized void registerMigratedDatabase(DynamicPropertyRegistry registry, String prefix) {
        ensureInitialized();

        if (previousDatabase != null) {
            executeAdminSql(container, "DROP DATABASE IF EXISTS `" + previousDatabase + "`");
            previousDatabase = null;
        }

        String dbName = buildDatabaseName(prefix);
        executeAdminSql(container, "CREATE DATABASE `" + dbName + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        restoreTemplate(dbName);
        previousDatabase = dbName;

        String jdbcUrl = replaceDatabaseName(container.getJdbcUrl(), TEMPLATE_DB, dbName);
        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> USERNAME);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.datasource.driver-class-name", container::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private static void ensureInitialized() {
        if (container != null) {
            return;
        }
        if (initializationFailure != null) {
            // 初期化に失敗したまま「初期化済み」とみなすと、後続クラスはテンプレート復元の
            // 失敗など本来と違うエラーで落ちて原因が隠れる。最初の例外を保持して投げ直す。
            throw new IllegalStateException(
                    "共有 MySQL コンテナの初期化は前回失敗しています（本来の原因は cause を参照）",
                    initializationFailure);
        }
        MySQLContainer<?> started = new MySQLContainer<>(MySqlTestImages.image())
                .withDatabaseName(TEMPLATE_DB)
                .withUsername(USERNAME)
                .withPassword(PASSWORD);
        try {
            started.start();
            executeAdminSql(started,
                    "ALTER DATABASE `" + TEMPLATE_DB + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            Flyway.configure()
                    .dataSource(started.getJdbcUrl(), USERNAME, PASSWORD)
                    .locations("classpath:db/migration")
                    .outOfOrder(false)
                    .load()
                    .migrate();
            dumpTemplate(started);
        } catch (RuntimeException | Error ex) {
            initializationFailure = ex instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("共有 MySQL コンテナの初期化に失敗しました", ex);
            try {
                started.stop();
            } catch (RuntimeException stopEx) {
                ex.addSuppressed(stopEx);
            }
            throw ex;
        }
        // migrate と dump まで成功してから初めて初期化済みとして公開する
        container = started;
    }

    private static void dumpTemplate(MySQLContainer<?> target) {
        String cmd = "MYSQL_PWD='" + PASSWORD + "' mysqldump -u" + USERNAME
                + " --single-transaction --routines --triggers --no-create-db --no-tablespaces"
                + " --default-character-set=utf8mb4 " + TEMPLATE_DB + " > " + TEMPLATE_DUMP;
        execChecked(target, cmd, "テンプレート DB の mysqldump に失敗しました");
    }

    private static void restoreTemplate(String dbName) {
        String cmd = "MYSQL_PWD='" + PASSWORD + "' mysql -u" + USERNAME
                + " --default-character-set=utf8mb4 " + dbName + " < " + TEMPLATE_DUMP;
        execChecked(container, cmd, "テンプレート DB の復元に失敗しました: " + dbName);
    }

    private static void execChecked(MySQLContainer<?> target, String shellCommand, String errorPrefix) {
        try {
            ExecResult result = target.execInContainer("sh", "-c", shellCommand);
            if (result.getExitCode() != 0) {
                throw new IllegalStateException(errorPrefix
                        + " (exit=" + result.getExitCode() + ")\nstdout:\n" + result.getStdout()
                        + "\nstderr:\n" + result.getStderr());
            }
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(errorPrefix, ex);
        }
    }

    private static void executeAdminSql(MySQLContainer<?> target, String sql) {
        try (Connection connection = DriverManager.getConnection(target.getJdbcUrl(), USERNAME, PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (Exception ex) {
            throw new IllegalStateException("共有 MySQL コンテナの管理 SQL に失敗しました: " + sql, ex);
        }
    }

    private static String buildDatabaseName(String prefix) {
        String clean = sanitize(prefix);
        String name = "ses_t_" + SEQUENCE.incrementAndGet() + "_" + clean;
        return name.length() > 60 ? name.substring(0, 60) : name;
    }

    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return "db";
        }
        String sanitized = value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_").replaceAll("_+", "_");
        sanitized = sanitized.replaceAll("^_+|_+$", "");
        return sanitized.isEmpty() ? "db" : sanitized;
    }

    private static String replaceDatabaseName(String jdbcUrl, String fromDb, String toDb) {
        int qIdx = jdbcUrl.indexOf('?');
        String base = qIdx >= 0 ? jdbcUrl.substring(0, qIdx) : jdbcUrl;
        String query = qIdx >= 0 ? jdbcUrl.substring(qIdx) : "";
        String suffix = "/" + fromDb;
        if (!base.endsWith(suffix)) {
            throw new IllegalStateException("想定外の JDBC URL 形式です（末尾が " + suffix + " ではない）: " + jdbcUrl);
        }
        return base.substring(0, base.length() - suffix.length()) + "/" + toDb + query;
    }
}
