package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.config.DatabaseChangeMark;
import com.ses.migration.PrivacyJournalFlywayJobConfig;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 保全の記録の DB（Journal）向け migrator の実 MySQL 試験。
 * {@link MigratorMySqlTest} から分離し、別の CI shard で並列実行できるようにする。
 */
@Tag("mysql")
@Testcontainers
class MigratorJournalMySqlTest {

    private static final String JOURNAL_PRIVILEGES = "CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE";
    private static final String JOURNAL_CHARSET = "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin";
    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();

    private static final MigratorTestTls TLS = tls();

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> JOURNAL = server();

    @TempDir
    Path work;

    private final String dbPassword = MigratorApplicationTest.secret();
    private final String plain = MigratorApplicationTest.secret();
    private final String hash = BCRYPT.encode(plain);
    private final List<Process> children = Collections.synchronizedList(new ArrayList<>());
    private int sequence;

    private static MigratorTestTls tls() {
        try {
            Path target = Files.createDirectories(Path.of("target")).toAbsolutePath();
            return MigratorTestTls.create(Files.createTempDirectory(target, "ses-migrator-journal-tls-"),
                    DockerClientFactory.instance().dockerHostIpAddress());
        } catch (Exception failure) {
            throw new IllegalStateException("試験の TLS を作れません", failure);
        }
    }

    private static MySQLContainer<?> server() {
        try {
            return new MySQLContainer<>(MySqlTestImages.image())
                    .withDatabaseName("ses_migrator_admin")
                    .withUsername("root")
                    .withPassword("ses")
                    .withCopyToContainer(Transferable.of(TLS.certificateAuthority(), 0644), "/ses-tls/ca.pem")
                    .withCopyToContainer(Transferable.of(TLS.serverCertificate(), 0644), "/ses-tls/server-cert.pem")
                    .withCopyToContainer(Transferable.of(TLS.serverKey(), 0644), "/ses-tls/server-key.pem")
                    .withCommand("--log-bin=ses-bin", "--log-bin-trust-function-creators=1", "--innodb-flush-log-at-trx-commit=1",
                            "--sync-binlog=1", "--innodb-doublewrite=OFF", "--innodb-print-all-deadlocks=1", "--ssl-ca=/ses-tls/ca.pem",
                            "--ssl-cert=/ses-tls/server-cert.pem", "--ssl-key=/ses-tls/server-key.pem")
                    .withStartupTimeout(Duration.ofMinutes(10))
                    .withStartupAttempts(3);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @BeforeAll
    static void 本番と同じserverの設定にする() throws Exception {
        root(JOURNAL, "SET GLOBAL time_zone = 'Asia/Tokyo'", "SET GLOBAL require_secure_transport = ON");
    }

    @BeforeEach
    void 変更のlockが空くまで待つ() throws Exception {
        free(JOURNAL, "ses_migrator_journal");
    }

    @AfterEach
    void 子のprocessを終わらせる() throws Exception {
        for (Process child : List.copyOf(children)) {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
            assertThat(child.waitFor(60, TimeUnit.SECONDS)).as("子の process が終わる").isTrue();
        }
    }

    /** 変更の前に、別の接続が履歴表を transaction の中で読んだまま: 止まり続けず、始めていないと確かめて終わる（そのまま実行し直せる）。 */
    @Test
    @Timeout(value = 500, unit = TimeUnit.SECONDS)
    void 始めの印を書けない時は止まり続けず変更を始めずに終わる() throws Exception {
        Target target = target(JOURNAL, "journal_busy", JOURNAL_CHARSET, JOURNAL_PRIVILEGES);
        String app = "--app-server-uuid=" + UUID.randomUUID();
        String appHost = "--app-db-host=app-db.example";
        assertExit(0, run(target, "journal", "migrate", "--mode=fresh", app, appHost));
        String[] upgrade = {"journal", "migrate", "--mode=upgrade", "--from-version=1", app, appHost};
        try (Connection reader = connect(JOURNAL); Statement statement = reader.createStatement()) {
            reader.setAutoCommit(false);
            statement.executeQuery("SELECT COUNT(*) FROM journal_busy.flyway_schema_history_privacy_journal").close();

            MigratorProcess.Result busy = refused(5, target, upgrade);

            assertThat(busy.evidence().path("message").asText()).contains("適用の記録の表を他の接続が使っている").contains("変更を始めませんでした");
            assertThat(busy.output()).contains("（1 / 3 回目）").contains("（2 / 3 回目）");
            assertThat(busy.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
            assertThat(busy.evidence().path("recovery").path("rerunAsIs").asBoolean()).isTrue();
            assertThat(text(JOURNAL, "SELECT table_comment FROM information_schema.tables WHERE table_schema = 'journal_busy' "
                    + "AND table_name = 'flyway_schema_history_privacy_journal'")).as("印を書いていない").isEmpty();
            reader.rollback();
        }
        assertExit(0, run(target, upgrade));
    }

    @Test
    @Timeout(value = 400, unit = TimeUnit.SECONDS)
    void 保全の記録のDBを別のinstanceに作り条件に合わなければ拒む() throws Exception {
        Target target = target(JOURNAL, "privacy_journal", JOURNAL_CHARSET, JOURNAL_PRIVILEGES);
        String app = "--app-server-uuid=" + UUID.randomUUID();
        String own = "--app-server-uuid=" + text(JOURNAL, "SELECT @@server_uuid");
        String appHost = "--app-db-host=app-db.example";

        // 業務の DB と同じ instance・業務の schema・権限の過不足・server の設定
        assertThat(failedTitles(refused(3, target, "journal", "migrate", "--mode=fresh", own, appHost)))
                .containsExactly("業務の DB とは別の DB instance");
        refused(3, target, "journal", "migrate", "--mode=fresh", app, "--app-db-host=" + JOURNAL.getHost());
        around(JOURNAL, "CREATE TABLE privacy_journal.sys_user (id INT)", "DROP TABLE privacy_journal.sys_user",
                () -> assertThat(failedTitles(refused(3, target, "journal", "migrate", "--mode=fresh", app, appHost)))
                        .contains("schema に業務の表が無い"));
        for (String[] change : new String[][]{
                {"GRANT TRIGGER ON privacy_journal.* TO 'mig_privacy_journal'@'%'", "REVOKE TRIGGER ON privacy_journal.* FROM 'mig_privacy_journal'@'%'",
                        "GRANT と REVOKE"},
                {"SET GLOBAL sync_binlog = 0", "SET GLOBAL sync_binlog = 1", "sync_binlog を 1"},
                {"SET GLOBAL innodb_flush_log_at_trx_commit = 2", "SET GLOBAL innodb_flush_log_at_trx_commit = 1", "innodb_flush_log_at_trx_commit を 1"}}) {
            around(JOURNAL, change[0], change[1], () -> assertThat(failed(refused(3, target, "journal", "migrate", "--mode=fresh", app, appHost)))
                    .singleElement().satisfies(check -> assertThat(check.path("fix").asText()).contains(change[2])));
        }
        refused(7, target, "journal", "verify", "--mode=fresh", app, appHost);
        // 業務の命令は、保全の記録の利用者・schema では動かない
        refused(3, target.hash(hash), "migrate", "--mode=fresh");

        MigratorProcess.Result created = run(target, "journal", "migrate", "--mode=fresh", app, appHost);
        assertExit(0, created);
        assertThat(created.evidence().path("schema").path("latestVersion").asText()).isEqualTo("1");
        assertThat(created.evidence().path("schema").path("tables").asLong()).isEqualTo(6);
        assertThat(journalComment()).isEmpty();
        assertThat(text(JOURNAL, "SELECT GROUP_CONCAT(table_name ORDER BY table_name) FROM information_schema.tables "
                + "WHERE table_schema = 'privacy_journal'"))
                .isEqualTo("flyway_schema_history_privacy_journal,pj_action,pj_command,pj_event,pj_head,pj_lease");

        assertExit(0, run(target, "journal", "verify", "--mode=fresh", app, appHost));
        refused(3, target, "journal", "migrate", "--mode=fresh", app, appHost);
        MigratorProcess.Result upgraded = run(target, "journal", "migrate", "--mode=upgrade", "--from-version=1", app, appHost);
        assertExit(0, upgraded);
        assertThat(upgraded.evidence().path("schema").path("appliedVersioned").asLong()).isZero();
        assertThat(upgraded.evidence().path("schema").path("journalBefore").path("heads").asText()).isEqualTo("0");
        assertThat(journalComment()).isEmpty();

        around(JOURNAL, "CREATE TABLE privacy_journal.unexpected (id INT)", "DROP TABLE privacy_journal.unexpected",
                () -> refused(7, target, "journal", "verify", "--mode=upgrade", app, appHost));
        // 決めた 9 権限では trigger が見えない。在っても「trigger が無い」と合格にせず、確かめていないと書く
        around(JOURNAL, "CREATE TRIGGER privacy_journal.unseen BEFORE INSERT ON privacy_journal.pj_event FOR EACH ROW SET @x = 1",
                "DROP TRIGGER privacy_journal.unseen", () -> {
                    MigratorProcess.Result verified = run(target, "journal", "verify", "--mode=upgrade", app, appHost);
                    assertExit(0, verified);
                    List<JsonNode> checks = MigratorProcess.checks(verified.output());
                    assertThat(checks).noneMatch(check -> check.path("ok").asBoolean(false) && check.toString().contains("trigger"));
                    assertThat(checks).anyMatch(check -> check.path("ok").isNull() && check.path("observed").asText().contains("trigger・routine・event"));
                    assertThat(verified.evidence().path("schema").has("triggers")).isFalse();
                });
        // 途中の更新の失敗: 戻す前に、記録が増えていないことを確かめさせる
        Path extra = work.resolve("extra-journal");
        Files.createDirectories(extra.resolve("db/privacy-journal"));
        Files.writeString(extra.resolve("db/privacy-journal/V99999__broken.sql"), "SELECT * FROM migrator_no_such_table;\n");
        MigratorProcess.Result broken = process(target).classPath(extra)
                .run(target.args("journal", "migrate", "--mode=upgrade", "--from-version=1", app, appHost));
        assertExit(6, broken);
        assertThat(broken.evidence().path("recovery").path("next").asText()).contains("保全の記録が増えていないこと").contains("戻さずに");
        assertThat(broken.evidence().path("schema").path("journalAfter")).isEqualTo(broken.evidence().path("schema").path("journalBefore"));
        assertThat(journalComment()).startsWith("SES_MIGRATOR|upgrade|APPLYING|1");
        refused(3, target, "journal", "migrate", "--mode=upgrade", "--from-version=1", app, appHost);
        root(JOURNAL, "DELETE FROM privacy_journal.flyway_schema_history_privacy_journal WHERE success = 0");
        // 専用の Flyway job（Maven）も、途中の印があれば始めない
        assertThatThrownBy(() -> PrivacyJournalFlywayJobConfig.configure("jdbc:mysql://" + JOURNAL.getHost() + ":" + JOURNAL.getFirstMappedPort()
                + "/privacy_journal?sslMode=REQUIRED", "root", "ses").load().migrate()).isInstanceOf(FlywayException.class)
                .hasMessageContaining(DatabaseChangeMark.UNFINISHED_PREFIX);
        root(JOURNAL, "ALTER TABLE privacy_journal.flyway_schema_history_privacy_journal COMMENT = ''");
        // 記録を始めた後: 初回の確認は不合格、更新の後の確認は問わない。失敗した初回の作成とは見なさない
        root(JOURNAL, "INSERT INTO privacy_journal.pj_head (tenant_id, subject_ref, revision, event_hash, held, lease_generation) "
                + "VALUES ('default', 'x', 1, REPEAT('0', 64), 0, 0)");
        refused(7, target, "journal", "verify", "--mode=fresh", app, appHost);
        assertExit(0, run(target, "journal", "verify", "--mode=upgrade", app, appHost));
        assertThat(refused(3, target, "journal", "migrate", "--mode=fresh", app, appHost).evidence().path("recovery").path("next").asText())
                .contains("作成済みです。削除しないでください");
    }

    private record Target(Map<String, String> values, String host, String schema) {
        Target with(String name, String value) {
            Map<String, String> copy = new LinkedHashMap<>(values);
            copy.put(name, value);
            return new Target(copy, host, schema);
        }

        Target hash(String hash) {
            return with(MigratorEnvironment.ADMIN_HASH, hash);
        }

        String[] args(String... args) {
            List<String> all = new ArrayList<>(List.of(args));
            all.add("--expect-host=" + host);
            all.add("--expect-schema=" + schema);
            return all.toArray(String[]::new);
        }
    }

    private interface Body {
        void run() throws Exception;
    }

    private static void around(MySQLContainer<?> server, String apply, String restore, Body body) throws Exception {
        root(server, apply);
        try {
            body.run();
        } finally {
            root(server, restore);
        }
    }

    private Target target(MySQLContainer<?> server, String schema, String charset, String privileges) throws Exception {
        root(server, "CREATE DATABASE " + schema + " " + charset,
                "CREATE USER 'mig_" + schema + "'@'%' IDENTIFIED BY '" + dbPassword + "' REQUIRE SSL",
                "GRANT " + privileges + " ON " + schema + ".* TO 'mig_" + schema + "'@'%'");
        Map<String, String> values = new LinkedHashMap<>();
        String host = server.getHost() + ":" + server.getFirstMappedPort();
        values.put(MigratorEnvironment.URL, "jdbc:mysql://" + host + "/" + schema + "?sslMode=VERIFY_IDENTITY" + TLS.trustParameters()
                + "&serverTimezone=Asia/Tokyo");
        values.put(MigratorEnvironment.USER, "mig_" + schema);
        values.put(MigratorEnvironment.PASSWORD, dbPassword);
        return new Target(values, host, schema);
    }

    private MigratorProcess process(Target target) {
        return new MigratorProcess(work.resolve("run-" + sequence++)).env(target.values()).timeoutSeconds(600).onStart(children::add);
    }

    private MigratorProcess.Result run(Target target, String... args) throws Exception {
        return process(target).run(target.args(args));
    }

    private MigratorProcess.Result refused(int expected, Target target, String... args) throws Exception {
        MigratorProcess.Result result = run(target, args);
        assertExit(expected, result);
        return result;
    }

    private void assertExit(int expected, MigratorProcess.Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
        assertClean(result);
    }

    private void assertClean(MigratorProcess.Result result) {
        MigratorApplicationTest.assertNoSecret(result.output(), dbPassword, plain, hash);
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "$2a$", "runbook", ".kiro");
    }

    private static List<JsonNode> failed(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream()
                .filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean()).toList();
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        return failed(result).stream().map(check -> check.path("title").asText()).toList();
    }

    private static String journalComment() throws SQLException {
        return text(JOURNAL, "SELECT table_comment FROM information_schema.tables WHERE table_schema = 'privacy_journal' "
                + "AND table_name = 'flyway_schema_history_privacy_journal'");
    }

    private static Connection connect(MySQLContainer<?> server) throws SQLException {
        return DriverManager.getConnection(server.getJdbcUrl(), "root", "ses");
    }

    private static void root(MySQLContainer<?> server, String... statements) throws SQLException {
        try (Connection connection = connect(server); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static String text(MySQLContainer<?> server, String sql) throws SQLException {
        try (Connection connection = connect(server); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        }
    }

    private static List<List<String>> rows(MySQLContainer<?> server, String sql) throws SQLException {
        try (Connection connection = connect(server); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            List<List<String>> rows = new ArrayList<>();
            while (result.next()) {
                List<String> row = new ArrayList<>();
                for (int column = 1; column <= result.getMetaData().getColumnCount(); column++) {
                    row.add(result.getString(column));
                }
                rows.add(row);
            }
            return rows;
        }
    }

    private static String state(MySQLContainer<?> server) {
        StringBuilder text = new StringBuilder();
        for (String[] query : new String[][]{
                {"接続（id・user・command・time・state・info）", "SELECT id, user, command, time, state, LEFT(COALESCE(info, ''), 160) "
                        + "FROM information_schema.processlist ORDER BY id"},
                {"lock（持ち主の接続・種類・schema・名前・型・状態）", "SELECT t.processlist_id, l.object_type, COALESCE(l.object_schema, ''), "
                        + "COALESCE(l.object_name, ''), l.lock_type, l.lock_status FROM performance_schema.metadata_locks l "
                        + "LEFT JOIN performance_schema.threads t ON t.thread_id = l.owner_thread_id "
                        + "WHERE l.object_type = 'USER LEVEL LOCK' OR l.object_name LIKE 'flyway_schema_history%' ORDER BY 1"},
                {"IS_USED_LOCK（DDL・Journal）", "SELECT IS_USED_LOCK('ses_backup_ddl_freeze'), IS_USED_LOCK('ses_migrator_journal')"}}) {
            text.append(query[0]).append('\n');
            try {
                rows(server, query[1]).forEach(row -> text.append("  ").append(row).append('\n'));
            } catch (SQLException failure) {
                text.append("  （読めない: ").append(failure.getMessage()).append("）\n");
            }
        }
        return text.toString();
    }

    private static void free(MySQLContainer<?> server, String lock) throws Exception {
        for (int attempt = 0; attempt < 600; attempt++) {
            if (text(server, "SELECT IS_USED_LOCK('" + lock + "')") == null) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("前の試験の lock " + lock + " が空かない。server の状態:\n" + state(server));
    }
}
