package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 移行用の image の、DB の利用者の命令（{@code db accounts}・{@code journal accounts}）を、class から別の process で動かし、実 MySQL で確かめる。
 * server は本番（RDS）と同じ条件（binlog・日本時間・{@code require_secure_transport}・{@code sslMode=VERIFY_IDENTITY}）。container の root を
 * RDS の master に見立てる（RDS の master は SUPER を持たないが、ここで使う権限は全て持つ）。
 */
@Tag("mysql")
@Testcontainers
class MigratorToolsMySqlTest {

    private static final String MASTER_PASSWORD = "root-only-in-this-test";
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
            return MigratorTestTls.create(Files.createTempDirectory(target, "ses-migrator-tools-tls-"),
                    DockerClientFactory.instance().dockerHostIpAddress());
        } catch (Exception failure) {
            throw new IllegalStateException("試験の TLS を作れません", failure);
        }
    }

    private static MySQLContainer<?> server() {
        try {
            return new MySQLContainer<>(MySqlTestImages.image())
                    .withDatabaseName("ses_tools_admin")
                    .withUsername("root")
                    .withPassword(MASTER_PASSWORD)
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
        // RDS と同じく、master の名前の利用者は1つの接続元だけにする（image の root@localhost は、master と同じ名前の別の利用者として数えられる）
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

    // ---- 業務の DB

    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void 利用者を作り何度実行しても同じで決めた権限の外は直さずに拒む() throws Exception {
        String schema = "ses_accounts";
        Tool tool = tool(schema, "acc_migrator", "acc_app");

        // schema も利用者も無い
        assertThat(failedTitles(tool.refused(7, "check"))).contains("schema がある", "DB の変更に使う利用者が期待とちょうど同じ");
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user LIKE 'acc%'")).as("check は何も変えない").isZero();
        assertThat(count("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = 'ses_accounts'")).isZero();

        // 始めない条件: SQL を書き残す設定・lock
        for (String[] change : new String[][]{
                {"SET GLOBAL general_log = ON", "SET GLOBAL general_log = OFF", "general log"},
                {"SET GLOBAL slow_query_log = ON, GLOBAL long_query_time = 0", "SET GLOBAL slow_query_log = OFF, GLOBAL long_query_time = 10", "slow query log"},
                {"SET GLOBAL log_raw = ON", "SET GLOBAL log_raw = OFF", "log_raw"},
                {"SET GLOBAL default_password_lifetime = 90", "SET GLOBAL default_password_lifetime = 0", "期限"},
                {"SET GLOBAL require_secure_transport = OFF", "SET GLOBAL require_secure_transport = ON", "暗号化"}}) {
            around(change[0], change[1], () -> assertThat(failedTitles(tool.refused(3, "create"))).singleElement().asString().contains(change[2]));
        }
        try (Connection holder = connect(); Statement statement = holder.createStatement()) {
            statement.execute("SELECT GET_LOCK('ses_backup_ddl_freeze', 0)");
            tool.refused(5, "create");
        }
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user LIKE 'acc%'")).as("何も変えていない").isZero();

        // 作る
        MigratorProcess.Result created = tool.run("create");
        assertExit(0, created);
        assertThat(created.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(5);
        assertThat(created.evidence().path("server").path("serverUuid").asText()).isEqualTo(text("SELECT @@server_uuid"));
        assertThat(text("SELECT CONCAT(default_character_set_name, '/', default_collation_name) FROM information_schema.schemata "
                + "WHERE schema_name = 'ses_accounts'")).isEqualTo("utf8mb4/utf8mb4_unicode_ci");
        assertThat(text("SELECT CONCAT(host, '/', plugin, '/', ssl_type) FROM mysql.user WHERE user = 'acc_app'"))
                .isEqualTo(tool.cidr + "/caching_sha2_password/ANY");
        assertThat(grants("acc_app", tool.cidr)).containsExactly("GRANT USAGE ON *.* TO `acc_app`@`" + tool.cidr + "`",
                "GRANT SELECT, INSERT, UPDATE, DELETE ON `ses\\_accounts`.* TO `acc_app`@`" + tool.cidr + "`");
        assertNoPlainText();

        // 何度実行しても同じ
        MigratorProcess.Result again = tool.run("create");
        assertExit(0, again);
        assertThat(again.evidence().path("schema").path("accountChanges").asInt(-1)).isZero();
        assertThat(again.evidence().path("message").asText()).contains("何も変えていません");
        assertExit(0, tool.run("check"));

        // この schema への権限の過不足と、暗号化の必須だけを直す
        String app = "'acc_app'@'" + tool.cidr + "'";
        root("REVOKE INSERT ON `ses\\_accounts`.* FROM " + app, "GRANT DROP ON `ses\\_accounts`.* TO " + app, "ALTER USER " + app + " REQUIRE NONE");
        assertThat(failedTitles(tool.refused(7, "check"))).containsExactly("app 用の利用者が期待とちょうど同じ");
        MigratorProcess.Result repaired = tool.run("create");
        assertExit(0, repaired);
        assertThat(repaired.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(3);
        assertExit(0, tool.run("check"));

        // それ以外は、直さずに拒む。余分な利用者と、他の利用者から見えない物は check が見つける
        for (String[] change : new String[][]{
                {"GRANT CREATE USER ON *.* TO " + app, "REVOKE CREATE USER ON *.* FROM " + app},
                {"GRANT SELECT ON mysql.* TO " + app, "REVOKE SELECT ON mysql.* FROM " + app},
                {"GRANT SELECT ON ses_accounts.* TO " + app + " WITH GRANT OPTION",
                        "REVOKE SELECT, GRANT OPTION ON ses_accounts.* FROM " + app},
                {"CREATE USER 'acc_app'@'%' IDENTIFIED BY 'x'", "DROP USER 'acc_app'@'%'"},
                {"ALTER USER " + app + " ACCOUNT LOCK", "ALTER USER " + app + " ACCOUNT UNLOCK"},
                {"ALTER USER " + app + " PASSWORD EXPIRE INTERVAL 90 DAY", "ALTER USER " + app + " PASSWORD EXPIRE DEFAULT"},
                {"ALTER USER " + app + " WITH MAX_USER_CONNECTIONS 5", "ALTER USER " + app + " WITH MAX_USER_CONNECTIONS 0"},
                {"ALTER USER " + app + " FAILED_LOGIN_ATTEMPTS 3 PASSWORD_LOCK_TIME 1",
                        "ALTER USER " + app + " FAILED_LOGIN_ATTEMPTS 0 PASSWORD_LOCK_TIME 0"},
                {"ALTER USER " + app + " PASSWORD HISTORY 5", "ALTER USER " + app + " PASSWORD HISTORY DEFAULT"}}) {
            around(change[0], change[1], () -> {
                String before = text("SELECT GROUP_CONCAT(CONCAT_WS('/', user, host, account_locked, create_user_priv) ORDER BY user, host) FROM mysql.user");
                assertThat(failedTitles(tool.refused(3, "create"))).containsExactly("app 用の利用者を作れるか、そのまま使える");
                tool.refused(7, "check");
                assertThat(text("SELECT GROUP_CONCAT(CONCAT_WS('/', user, host, account_locked, create_user_priv) ORDER BY user, host) FROM mysql.user"))
                        .as("何も変えていない").isEqualTo(before);
            });
        }
        for (String[] change : new String[][]{
                {"CREATE USER ''@'localhost'", "DROP USER ''@'localhost'", "匿名の利用者がいない"},
                {"CREATE USER acc_boss IDENTIFIED BY 'x'; GRANT CREATE USER ON *.* TO acc_boss", "DROP USER acc_boss", "DB 全体を管理できる"},
                // master と同じ名前でも、接続元が違えば別の利用者として数える
                {"CREATE USER 'root'@'192.0.2.0/24' IDENTIFIED BY 'x'; GRANT CREATE USER ON *.* TO 'root'@'192.0.2.0/24'", "DROP USER 'root'@'192.0.2.0/24'",
                        "DB 全体を管理できる"},
                {"CREATE USER acc_applier IDENTIFIED BY 'x'; GRANT REPLICATION_APPLIER ON *.* TO acc_applier", "DROP USER acc_applier", "DB 全体を管理できる"},
                // 決めた利用者を role として受け取ると、SET ROLE で同じ権限を使える（表の権限の行は無い）
                {"CREATE USER acc_rol IDENTIFIED BY 'x'; GRANT " + app + " TO acc_rol", "DROP USER acc_rol", "role として受け取った"},
                {"CREATE USER acc_writer IDENTIFIED BY 'x'; GRANT INSERT ON ses_accounts.* TO acc_writer", "DROP USER acc_writer", "書き換えられる利用者"},
                {"CREATE USER acc_etl IDENTIFIED BY 'x'; GRANT INSERT, UPDATE, DELETE, DROP ON *.* TO acc_etl", "DROP USER acc_etl", "書き換えられる利用者"},
                {"CREATE TABLE ses_accounts.t (id INT); CREATE USER acc_tab IDENTIFIED BY 'x'; GRANT DELETE ON ses_accounts.t TO acc_tab",
                        "DROP USER acc_tab; DROP TABLE ses_accounts.t", "書き換えられる利用者"},
                {"CREATE TABLE ses_accounts.t (id INT); CREATE USER acc_col IDENTIFIED BY 'x'; GRANT UPDATE (id) ON ses_accounts.t TO acc_col",
                        "DROP USER acc_col; DROP TABLE ses_accounts.t", "書き換えられる利用者"},
                {"CREATE TABLE ses_accounts.sys_backup_quiesce_request (id INT); CREATE USER acc_over IDENTIFIED BY 'x'; "
                        + "GRANT INSERT, UPDATE, DELETE ON ses_accounts.sys_backup_quiesce_request TO acc_over",
                        "DROP USER acc_over; DROP TABLE ses_accounts.sys_backup_quiesce_request", "書き換えられる利用者"},
                {"CREATE EVENT ses_accounts.e ON SCHEDULE EVERY 1 YEAR DO SET @x = 1", "DROP EVENT ses_accounts.e", "event が無い"},
                {"CREATE PROCEDURE ses_accounts.p() SELECT 1", "DROP PROCEDURE ses_accounts.p", "procedure・function が無い"},
                {"CREATE TABLE ses_accounts.t (id INT); CREATE TRIGGER ses_accounts.g BEFORE INSERT ON ses_accounts.t FOR EACH ROW SET @x = 1",
                        "DROP TABLE ses_accounts.t", "trigger の所有者"}}) {
            around(change[0], change[1], () -> assertThat(failedTitles(tool.refused(7, "check"))).singleElement().asString().contains(change[2]));
        }
        around("CREATE USER acc_root IDENTIFIED BY 'x'; GRANT ALL ON *.* TO acc_root WITH GRANT OPTION", "DROP USER acc_root",
                () -> assertThat(failedTitles(tool.refused(7, "check"))).hasSize(2)
                        .anyMatch(title -> title.contains("DB 全体を管理できる")).anyMatch(title -> title.contains("書き換えられる利用者")));
        assertExit(0, tool.run("check"));

        // backup 用の利用者（手順書の権限の表のとおり）は、正当な物として記録する。名前が test で始まる schema の自分の権限も違反ではない
        around("CREATE TABLE ses_accounts.sys_backup_quiesce_request (id INT); CREATE USER acc_backup IDENTIFIED BY 'x'; "
                + "GRANT SELECT, SHOW VIEW, TRIGGER, EVENT ON ses_accounts.* TO acc_backup; GRANT RELOAD, REPLICATION CLIENT, REPLICATION SLAVE, SHOW_ROUTINE "
                + "ON *.* TO acc_backup; GRANT INSERT, UPDATE ON ses_accounts.sys_backup_quiesce_request TO acc_backup",
                "DROP USER acc_backup; DROP TABLE ses_accounts.sys_backup_quiesce_request", () -> {
                    MigratorProcess.Result checked = tool.run("check");
                    assertExit(0, checked);
                    assertThat(MigratorProcess.checks(checked.output())).anySatisfy(check -> {
                        assertThat(check.path("title").asText()).startsWith("決めた表への書込みだけを持つ利用者");
                        assertThat(check.path("ok").isNull()).isTrue();
                        assertThat(check.path("observed").asText()).contains("acc_backup");
                    });
                });
        Tool testSchema = tool("test_accounts", "tst_migrator", "tst_app");
        assertExit(0, testSchema.run("create"));
        assertExit(0, testSchema.run("check"));
        root("DROP USER 'tst_migrator'@'" + tool.cidr + "', 'tst_app'@'" + tool.cidr + "'", "DROP DATABASE test_accounts");

        // 接続元の誤り: 作った利用者で接続できないので、1つも作る前に止める
        MigratorProcess.Result unreachable = tool("ses_elsewhere", "els_migrator", "els_app").cidr("10.255.255.0/24").refused(3, "create");
        assertThat(failed(unreachable)).singleElement().satisfies(check -> {
            assertThat(check.path("title").asText()).contains("--client-cidr");
            assertThat(check.path("fix").asText()).contains("--client-cidr");
        });
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user LIKE 'els%'")).isZero();
        assertThat(count("SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = 'ses_elsewhere'")).isZero();

        // 違う文字集合の schema は変えない
        around("CREATE DATABASE ses_charset CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci", "DROP DATABASE ses_charset",
                () -> tool("ses_charset", "chs_migrator", "chs_app").refused(3, "create"));
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user LIKE 'chs%'")).isZero();
    }

    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS)
    void passwordを前の物も使えるまま替え後から前の物を使えなくする() throws Exception {
        Tool tool = tool("ses_rotate", "rot_migrator", "rot_app");
        assertExit(0, tool.run("create"));

        // 違う password では、替えずに不合格にする
        String next = MigratorApplicationTest.secret();
        Tool changed = tool.with(MigratorEnvironment.APP_PASSWORD, next);
        MigratorProcess.Result wrong = changed.refused(7, "create");
        assertThat(wrong.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(failed(wrong)).singleElement().satisfies(check -> assertThat(check.path("fix").asText()).contains("--rotate-password=app"));
        assertThat(login("rot_app", appPassword, "ses_rotate")).isTrue();
        assertThat(login("rot_app", next, "ses_rotate")).isFalse();

        // 替える: 前の物も使える。もう一度実行しても同じ
        MigratorProcess.Result rotated = changed.run("create", "--rotate-password=app");
        assertExit(0, rotated);
        assertThat(rotated.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(1);
        assertThat(login("rot_app", appPassword, "ses_rotate")).as("前の物も使える").isTrue();
        assertThat(login("rot_app", next, "ses_rotate")).isTrue();
        MigratorProcess.Result same = changed.run("create", "--rotate-password=app");
        assertExit(0, same);
        assertThat(same.evidence().path("schema").path("accountChanges").asInt(-1)).isZero();
        assertThat(MigratorProcess.checks(tool.run("check").output())).anyMatch(check -> check.path("ok").isNull()
                && check.path("title").asText().contains("前の password"));

        // 前の物が残っている間は、もう一度は替えない
        Tool third = tool.with(MigratorEnvironment.APP_PASSWORD, MigratorApplicationTest.secret());
        assertThat(failed(third.refused(3, "create", "--rotate-password=app"))).singleElement()
                .satisfies(check -> assertThat(check.path("fix").asText()).contains("--discard-old-password=app"));
        // 使えない password では、前の物を捨てない
        third.refused(3, "create", "--discard-old-password=app");
        assertThat(login("rot_app", appPassword, "ses_rotate")).isTrue();

        // 替えるのをやめる: 前の password（替える前の今の値）を渡して捨てると、前の物だけが残る（動いている app の password を捨てない）
        MigratorProcess.Result back = tool.run("create", "--discard-old-password=app");
        assertExit(0, back);
        assertThat(back.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(2);
        assertThat(login("rot_app", appPassword, "ses_rotate")).as("前の物は残る").isTrue();
        assertThat(login("rot_app", next, "ses_rotate")).as("新しい物は使えない").isFalse();
        assertExit(0, tool.run("check"));

        // 替え直し、新しい password を渡して捨てると、新しい物だけが残る
        assertExit(0, changed.run("create", "--rotate-password=app"));
        MigratorProcess.Result forward = changed.run("create", "--discard-old-password=app");
        assertExit(0, forward);
        assertThat(forward.evidence().path("schema").path("accountChanges").asInt()).isEqualTo(2);
        assertThat(login("rot_app", appPassword, "ses_rotate")).as("前の物は使えない").isFalse();
        assertThat(login("rot_app", next, "ses_rotate")).isTrue();
        MigratorProcess.Result nothing = changed.run("create", "--discard-old-password=app");
        assertExit(0, nothing);
        assertThat(nothing.evidence().path("schema").path("accountChanges").asInt(-1)).isZero();

        // password の再利用の制限があれば、前の物を捨てる時に始めない（渡された password を付け直す文が拒まれるため）
        around("SET GLOBAL password_history = 5", "SET GLOBAL password_history = 0", () -> assertThat(failedTitles(
                changed.refused(3, "create", "--discard-old-password=app"))).singleElement().asString().contains("再利用の制限"));
        // login の失敗で lock される利用者は、渡された password で接続を試さずに拒む（動いている app を lock させない）
        String app = "'rot_app'@'" + tool.cidr + "'";
        around("ALTER USER " + app + " FAILED_LOGIN_ATTEMPTS 1 PASSWORD_LOCK_TIME 1", "ALTER USER " + app + " FAILED_LOGIN_ATTEMPTS 0 PASSWORD_LOCK_TIME 0",
                () -> {
                    third.refused(3, "create", "--rotate-password=app");
                    assertThat(login("rot_app", next, "ses_rotate")).as("違う password で接続を試していない（lock されていない）").isTrue();
                });
        assertNoPlainText(next);
    }

    /**
     * {@code ALL PRIVILEGES} を持つ既存の利用者（DBA が先に {@code GRANT ALL} で作った、最もありがちな形）: 直さずに拒み、案内のとおりに外すと、
     * 1度も要る権限を失わずに、決めた権限がちょうど残る。
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 全ての権限を持つ既存の利用者は直さずに外す物を案内する() throws Exception {
        Tool tool = tool("ses_all", "all_migrator", "all_app");
        String app = "'all_app'@'" + tool.cidr + "'";
        root("CREATE DATABASE ses_all CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci", "CREATE TABLE ses_all.t (id INT)",
                "CREATE USER " + app + " IDENTIFIED WITH caching_sha2_password BY '" + appPassword + "' REQUIRE SSL", "GRANT ALL ON ses_all.* TO " + app);
        List<String> before = grants("all_app", tool.cidr);
        assertThat(before.get(1)).startsWith("GRANT ALL PRIVILEGES ON `ses_all`.*");

        MigratorProcess.Result refused = tool.refused(3, "create");
        assertThat(grants("all_app", tool.cidr)).as("何も変えていない").isEqualTo(before);
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user = 'all_migrator'")).isZero();
        String text = failed(refused).stream().map(check -> check.path("observed").asText()).filter(observed -> observed.contains("ALL PRIVILEGES"))
                .findFirst().orElseThrow();
        String revoke = text.substring(text.indexOf("REVOKE "), text.indexOf(" FROM <"));

        // 案内の文をそのまま実行する。動いている app の接続は、その前も後も書ける
        try (Connection running = DriverManager.getConnection("jdbc:mysql://" + host() + "/ses_all?sslMode=REQUIRED", "all_app", appPassword);
             Statement statement = running.createStatement()) {
            statement.executeUpdate("INSERT INTO t VALUES (1)");
            root(revoke + " FROM " + app);
            statement.executeUpdate("INSERT INTO t VALUES (2)");
            assertThat(grants("all_app", tool.cidr).get(1)).isEqualTo("GRANT SELECT, INSERT, UPDATE, DELETE ON `ses_all`.* TO `all_app`@`" + tool.cidr + "`");
            assertExit(0, tool.run("create"));
            statement.executeUpdate("INSERT INTO t VALUES (3)");
        }
        assertExit(0, tool.run("check"));
    }

    /** 同じ新しい password の rotate を2つ同時に実行しても、前の password を失わない（動いている app が接続できなくならない）。 */
    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS)
    void 並行のrotateでも前のpasswordを失わない() throws Exception {
        Tool tool = tool("ses_parallel", "par_migrator", "par_app");
        assertExit(0, tool.run("create"));
        String current = appPassword;
        for (int round = 0; round < 3; round++) {
            String next = MigratorApplicationTest.secret();
            Tool changed = tool.with(MigratorEnvironment.APP_PASSWORD, next);
            List<CompletableFuture<MigratorProcess.Result>> runs = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                runs.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        return changed.run("create", "--rotate-password=app");
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    }
                }));
            }
            List<MigratorProcess.Result> results = new ArrayList<>();
            for (CompletableFuture<MigratorProcess.Result> run : runs) {
                results.add(run.get(400, TimeUnit.SECONDS));
            }
            String both = results.get(0).output() + "\n----\n" + results.get(1).output();
            assertThat(results.stream().filter(result -> result.exitCode() == 0)).as(both).isNotEmpty();
            assertThat(results).as(both).allMatch(result -> List.of(0, 3, 5).contains(result.exitCode()));
            assertThat(results.stream().filter(result -> result.exitCode() == 0)
                    .mapToInt(result -> result.evidence().path("schema").path("accountChanges").asInt()).sum()).as("替えるのは1度だけ\n" + both).isEqualTo(1);
            assertThat(login("par_app", current, "ses_parallel")).as("前の password を失わない").isTrue();
            assertThat(login("par_app", next, "ses_parallel")).isTrue();
            assertExit(0, changed.run("create", "--discard-old-password=app"));
            current = next;
        }
    }

    /** 検査の後・lock を取るまでの間に利用者が変われば、何も変えない（lock を先に取られていれば 5）。 */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 変更の間はDBの変更のlockを持つ() throws Exception {
        Tool tool = tool("ses_locked", "lck_migrator", "lck_app");
        try (Connection holder = connect(); Statement statement = holder.createStatement()) {
            for (String lock : List.of("ses_backup_ddl_freeze", "ses_migrator_accounts")) {
                statement.execute("SELECT GET_LOCK('" + lock + "', 0)");
                MigratorProcess.Result busy = tool.refused(5, "create");
                assertThat(busy.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
                assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user LIKE 'lck%'")).isZero();
                statement.execute("SELECT RELEASE_LOCK('" + lock + "')");
            }
        }
        assertExit(0, tool.run("create"));
        for (String lock : List.of("ses_backup_ddl_freeze", "ses_migrator_accounts")) {
            assertThat(text("SELECT IS_USED_LOCK('" + lock + "')")).as("終わったら放す").isNull();
        }
    }

    // ---- 作成の後

    /** 作った利用者で初回の作成が通り、作成の後の確認（trigger の所有者を含む）と、file の参照の SQL の全てが、実際の schema で通る。 */
    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void 作った利用者で初回の作成が通りfileの参照の全てを読める() throws Exception {
        Tool tool = tool("ses_files", "fil_migrator", "fil_app");
        assertExit(0, tool.run("create"));
        Map<String, String> migrate = new LinkedHashMap<>(tool.environment);
        List.of(MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD).forEach(migrate::remove);
        migrate.put(MigratorEnvironment.USER, "fil_migrator");
        migrate.put(MigratorEnvironment.PASSWORD, migratorPassword);
        migrate.put(MigratorEnvironment.ADMIN_PASSWORD, MigratorApplicationTest.secret());
        String[] target = {"--expect-host=" + host(), "--expect-schema=ses_files", "--app-user=fil_app"};
        exit(0, migrate, target, "migrate", "--mode=fresh");
        assertThat(count("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = 'ses_files' AND definer = 'fil_migrator@"
                + tool.cidr + "'")).as("trigger の所有者は、作った利用者").isPositive();

        // 作成の後も、利用者の命令は何も変えず、確認が合格する
        MigratorProcess.Result again = tool.run("create");
        assertExit(0, again);
        assertThat(again.evidence().path("schema").path("accountChanges").asInt(-1)).isZero();
        assertExit(0, tool.run("check"));

        // file の参照の SQL（app の利用者・読取り専用の接続）
        root("INSERT INTO ses_files.t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status) "
                + "VALUES ('default', 'a.pdf', 'SKILL_SHEET', 'PUBLISHED', 'CLEAN')");
        JdbcTarget files = JdbcTarget.parse(tool.environment.get(MigratorEnvironment.URL), host(), "ses_files");
        try (Connection app = MigratorConnections.openReadOnly(files, "fil_app", appPassword)) {
            UploadReferences references = new UploadReferences(app);
            List<String> live = new ArrayList<>();
            for (UploadReferences.Kind kind : UploadReferences.Kind.values()) {
                references.live(kind, reference -> live.add(reference.name()));
                references.known(kind, reference -> assertThat(reference.id()).isPositive());
            }
            assertThat(live).containsExactly("a.pdf");
            UploadReferences.Reference[] found = new UploadReferences.Reference[1];
            references.live(UploadReferences.Kind.STORED, reference -> found[0] = reference);
            assertThat(references.again(found[0])).isEqualTo(found[0]);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                try (Statement statement = app.createStatement()) {
                    statement.execute("UPDATE t_file_security_metadata SET deleted_flag = 1");
                }
            }).as("照合の接続では書けない").isInstanceOf(SQLException.class);
            // 実体の無い directory との照合は、無い file を数える（DB も実体も変えない）
            Path version = Files.createDirectories(work.resolve("version"));
            List<String> lines = new ArrayList<>();
            MigratorEvidence evidence = new MigratorEvidence(java.time.Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, lines::add);
            new UploadsVerification(references, version, java.time.Clock.systemUTC(), false, () -> false, () -> {
            }).run(evidence, UploadsCommands.GROUP);
            assertThat(evidence.failedChecks()).singleElement().satisfies(check -> assertThat(check.title())
                    .contains(UploadsVerification.Problem.MISSING.label()));
        }
    }

    // ---- 保全の記録の DB

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 保全の記録のDBの利用者を作り業務のDBと同じinstanceなら拒む() throws Exception {
        Map<String, String> environment = environment("privacy_journal");
        environment.remove(MigratorEnvironment.APP_PASSWORD);
        String[] args = {"--migrator-user=jnl_migrator", "--client-cidr=" + clientCidr(), "--expect-host=" + host(), "--expect-schema=privacy_journal",
                "--app-db-host=app-db.example"};
        String own = "--app-server-uuid=" + text("SELECT @@server_uuid");
        String other = "--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562";

        assertThat(failedTitles(exit(3, environment, args, "journal accounts create", own))).containsExactly("業務の DB とは別の DB instance");
        assertThat(count("SELECT COUNT(*) FROM mysql.user WHERE user = 'jnl_migrator'")).isZero();
        exit(0, environment, args, "journal accounts create", other);
        assertThat(text("SELECT default_collation_name FROM information_schema.schemata WHERE schema_name = 'privacy_journal'")).isEqualTo("utf8mb4_0900_bin");
        assertThat(grants("jnl_migrator", clientCidr()).get(1)).isEqualTo("GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER "
                + "ON `privacy\\_journal`.* TO `jnl_migrator`@`" + clientCidr() + "`");
        exit(0, environment, args, "journal accounts check", other);

        // 決めた 9 権限では見えない trigger を、master で見つける
        Map<String, String> migrate = new LinkedHashMap<>(environment);
        List.of(MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD).forEach(migrate::remove);
        migrate.put(MigratorEnvironment.USER, "jnl_migrator");
        migrate.put(MigratorEnvironment.PASSWORD, migratorPassword);
        exit(0, migrate, new String[]{"--expect-host=" + host(), "--expect-schema=privacy_journal", "--app-db-host=app-db.example", "--mode=fresh"},
                "journal migrate", other);
        exit(0, environment, args, "journal accounts check", other);
        around("CREATE TRIGGER privacy_journal.hidden BEFORE INSERT ON privacy_journal.pj_event FOR EACH ROW SET @x = 1",
                "DROP TRIGGER privacy_journal.hidden",
                () -> assertThat(failedTitles(exit(7, environment, args, "journal accounts check", other))).containsExactly("trigger が無い"));
    }

    /** 保全の記録の追記用の利用者（設計の GRANT）は正当な物として記録し、1つでも越えれば不合格にする。 */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 保全の記録の追記用の利用者だけを正当と見なす() throws Exception {
        Map<String, String> environment = environment("journal_writers");
        environment.remove(MigratorEnvironment.APP_PASSWORD);
        String[] args = {"--migrator-user=jwr_migrator", "--client-cidr=" + clientCidr(), "--expect-host=" + host(), "--expect-schema=journal_writers",
                "--app-db-host=app-db.example", "--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562"};
        exit(0, environment, args, "journal accounts create");
        for (String table : List.of("pj_head", "pj_event", "pj_command", "pj_action", "pj_lease")) {
            root("CREATE TABLE journal_writers." + table + " (id INT)");
        }
        root("CREATE USER jwr_appender IDENTIFIED BY 'x'", "GRANT SELECT, INSERT, UPDATE ON journal_writers.pj_head TO jwr_appender",
                "GRANT SELECT, INSERT ON journal_writers.pj_event TO jwr_appender", "GRANT SELECT, INSERT ON journal_writers.pj_command TO jwr_appender",
                "GRANT SELECT, INSERT ON journal_writers.pj_action TO jwr_appender", "GRANT SELECT, INSERT ON journal_writers.pj_lease TO jwr_appender");
        MigratorProcess.Result checked = exit(0, environment, args, "journal accounts check");
        assertThat(checked.output()).contains("jwr_appender");
        around("GRANT DELETE ON journal_writers.pj_event TO jwr_appender", "REVOKE DELETE ON journal_writers.pj_event FROM jwr_appender",
                () -> assertThat(failedTitles(exit(7, environment, args, "journal accounts check"))).singleElement().asString().contains("書き換えられる利用者"));
        around("GRANT UPDATE ON journal_writers.pj_event TO jwr_appender", "REVOKE UPDATE ON journal_writers.pj_event FROM jwr_appender",
                () -> assertThat(failedTitles(exit(7, environment, args, "journal accounts check"))).singleElement().asString().contains("書き換えられる利用者"));
        root("DROP USER jwr_appender");
    }

    // ---- 部品

    /** {@code db accounts} の1つの対象。 */
    private final class Tool {

        private final Map<String, String> environment;
        private final String schema;
        private final String migrator;
        private final String app;
        private final String cidr;

        private Tool(Map<String, String> environment, String schema, String migrator, String app, String cidr) {
            this.environment = environment;
            this.schema = schema;
            this.migrator = migrator;
            this.app = app;
            this.cidr = cidr;
        }

        Tool with(String name, String value) {
            Map<String, String> copy = new LinkedHashMap<>(environment);
            copy.put(name, value);
            return new Tool(copy, schema, migrator, app, cidr);
        }

        Tool cidr(String other) {
            return new Tool(environment, schema, migrator, app, other);
        }

        MigratorProcess.Result run(String action, String... more) throws Exception {
            List<String> args = new ArrayList<>(List.of("db", "accounts", action, "--expect-host=" + host(), "--expect-schema=" + schema,
                    "--migrator-user=" + migrator, "--app-user=" + app, "--client-cidr=" + cidr));
            args.addAll(List.of(more));
            return process(environment, args.toArray(String[]::new));
        }

        MigratorProcess.Result refused(int expected, String action, String... more) throws Exception {
            MigratorProcess.Result result = run(action, more);
            assertExit(expected, result);
            return result;
        }
    }

    private Tool tool(String schema, String migrator, String app) throws Exception {
        return new Tool(environment(schema), schema, migrator, app, clientCidr());
    }

    private Map<String, String> environment(String schema) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(MigratorEnvironment.URL, "jdbc:mysql://" + host() + "/" + schema + "?sslMode=VERIFY_IDENTITY" + TLS.trustParameters()
                + "&serverTimezone=Asia/Tokyo");
        values.put(MigratorEnvironment.MASTER_USER, "root");
        values.put(MigratorEnvironment.MASTER_PASSWORD, MASTER_PASSWORD);
        values.put(MigratorEnvironment.MIGRATOR_PASSWORD, migratorPassword);
        values.put(MigratorEnvironment.APP_PASSWORD, appPassword);
        return values;
    }

    private MigratorProcess.Result exit(int expected, Map<String, String> environment, String[] args, String command, String... more) throws Exception {
        MigratorProcess.Result result = process(environment, Stream.of(command.split(" "), args, more).flatMap(Arrays::stream).toArray(String[]::new));
        assertExit(expected, result);
        return result;
    }

    private MigratorProcess.Result process(Map<String, String> environment, String... args) throws Exception {
        MigratorProcess.Result result = new MigratorProcess(work.resolve("run-" + sequence.getAndIncrement())).env(environment).timeoutSeconds(600)
                .onStart(children::add).run(args);
        MigratorApplicationTest.assertNoSecret(result.output(), environment.entrySet().stream()
                .filter(entry -> entry.getKey().contains("PASSWORD")).map(Map.Entry::getValue).toArray(String[]::new));
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "$2a$", "$A$005$", "IDENTIFIED", "runbook", ".kiro");
        return result;
    }

    private static void assertExit(int expected, MigratorProcess.Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
    }

    private static List<JsonNode> failed(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream()
                .filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean()).toList();
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        return failed(result).stream().map(check -> check.path("title").asText()).toList();
    }

    /** binlog と performance_schema に、password の平文が残っていない。 */
    private void assertNoPlainText(String... more) throws Exception {
        StringBuilder text = new StringBuilder();
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            List<String> logs = new ArrayList<>();
            try (ResultSet result = statement.executeQuery("SHOW BINARY LOGS")) {
                while (result.next()) {
                    logs.add(result.getString(1));
                }
            }
            for (String log : logs) {
                append(statement, "SHOW BINLOG EVENTS IN '" + log + "'", text);
            }
            append(statement, "SELECT sql_text FROM performance_schema.events_statements_history", text);
            append(statement, "SELECT sql_text FROM performance_schema.events_statements_history_long", text);
            append(statement, "SELECT query_sample_text FROM performance_schema.events_statements_summary_by_digest", text);
        }
        assertThat(text.toString()).as("この確認が binlog を読めている").contains("CREATE USER").contains("caching_sha2_password");
        MigratorApplicationTest.assertNoSecret(text.toString(), Stream.concat(Stream.of(migratorPassword, appPassword), Arrays.stream(more)).toArray(String[]::new));
    }

    private static void append(Statement statement, String sql, StringBuilder text) throws SQLException {
        try (ResultSet result = statement.executeQuery(sql)) {
            int column = result.getMetaData().getColumnCount();
            while (result.next()) {
                text.append(result.getString(column)).append('\n');
            }
        }
    }

    private static boolean login(String user, String password, String schema) {
        try (Connection connection = DriverManager.getConnection("jdbc:mysql://" + host() + "/" + schema + "?sslMode=REQUIRED", user, password)) {
            return connection.isValid(5);
        } catch (SQLException refused) {
            assertThat(refused.getErrorCode()).as("password の違いだけ").isEqualTo(1045);
            return false;
        }
    }

    private interface Body {
        void run() throws Exception;
    }

    /** 状態を変えて確かめ、失敗しても必ず元へ戻す（「; 」で分けた文を順に実行する）。 */
    private static void around(String apply, String restore, Body body) throws Exception {
        root(apply.split("; "));
        try {
            body.run();
        } finally {
            root(restore.split("; "));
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

    private static List<String> grants(String user, String host) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (Connection connection = connect(); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SHOW GRANTS FOR '" + user + "'@'" + host + "'")) {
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
