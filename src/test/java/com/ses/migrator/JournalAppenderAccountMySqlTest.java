package com.ses.migrator;

import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 保全の記録の DB の app 用の利用者（{@code journal accounts create|check --app-user}）を、class から別の process で動かし、実 MySQL で確かめる。
 * 表の単位の権限だけで作り（表が無ければ何も変えずに止まる）、何度実行しても同じで、足りない権限だけを付け、余分な権限は外さずに止まる。
 * server は本番（RDS）と同じ条件（binlog・日本時間・{@code require_secure_transport}・{@code sslMode=VERIFY_IDENTITY}）。container の root を
 * RDS の master に見立てる。
 */
@Tag("mysql")
@Testcontainers
class JournalAppenderAccountMySqlTest {

    private static final String MASTER_PASSWORD = "root-only-in-this-journal-test";
    private static final String SCHEMA = "privacy_journal";
    private static final String APPENDER = "ses_journal_appender";
    private static final String OTHER_SERVER = "--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562";
    private static final MigratorTestTls TLS = tls();

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> MYSQL = server();

    @TempDir
    Path work;

    private final String migratorPassword = MigratorApplicationTest.secret();
    private final String appPassword = MigratorApplicationTest.secret();
    private final List<Process> children = Collections.synchronizedList(new ArrayList<>());
    private final java.util.concurrent.atomic.AtomicInteger sequence = new java.util.concurrent.atomic.AtomicInteger();

    private static MigratorTestTls tls() {
        try {
            Path target = Files.createDirectories(Path.of("target")).toAbsolutePath();
            return MigratorTestTls.create(Files.createTempDirectory(target, "ses-journal-appender-tls-"),
                    DockerClientFactory.instance().dockerHostIpAddress());
        } catch (Exception failure) {
            throw new IllegalStateException("試験の TLS を作れません", failure);
        }
    }

    private static MySQLContainer<?> server() {
        try {
            return new MySQLContainer<>(MySqlTestImages.image())
                    .withDatabaseName("ses_journal_admin")
                    .withUsername("root")
                    .withPassword(MASTER_PASSWORD)
                    .withCopyToContainer(Transferable.of(TLS.certificateAuthority(), 0644), "/ses-tls/ca.pem")
                    .withCopyToContainer(Transferable.of(TLS.serverCertificate(), 0644), "/ses-tls/server-cert.pem")
                    .withCopyToContainer(Transferable.of(TLS.serverKey(), 0644), "/ses-tls/server-key.pem")
                    .withCommand("--log-bin=ses-bin", "--log-bin-trust-function-creators=1", "--innodb-flush-log-at-trx-commit=1",
                            "--sync-binlog=1", "--innodb-doublewrite=OFF", "--ssl-ca=/ses-tls/ca.pem",
                            "--ssl-cert=/ses-tls/server-cert.pem", "--ssl-key=/ses-tls/server-key.pem")
                    .withStartupTimeout(Duration.ofMinutes(10))
                    .withStartupAttempts(3);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @BeforeAll
    static void 本番と同じserverの設定にする() throws Exception {
        // RDS と同じく、master の名前の利用者は1つの接続元だけにする
        root("SET GLOBAL time_zone = 'Asia/Tokyo'", "SET GLOBAL require_secure_transport = ON", "DROP USER IF EXISTS 'root'@'localhost'");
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

    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void app用の利用者を表を作った後に表ごとの権限で作り何度実行しても同じで過不足を確かめる() throws Exception {
        Map<String, String> environment = environment();
        String cidr = clientCidr();
        String user = "'" + APPENDER + "'@'" + cidr + "'";

        // 1. DB の変更に使う利用者と schema（app 用の利用者は付けない。CloudFormation の task は、ここでも app の username・password を渡す）
        exit(0, environment, "create");
        // 2. 表がまだ無い: app 用の利用者を付けると、何も変えずに止まる
        assertThat(failedTitles(exit(3, environment, "create", "--app-user=" + APPENDER)))
                .containsExactly("app 用の利用者に権限を付ける表がある（保全の記録の DB を作った後）");
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user = '" + APPENDER + "'")).as("何も変えていない").isZero();
        assertThat(failedTitles(exit(7, environment, "check", "--app-user=" + APPENDER)))
                .contains("app 用の利用者に権限を付ける表がある（保全の記録の DB を作った後）", "app 用の利用者が期待とちょうど同じ");

        // 3. 保全の記録の DB を作る（DB の変更に使う利用者で）
        Map<String, String> migrate = new LinkedHashMap<>(environment);
        List.of(MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD,
                MigratorEnvironment.APP_USER, MigratorEnvironment.APP_PASSWORD).forEach(migrate::remove);
        migrate.put(MigratorEnvironment.USER, "jap_migrator");
        migrate.put(MigratorEnvironment.PASSWORD, migratorPassword);
        assertExit(0, process(migrate, "journal", "migrate", "--expect-host=" + host(), "--expect-schema=" + SCHEMA, "--app-db-host=app-db.example",
                "--mode=fresh", OTHER_SERVER));

        // 4a. --app-user が secret の username と違えば、何も変えずに止まる（app は secret の username で接続するため）
        Map<String, String> otherName = new LinkedHashMap<>(environment);
        otherName.put(MigratorEnvironment.APP_USER, "nf07_journal_appender");
        for (String action : List.of("create", "check")) {
            assertThat(exit(2, otherName, action, "--app-user=" + APPENDER).output()).as(action)
                    .contains("環境変数 " + MigratorEnvironment.APP_USER + "（app が保全の記録の DB へ接続する利用者");
        }
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user IN ('" + APPENDER + "', 'nf07_journal_appender')")).as("何も変えていない").isZero();

        // 4. 作る: CREATE USER と表ごとの GRANT（6 表）。schema の単位の権限・DELETE は付けない
        MigratorProcess.Result created = exit(0, environment, "create", "--app-user=" + APPENDER);
        assertThat(created.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(7);
        assertThat(passed(created)).contains("app 用の利用者で接続でき、権限が決めた 6 の表の権限とちょうど同じ");
        String to = " TO `" + APPENDER + "`@`" + cidr + "`";
        assertThat(grants(cidr)).containsExactlyInAnyOrder("GRANT USAGE ON *.*" + to,
                "GRANT SELECT ON `" + SCHEMA + "`.`flyway_schema_history_privacy_journal`" + to,
                "GRANT SELECT, INSERT ON `" + SCHEMA + "`.`pj_action`" + to,
                "GRANT SELECT, INSERT ON `" + SCHEMA + "`.`pj_command`" + to,
                "GRANT SELECT, INSERT ON `" + SCHEMA + "`.`pj_event`" + to,
                "GRANT SELECT, INSERT, UPDATE ON `" + SCHEMA + "`.`pj_head`" + to,
                "GRANT SELECT, INSERT ON `" + SCHEMA + "`.`pj_lease`" + to);
        assertThat(text("SELECT ssl_type FROM mysql.user WHERE user = '" + APPENDER + "'")).isEqualTo("ANY");
        // app 用の利用者は、記録を消せず、表を作れない
        try (Connection appender = DriverManager.getConnection("jdbc:mysql://" + host() + "/" + SCHEMA + "?sslMode=REQUIRED", APPENDER, appPassword);
             Statement statement = appender.createStatement()) {
            assertThat(statement.executeQuery("SELECT COUNT(*) FROM pj_event").next()).isTrue();
            for (String refused : List.of("DELETE FROM pj_event WHERE 1 = 0", "UPDATE pj_event SET revision = revision WHERE 1 = 0",
                    "CREATE TABLE pj_extra (id INT)")) {
                assertThatThrownBy(() -> statement.execute(refused)).as(refused).isInstanceOfSatisfying(SQLException.class,
                        failure -> assertThat(failure.getErrorCode()).as(refused).isIn(1142, 1044));
            }
        }

        // 5. 何度実行しても同じ。check は app 用の利用者を付けても付けなくても通る（付けなければ、正当な追記の利用者として記録する）
        MigratorProcess.Result again = exit(0, environment, "create", "--app-user=" + APPENDER);
        assertThat(again.evidence().path("schema").path("accountChanges").asInt(-1)).isZero();
        exit(0, environment, "check", "--app-user=" + APPENDER);
        assertThat(exit(0, environment, "check").output()).contains(APPENDER);

        // 6. 足りない権限は create が付け直す（check は違いとして不合格）
        root("REVOKE UPDATE ON " + SCHEMA + ".pj_head FROM " + user);
        assertThat(observed(exit(7, environment, "check", "--app-user=" + APPENDER), "app 用の利用者が期待とちょうど同じ"))
                .contains("表 pj_head の権限を付ける（UPDATE）");
        MigratorProcess.Result repaired = exit(0, environment, "create", "--app-user=" + APPENDER);
        assertThat(repaired.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(1);
        assertThat(grants(cidr)).contains("GRANT SELECT, INSERT, UPDATE ON `" + SCHEMA + "`.`pj_head`" + to);

        // 7. 余分な権限（DELETE・schema の単位・列の単位）は、外さずに止まる
        for (String[] extra : new String[][]{
                {"GRANT DELETE ON " + SCHEMA + ".pj_event TO " + user, "REVOKE DELETE ON " + SCHEMA + ".pj_event FROM " + user, "pj_event の DELETE"},
                {"GRANT SELECT ON " + SCHEMA + ".* TO " + user, "REVOKE SELECT ON " + SCHEMA + ".* FROM " + user, "schema の単位の権限"},
                {"GRANT UPDATE (revision) ON " + SCHEMA + ".pj_event TO " + user, "REVOKE UPDATE (revision) ON " + SCHEMA + ".pj_event FROM " + user,
                        "列・routine の単位の権限"}}) {
            around(extra[0], extra[1], () -> {
                List<String> before = grants(cidr);
                assertThat(observed(exit(3, environment, "create", "--app-user=" + APPENDER), "app 用の利用者を作れるか、そのまま使える"))
                        .as(extra[0]).contains(extra[2]);
                assertThat(grants(cidr)).as("外さない: " + extra[0]).isEqualTo(before);
                assertThat(failedTitles(exit(7, environment, "check", "--app-user=" + APPENDER))).as(extra[0]).contains("app 用の利用者が期待とちょうど同じ");
            });
        }

        // 8. secret の password が今の利用者の物と違えば、password を替えずに確認で止まる
        Map<String, String> wrong = new LinkedHashMap<>(environment);
        wrong.put(MigratorEnvironment.APP_PASSWORD, MigratorApplicationTest.secret());
        assertThat(failedTitles(exit(7, wrong, "create", "--app-user=" + APPENDER)))
                .containsExactly("app 用の利用者で接続でき、権限が決めた 6 の表の権限とちょうど同じ");
        exit(0, environment, "check", "--app-user=" + APPENDER);
        exit(0, environment, "create", "--app-user=" + APPENDER);
    }

    // ---- 部品

    private Map<String, String> environment() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(MigratorEnvironment.URL, "jdbc:mysql://" + host() + "/" + SCHEMA + "?sslMode=VERIFY_IDENTITY" + TLS.trustParameters()
                + "&serverTimezone=Asia/Tokyo");
        values.put(MigratorEnvironment.MASTER_USER, "root");
        values.put(MigratorEnvironment.MASTER_PASSWORD, MASTER_PASSWORD);
        values.put(MigratorEnvironment.MIGRATOR_PASSWORD, migratorPassword);
        values.put(MigratorEnvironment.APP_USER, APPENDER);
        values.put(MigratorEnvironment.APP_PASSWORD, appPassword);
        return values;
    }

    /** {@code journal accounts <action>}。 */
    private MigratorProcess.Result exit(int expected, Map<String, String> environment, String action, String... more) throws Exception {
        List<String> args = new ArrayList<>(List.of("journal", "accounts", action, "--expect-host=" + host(), "--expect-schema=" + SCHEMA,
                "--migrator-user=jap_migrator", "--client-cidr=" + clientCidr(), "--app-db-host=app-db.example", OTHER_SERVER));
        args.addAll(List.of(more));
        MigratorProcess.Result result = process(environment, args.toArray(String[]::new));
        assertExit(expected, result);
        return result;
    }

    private MigratorProcess.Result process(Map<String, String> environment, String... args) throws Exception {
        MigratorProcess.Result result = new MigratorProcess(work.resolve("run-" + sequence.getAndIncrement())).env(environment).timeoutSeconds(600)
                .onStart(children::add).run(args);
        MigratorApplicationTest.assertNoSecret(result.output(), environment.entrySet().stream()
                .filter(entry -> entry.getKey().contains("PASSWORD")).map(Map.Entry::getValue).toArray(String[]::new));
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "IDENTIFIED", "runbook", ".kiro");
        return result;
    }

    private static void assertExit(int expected, MigratorProcess.Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    private static List<String> passed(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream().filter(check -> check.path("ok").isBoolean() && check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    /** 不合格の検査の、見た物。 */
    private static String observed(MigratorProcess.Result result, String title) {
        return MigratorProcess.checks(result.output()).stream().filter(check -> check.path("title").asText().equals(title)
                        && check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("observed").asText()).findFirst().orElseThrow(() -> new AssertionError("不合格の検査が無い: " + title
                        + "\n" + result.output()));
    }

    private interface Body {
        void run() throws Exception;
    }

    /** 状態を変えて確かめ、失敗しても必ず元へ戻す。 */
    private static void around(String apply, String restore, Body body) throws Exception {
        root(apply);
        try {
            body.run();
        } finally {
            root(restore);
        }
    }

    private static String host() {
        return MYSQL.getHost() + ":" + MYSQL.getFirstMappedPort();
    }

    /** server から見えるこの process の address を含む範囲。 */
    private static String clientCidr() throws SQLException {
        String address = text("SELECT SUBSTRING_INDEX(USER(), '@', -1)");
        assertThat(address).as("server から見えるこの process の address").matches("[0-9]+(\\.[0-9]+){3}");
        return address.substring(0, address.lastIndexOf('.')) + ".0/24";
    }

    private static List<String> grants(String cidr) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (Connection connection = connect(); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SHOW GRANTS FOR '" + APPENDER + "'@'" + cidr + "'")) {
            while (result.next()) {
                lines.add(result.getString(1));
            }
        }
        return lines;
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MASTER_PASSWORD);
    }

    private static void root(String... statements) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static long count(String sql) throws SQLException {
        return Long.parseLong(text(sql));
    }

    private static String text(String sql) throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        }
    }
}
