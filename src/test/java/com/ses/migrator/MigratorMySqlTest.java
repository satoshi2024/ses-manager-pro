package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.BeforeAll;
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
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 移行用の image の main を class から別の process で動かし、実 MySQL で確かめる。server は本番（RDS）と同じ条件にする: binlog 有効・
 * {@code log_bin_trust_function_creators=1}・日本時間・root でない 14 の権限の利用者・{@code sslMode=VERIFY_IDENTITY}
 * （他の実 MySQL の試験は root・{@code --skip-log-bin} で、この条件を確かめていなかった）。
 *
 * <p>全ての実行の出力に、hash・平文・接続の password が、値・base64・URL・16進のどの形でも出ないことを確かめる。
 * 納品する JAR そのもの（JAR の中の JAR から Java の変更を見つけること・SIGTERM）は、CI の {@code release-artifact-guard} の
 * {@code scripts/release/verify-migrator-image.sh} が確かめる。
 */
@Tag("mysql")
@Testcontainers
class MigratorMySqlTest {

    private static final String PRIVILEGES = "CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE, "
            + "CREATE TEMPORARY TABLES, CREATE ROUTINE, ALTER ROUTINE, EXECUTE, TRIGGER";
    private static final String JOURNAL_PRIVILEGES = "CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE";
    private static final String APPLICATION_CHARSET = "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci";
    private static final String JOURNAL_CHARSET = "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin";
    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();

    private static final MigratorTestTls TLS = tls();

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> MYSQL = server();

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> JOURNAL = server();

    @TempDir
    Path work;

    private final String dbPassword = MigratorApplicationTest.secret();
    private final String appPassword = MigratorApplicationTest.secret();
    private final String plain = MigratorApplicationTest.secret();
    private final String hash = BCRYPT.encode(plain);
    private int sequence;

    private static MigratorTestTls tls() {
        try {
            // target の下に作る（URL に書ける path で、mvn clean で消える）
            Path target = Files.createDirectories(Path.of("target")).toAbsolutePath();
            return MigratorTestTls.create(Files.createTempDirectory(target, "ses-migrator-tls-"),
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
                            "--sync-binlog=1", "--innodb-doublewrite=OFF", "--ssl-ca=/ses-tls/ca.pem",
                            "--ssl-cert=/ses-tls/server-cert.pem", "--ssl-key=/ses-tls/server-key.pem")
                    .withStartupTimeout(Duration.ofMinutes(10))
                    .withStartupAttempts(3);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @BeforeAll
    static void 日本時間にする() throws Exception {
        // 時刻帯の表は初期化の後に入るため、起動の引数ではなく後から設定する
        root(MYSQL, "SET GLOBAL time_zone = 'Asia/Tokyo'");
        root(JOURNAL, "SET GLOBAL time_zone = 'Asia/Tokyo'");
    }

    // ---- 作成・事後の確認・更新

    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void 初回の作成と事後の確認と更新を本番と同じ条件で行い失敗の条件を全て拒む() throws Exception {
        Target target = target("ses_main", APPLICATION_CHARSET, PRIVILEGES);
        root(MYSQL, "CREATE USER 'app_ses_main'@'%' IDENTIFIED BY '" + appPassword + "' REQUIRE SSL",
                "GRANT SELECT, INSERT, UPDATE, DELETE ON ses_main.* TO 'app_ses_main'@'%'");

        // 初回の作成（平文の password を渡す）
        MigratorProcess.Result created = run(target.plain(plain).with(MigratorEnvironment.APP_PASSWORD, appPassword),
                "migrate", "--mode=fresh", "--app-user=app_ses_main");
        assertExit(0, created);
        JsonNode evidence = created.evidence();
        long versioned = count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE version IS NOT NULL AND success = 1");
        String latest = text("SELECT version FROM ses_main.flyway_schema_history WHERE version IS NOT NULL "
                + "ORDER BY installed_rank DESC LIMIT 1");
        assertThat(versioned).isGreaterThan(200);
        assertThat(evidence.path("mode").asText()).isEqualTo("fresh");
        assertThat(evidence.path("product").path("version").asText()).isEqualTo(MigratorProcess.PRODUCT_VERSION);
        assertThat(evidence.path("server").path("version").asText()).startsWith("8.4.");
        assertThat(evidence.path("server").path("serverUuid").asText()).isEqualTo(text("SELECT @@server_uuid"));
        assertThat(evidence.path("server").path("timeZone").asText()).isEqualTo("Asia/Tokyo");
        assertThat(evidence.path("schema").path("latestVersion").asText()).isEqualTo(latest);
        assertThat(evidence.path("schema").path("appliedVersioned").asLong()).isEqualTo(versioned);
        assertThat(evidence.path("schema").path("appliedRepeatable").asLong()).isEqualTo(3);
        assertThat(evidence.path("schema").path("triggers").asLong()).isEqualTo(
                count("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = 'ses_main'")).isPositive();
        assertThat(evidence.path("schema").path("tables").asLong()).isGreaterThan(100);
        assertThat(evidence.path("schema").path("routines").asLong()).isZero();
        assertThat(evidence.path("schema").path("views").asLong()).isZero();
        assertThat(phases(evidence)).contains("before", "after");
        assertThat(count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE version = '74.3' AND type = 'JDBC' AND success = 1"))
                .as("Java の変更").isEqualTo(1);
        assertThat(BCRYPT.matches(plain, text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'")))
                .as("渡した平文で login できる").isTrue();
        assertThat(text("SELECT password_change_required FROM ses_main.sys_user WHERE username = 'admin'")).isIn("1", "true");
        assertThat(text("SELECT GROUP_CONCAT(DISTINCT definer) FROM information_schema.triggers WHERE trigger_schema = 'ses_main'"))
                .isEqualTo("mig_ses_main@%");

        // 事後の確認だけ・2回目の初回の作成
        assertExit(0, run(target.plain(plain).with(MigratorEnvironment.APP_PASSWORD, appPassword), "verify", "--mode=fresh",
                "--app-user=app_ses_main"));
        MigratorProcess.Result again = run(target.hash(hash), "migrate", "--mode=fresh");
        assertExit(3, again);
        assertThat(failedTitles(again)).containsExactly("schema に何も無い（table・view・trigger・routine・event が 0）");
        assertThat(again.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();

        // app 用の利用者の権限の過不足は事後の確認で不合格
        root(MYSQL, "GRANT CREATE ON ses_main.* TO 'app_ses_main'@'%'");
        assertExit(7, run(target.plain(plain).with(MigratorEnvironment.APP_PASSWORD, appPassword), "verify", "--mode=fresh",
                "--app-user=app_ses_main"));
        root(MYSQL, "REVOKE CREATE ON ses_main.* FROM 'app_ses_main'@'%'");
        assertExit(7, run(target.plain(plain).with(MigratorEnvironment.APP_PASSWORD, MigratorApplicationTest.secret()), "verify",
                "--mode=fresh", "--app-user=app_ses_main"));

        // 更新: 適用するものが無い更新は 0 件で成功し、初期管理者を変えない（hash を渡す・平文を渡す・何も渡さない）
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        for (Map<String, String> environment : List.of(target.hash(hash).values(), target.plain(plain).values(), target.values())) {
            MigratorProcess.Result upgraded = run(environment, "migrate", "--mode=upgrade", "--from-version=" + latest);
            assertExit(0, upgraded);
            assertThat(upgraded.evidence().path("schema").path("appliedVersioned").asLong()).isZero();
            assertThat(text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'")).isEqualTo(adminHash);
        }
        MigratorProcess.Result same = run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
        assertExit(0, same);
        MigratorProcess.Result idempotent = run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
        assertExit(0, idempotent);
        assertThat(idempotent.evidence().path("schema").path("appliedRepeatable").asLong()).as("同じ hash なら 0 件").isZero();

        refusedUpgrades(target, latest);
        failedVerifications(target);
        failedUpgrade(target, latest);
    }

    /** 更新の前の条件: 版の違い・記録の異常・app の稼働・初期管理者の初期の状態。どれも何も変えない。 */
    private void refusedUpgrades(Target target, String latest) throws Exception {
        assertExit(3, run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=1"));

        root(MYSQL, "UPDATE ses_main.flyway_schema_history SET checksum = checksum + 1 WHERE version = '2'");
        assertThat(failedTitles(refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=" + latest)))
                .singleElement().asString().startsWith("適用の記録が成功だけで");
        assertExit(7, run(target.values(), "verify", "--mode=upgrade"));
        root(MYSQL, "UPDATE ses_main.flyway_schema_history SET checksum = checksum - 1 WHERE version = '2'");

        root(MYSQL, "INSERT INTO ses_main.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, "
                + "execution_time, success) VALUES (90001, '9998', 'x', 'SQL', 'V9998__x.sql', 1, 'x', 1, 1)");
        refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=" + latest);
        root(MYSQL, "UPDATE ses_main.flyway_schema_history SET success = 0 WHERE installed_rank = 90001");
        refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=" + latest);
        root(MYSQL, "DELETE FROM ses_main.flyway_schema_history WHERE installed_rank = 90001");

        // 版の抜け（適用済みの最新より前に、適用されていない変更がある）
        Path gap = extraMigrations("gap", Map.of("V50_5__gap.sql", "CREATE TABLE migrator_gap (id INT);\n"));
        assertExit(3, process(target.hash(hash).values()).classPath(gap).run("migrate", "--mode=upgrade", "--from-version=" + latest));
        assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ses_main' "
                + "AND table_name = 'migrator_gap'")).as("何も変えない").isZero();

        // app の稼働
        String instance = "INSERT INTO ses_main.sys_backup_quiesce_instance (instance_id, host_name, db_client_host, db_connection_id, "
                + "app_commit, protocol_version, poll_interval_ms, heartbeat_interval_ms, fence_after_ms, max_hold_checkpoint_ms, "
                + "max_hold_full_ms, scheduling_enabled, status, gate_state, started_at, last_beat_at) VALUES "
                + "('00000000-0000-0000-0000-000000000001', 'h', 'h', 1, 'x', 1, 1, 1, 1, 1, 1, 1, 'RUNNING', 'OPEN', UTC_TIMESTAMP(6), ";
        root(MYSQL, instance + "UTC_TIMESTAMP(6))");
        assertThat(failedTitles(refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=" + latest)))
                .containsExactly("app の全ての instance が止まっている");
        root(MYSQL, "UPDATE ses_main.sys_backup_quiesce_instance SET gate_state = 'DISABLED'");
        refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=" + latest);
        root(MYSQL, "UPDATE ses_main.sys_backup_quiesce_instance SET status = 'STOPPED', gate_state = 'SHUTDOWN'");
        assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest));
        root(MYSQL, "UPDATE ses_main.sys_backup_quiesce_instance SET status = 'RUNNING', "
                + "last_beat_at = UTC_TIMESTAMP(6) - INTERVAL 301 SECOND");
        assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest));
        root(MYSQL, "DELETE FROM ses_main.sys_backup_quiesce_instance");

        // 初期管理者が初期の状態なら、password を渡さない更新は拒む
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        root(MYSQL, "UPDATE ses_main.sys_user SET password = 'admin123' WHERE username = 'admin'");
        refused(4, target.values(), "migrate", "--mode=upgrade", "--from-version=" + latest);
        root(MYSQL, "UPDATE ses_main.sys_user SET password = '" + adminHash + "' WHERE username = 'admin'");
    }

    /** 更新の途中の失敗: 作り直しでもそのままの再実行でもなく、snapshot から戻す。 */
    private void failedUpgrade(Target target, String latest) throws Exception {
        Path extra = extraMigrations("late", Map.of("V99998__late.sql", "CREATE TABLE migrator_late (id INT);\n",
                "V99999__broken.sql", "SELECT * FROM migrator_no_such_table;\n"));

        MigratorProcess.Result broken = process(target.hash(hash).values()).classPath(extra)
                .run("migrate", "--mode=upgrade", "--from-version=" + latest);

        assertExit(6, broken);
        JsonNode recovery = broken.evidence().path("recovery");
        assertThat(recovery.path("changedByThisRun").asBoolean()).isTrue();
        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
        assertThat(recovery.path("failedScript").asText()).isEqualTo("V99999__broken.sql");
        assertThat(recovery.path("next").asText()).contains("snapshot から DB を戻し");
        assertThat(broken.evidence().path("schema").path("appliedVersioned").asInt()).isEqualTo(1);
        assertThat(broken.evidence().path("schema").path("latestVersion").asText()).isEqualTo("99998");
        // 失敗の記録が残るので、そのままの再実行は拒む
        refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=99998");
    }

    /** 事後の確認: 1つでも違えば 7。実測に秘密の値を出さない。 */
    private void failedVerifications(Target target) throws Exception {
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        root(MYSQL, "UPDATE ses_main.sys_user SET password = 'admin123' WHERE username = 'admin'");
        MigratorProcess.Result published = refused(7, target.values(), "verify", "--mode=upgrade");
        assertThat(failedTitles(published)).contains("公開されている初期の password を持つ利用者がいない",
                "全ての利用者の password が hash で保存されている");
        String plaintext = MigratorApplicationTest.secret();
        root(MYSQL, "UPDATE ses_main.sys_user SET password = '" + plaintext + "' WHERE username = 'admin'");
        MigratorProcess.Result unhashed = refused(7, target.values(), "verify", "--mode=fresh");
        MigratorApplicationTest.assertNoSecret(unhashed.output(), plaintext);
        root(MYSQL, "UPDATE ses_main.sys_user SET password = '" + adminHash + "' WHERE username = 'admin'");

        root(MYSQL, "CREATE PROCEDURE ses_main.leftover() SELECT 1");
        assertThat(failedTitles(refused(7, target.values(), "verify", "--mode=upgrade"))).containsExactly("作業用の procedure が残っていない");
        root(MYSQL, "DROP PROCEDURE ses_main.leftover");

        // 変更に使う利用者の外が作った trigger
        root(MYSQL, "CREATE TRIGGER ses_main.foreign_definer BEFORE INSERT ON ses_main.m_customer FOR EACH ROW SET @x = 1");
        assertThat(failedTitles(refused(7, target.values(), "verify", "--mode=upgrade")))
                .contains("trigger の件数がこの製品の件数と同じ", "全ての trigger の所有者が、変更に使う利用者と同じ");
        root(MYSQL, "DROP TRIGGER ses_main.foreign_definer");

        // 業務の data は、初回の確認（fresh）では不合格、更新の後の確認（upgrade）では問わない
        root(MYSQL, "UPDATE ses_main.m_organization_unit SET code = 'CHANGED' WHERE code = 'LEGACY'");
        assertThat(failedTitles(refused(7, target.values(), "verify", "--mode=fresh"))).containsExactly("組織は既存 data の移行用の1件だけ");
        assertExit(0, run(target.values(), "verify", "--mode=upgrade"));
        root(MYSQL, "UPDATE ses_main.m_organization_unit SET code = 'LEGACY' WHERE code = 'CHANGED'");
        assertExit(0, run(target.values(), "verify", "--mode=upgrade"));
    }

    // ---- 変更の前の条件（空の schema。どれも何も変えない）

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 利用者の権限の過不足とroleと管理用の利用者を拒む() throws Exception {
        Target target = target("ses_grants", APPLICATION_CHARSET, PRIVILEGES);
        String user = "'mig_ses_grants'@'%'";
        for (String[] change : new String[][]{
                {"REVOKE TRIGGER ON ses_grants.* FROM " + user, "GRANT TRIGGER ON ses_grants.* TO " + user},
                {"REVOKE CREATE TEMPORARY TABLES ON ses_grants.* FROM " + user, "GRANT CREATE TEMPORARY TABLES ON ses_grants.* TO " + user},
                {"GRANT EVENT ON ses_grants.* TO " + user, "REVOKE EVENT ON ses_grants.* FROM " + user},
                {"GRANT ALL PRIVILEGES ON ses_grants.* TO " + user, "REVOKE ALL PRIVILEGES ON ses_grants.* FROM " + user,
                        "GRANT " + PRIVILEGES + " ON ses_grants.* TO " + user},
                {"GRANT PROCESS ON *.* TO " + user, "REVOKE PROCESS ON *.* FROM " + user},
                {"GRANT GRANT OPTION ON ses_grants.* TO " + user, "REVOKE GRANT OPTION ON ses_grants.* FROM " + user},
                {"GRANT SELECT ON ses_migrator_admin.* TO " + user, "REVOKE SELECT ON ses_migrator_admin.* FROM " + user},
                {"GRANT SELECT ON mysql.user TO " + user, "REVOKE SELECT ON mysql.user FROM " + user},
                {"CREATE ROLE 'ses_migrator_role'", "GRANT 'ses_migrator_role' TO " + user, "DROP ROLE 'ses_migrator_role'"},
                {"CREATE ROLE 'ses_migrator_role'", "SET GLOBAL mandatory_roles = 'ses_migrator_role'", "SET GLOBAL mandatory_roles = ''",
                        "DROP ROLE 'ses_migrator_role'"}}) {
            int apply = change[0].startsWith("CREATE ROLE") ? 2 : 1;
            root(MYSQL, Arrays.copyOfRange(change, 0, apply));
            MigratorProcess.Result result = refused(3, target.hash(hash).values(), "migrate", "--mode=fresh");
            assertThat(failedTitles(result)).as(change[apply - 1])
                    .containsExactly("変更に使う利用者の権限が、決めた 14 の権限とちょうど同じ");
            root(MYSQL, Arrays.copyOfRange(change, apply, change.length));
        }
        // 全ての権限を持つ管理用の利用者（RDS の master に当たる）・app 用の利用者
        root(MYSQL, "CREATE USER 'master_ses_grants'@'%' IDENTIFIED BY '" + appPassword + "'",
                "GRANT ALL PRIVILEGES ON *.* TO 'master_ses_grants'@'%' WITH GRANT OPTION");
        refused(3, target.hash(hash).with(MigratorEnvironment.USER, "master_ses_grants").with(MigratorEnvironment.PASSWORD, appPassword)
                .values(), "migrate", "--mode=fresh");
        root(MYSQL, "CREATE USER 'app_ses_grants'@'%' IDENTIFIED BY '" + appPassword + "'",
                "GRANT SELECT, INSERT, UPDATE, DELETE ON ses_grants.* TO 'app_ses_grants'@'%'");
        refused(3, target.hash(hash).with(MigratorEnvironment.USER, "app_ses_grants").with(MigratorEnvironment.PASSWORD, appPassword)
                .values(), "migrate", "--mode=fresh");
        assertEmpty("ses_grants");
    }

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 不正なserverの設定と文字集合と空でないschemaを拒み直し方を出す() throws Exception {
        Target target = target("ses_server", APPLICATION_CHARSET, PRIVILEGES);
        String sqlMode = text("SELECT @@GLOBAL.sql_mode");
        for (String[] change : new String[][]{
                {"SET GLOBAL log_bin_trust_function_creators = 0", "SET GLOBAL log_bin_trust_function_creators = 1", "log_bin_trust_function_creators を 1"},
                {"SET GLOBAL binlog_format = 'MIXED'", "SET GLOBAL binlog_format = 'ROW'", "binlog_format を ROW"},
                {"SET GLOBAL general_log = 1", "SET GLOBAL general_log = 0", "general_log を 0"},
                {"SET GLOBAL time_zone = '+00:00'", "SET GLOBAL time_zone = 'Asia/Tokyo'", "time_zone を Asia/Tokyo"},
                {"SET GLOBAL sql_mode = 'NO_ENGINE_SUBSTITUTION'", "SET GLOBAL sql_mode = '" + sqlMode + "'", "sql_mode を"},
                {"SET GLOBAL character_set_server = 'latin1'", "SET GLOBAL character_set_server = 'utf8mb4'", "character_set_server を utf8mb4"},
                {"SET GLOBAL read_only = 1", "SET GLOBAL read_only = 0", "read replica ではなく"},
                {"ALTER DATABASE ses_server CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci", "ALTER DATABASE ses_server " + APPLICATION_CHARSET,
                        "COLLATE utf8mb4_unicode_ci"}}) {
            root(MYSQL, change[0]);
            try {
                MigratorProcess.Result result = refused(3, target.hash(hash).values(), "migrate", "--mode=fresh");
                JsonNode failed = failed(result);
                assertThat(failed).as(change[0]).hasSize(1);
                assertThat(failed.get(0).path("fix").asText()).contains(change[2]);
            } finally {
                root(MYSQL, change[1]);
            }
        }
        for (String[] object : new String[][]{
                {"CREATE TABLE ses_server.left_over (id INT)", "DROP TABLE ses_server.left_over"},
                {"CREATE VIEW ses_server.left_over AS SELECT 1 AS x", "DROP VIEW ses_server.left_over"},
                {"CREATE PROCEDURE ses_server.left_over() SELECT 1", "DROP PROCEDURE ses_server.left_over"},
                {"CREATE TABLE ses_server.flyway_schema_history (installed_rank INT)", "DROP TABLE ses_server.flyway_schema_history"}}) {
            root(MYSQL, object[0]);
            MigratorProcess.Result result = refused(3, target.hash(hash).values(), "migrate", "--mode=fresh");
            assertThat(failedTitles(result)).as(object[0]).containsExactly("schema に何も無い（table・view・trigger・routine・event が 0）");
            root(MYSQL, object[1]);
        }
        // 履歴表の無い schema の更新・空でない schema を「適用済み」と見なさないこと
        root(MYSQL, "CREATE TABLE ses_server.some_table (id INT)");
        refused(3, target.hash(hash).values(), "migrate", "--mode=upgrade", "--from-version=9");
        root(MYSQL, "DROP TABLE ses_server.some_table");
        assertEmpty("ses_server");
    }

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 接続とTLSの失敗と他の作業のlockを拒む() throws Exception {
        Target target = target("ses_connect", APPLICATION_CHARSET, PRIVILEGES);
        assertExit(8, run(target.hash(hash).with(MigratorEnvironment.PASSWORD, MigratorApplicationTest.secret()), "migrate", "--mode=fresh"));
        String url = target.values().get(MigratorEnvironment.URL);
        MigratorProcess.Result untrusted = run(target.hash(hash).with(MigratorEnvironment.URL, url.substring(0, url.indexOf('&'))),
                "migrate", "--mode=fresh");
        assertExit(8, untrusted);
        assertThat(untrusted.evidence().path("message").asText()).contains("通信の暗号化の検証に失敗しました");
        root(MYSQL, "CREATE DATABASE ses_connect_other");
        assertExit(8, run(target.hash(hash).with(MigratorEnvironment.URL, url.replace("/ses_connect?", "/ses_connect_other?"))
                .with(MigratorEnvironment.EXPECTED_SCHEMA, "ses_connect_other"), "migrate", "--mode=fresh"));
        root(MYSQL, "DROP DATABASE ses_connect_other");

        try (Connection holder = connect(MYSQL); Statement statement = holder.createStatement()) {
            statement.execute("SELECT GET_LOCK('ses_backup_ddl_freeze', 0)");
            MigratorProcess.Result locked = refused(5, target.hash(hash).values(), "migrate", "--mode=fresh");
            assertThat(locked.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
        }
        assertEmpty("ses_connect");
    }

    // ---- 途中の失敗

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 途中の失敗はどこまで適用したかと作り直すことを出し文も値も出さない() throws Exception {
        // 製品の location（classpath:db/migration）は変えず、class path に同じ名前の directory を足して、最初に動く壊れた変更を混ぜる
        Path extra = extraMigrations("broken", Map.of("V0_1__first.sql", "CREATE TABLE migrator_first (id INT);\n",
                "V0_5__broken.sql", "CREATE TABLE migrator_second (id INT);\n"
                        + "INSERT INTO migrator_no_such_table (value) VALUES ('${admin_initial_password_hash}');\n"));
        Target target = target("ses_broken", APPLICATION_CHARSET, PRIVILEGES);

        MigratorProcess.Result broken = process(target.hash(hash).values()).classPath(extra).run("migrate", "--mode=fresh");

        assertExit(6, broken);
        JsonNode evidence = broken.evidence();
        assertThat(evidence.path("recovery").path("changedByThisRun").asBoolean()).isTrue();
        assertThat(evidence.path("recovery").path("recreateSchema").asBoolean()).isTrue();
        assertThat(evidence.path("recovery").path("rerunAsIs").asBoolean(true)).isFalse();
        assertThat(evidence.path("recovery").path("failedScript").asText()).isEqualTo("V0_5__broken.sql");
        assertThat(evidence.path("recovery").path("failedLine").asInt()).isEqualTo(2);
        assertThat(evidence.path("recovery").path("next").asText()).contains("schema を削除");
        assertThat(evidence.path("schema").path("appliedVersioned").asInt()).isEqualTo(1);
        assertThat(evidence.path("schema").path("failedRecords").asInt()).isEqualTo(1);
        assertThat(evidence.path("schema").path("latestVersion").asText()).isEqualTo("0.1");
        assertThat(evidence.path("message").asText()).contains("V0_5__broken.sql").contains("code 1146");
        assertThat(broken.output()).doesNotContain("migrator_no_such_table", "INSERT INTO");
        assertClean(broken);

        // そのままの再実行は拒む（空でない）
        refused(3, target.hash(hash).values(), "migrate", "--mode=fresh");

        // 平文を渡した場合も、process の中で作った hash を含む文の失敗で値を出さない
        Target other = target("ses_broken_plain", APPLICATION_CHARSET, PRIVILEGES);
        MigratorProcess.Result brokenPlain = process(other.plain(plain).values()).classPath(extra).run("migrate", "--mode=fresh");
        assertExit(6, brokenPlain);
    }

    // ---- 保全の記録の DB（Journal）

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 保全の記録のDBを別のinstanceに作り条件に合わなければ拒む() throws Exception {
        Target target = journal("privacy_journal", JOURNAL_PRIVILEGES);
        String app = "--app-server-uuid=" + text("SELECT @@server_uuid");
        String own = "--app-server-uuid=" + text(JOURNAL, "SELECT @@server_uuid");

        // 業務の DB と同じ instance・業務の schema・権限の過不足・server の設定
        assertThat(failedTitles(refused(3, target.values(), "journal", "migrate", "--mode=fresh", own)))
                .containsExactly("業務の DB とは別の DB instance");
        root(JOURNAL, "CREATE TABLE privacy_journal.sys_user (id INT)");
        assertThat(failedTitles(refused(3, target.values(), "journal", "migrate", "--mode=fresh", app)))
                .contains("schema に業務の表が無い");
        root(JOURNAL, "DROP TABLE privacy_journal.sys_user", "GRANT TRIGGER ON privacy_journal.* TO 'mig_privacy_journal'@'%'");
        refused(3, target.values(), "journal", "migrate", "--mode=fresh", app);
        root(JOURNAL, "REVOKE TRIGGER ON privacy_journal.* FROM 'mig_privacy_journal'@'%'", "SET GLOBAL sync_binlog = 0");
        assertThat(failed(refused(3, target.values(), "journal", "migrate", "--mode=fresh", app)).get(0).path("fix").asText())
                .contains("sync_binlog を 1");
        root(JOURNAL, "SET GLOBAL sync_binlog = 1", "SET GLOBAL innodb_flush_log_at_trx_commit = 2");
        refused(3, target.values(), "journal", "migrate", "--mode=fresh", app);
        root(JOURNAL, "SET GLOBAL innodb_flush_log_at_trx_commit = 1");
        refused(7, target.values(), "journal", "verify", "--mode=fresh", app);
        // 業務の命令は、保全の記録の利用者・schema では動かない
        refused(3, target.hash(hash).values(), "migrate", "--mode=fresh");

        MigratorProcess.Result created = run(target.values(), "journal", "migrate", "--mode=fresh", app);
        assertExit(0, created);
        assertThat(created.evidence().path("schema").path("latestVersion").asText()).isEqualTo("1");
        assertThat(created.evidence().path("schema").path("tables").asLong()).isEqualTo(6);
        assertThat(text(JOURNAL, "SELECT GROUP_CONCAT(table_name ORDER BY table_name) FROM information_schema.tables "
                + "WHERE table_schema = 'privacy_journal'"))
                .isEqualTo("flyway_schema_history_privacy_journal,pj_action,pj_command,pj_event,pj_head,pj_lease");

        assertExit(0, run(target.values(), "journal", "verify", "--mode=fresh", app));
        refused(3, target.values(), "journal", "migrate", "--mode=fresh", app);
        MigratorProcess.Result upgraded = run(target.values(), "journal", "migrate", "--mode=upgrade", "--from-version=1", app);
        assertExit(0, upgraded);
        assertThat(upgraded.evidence().path("schema").path("appliedVersioned").asLong()).isZero();

        root(JOURNAL, "CREATE TABLE privacy_journal.unexpected (id INT)");
        refused(7, target.values(), "journal", "verify", "--mode=upgrade", app);
        root(JOURNAL, "DROP TABLE privacy_journal.unexpected");
        // 記録を始めた後: 初回の確認は不合格、更新の後の確認は問わない
        root(JOURNAL, "INSERT INTO privacy_journal.pj_head (tenant_id, subject_ref, revision, event_hash, held, lease_generation) "
                + "VALUES ('default', 'x', 1, REPEAT('0', 64), 0, 0)");
        refused(7, target.values(), "journal", "verify", "--mode=fresh", app);
        assertExit(0, run(target.values(), "journal", "verify", "--mode=upgrade", app));
    }

    // ---- 部品

    /** 接続先と環境変数（変えずに写しを作る）。 */
    private record Target(Map<String, String> values) {

        Target with(String name, String value) {
            Map<String, String> copy = new LinkedHashMap<>(values);
            copy.put(name, value);
            return new Target(copy);
        }

        Target hash(String hash) {
            return with(MigratorEnvironment.ADMIN_HASH, hash);
        }

        Target plain(String plain) {
            return with(MigratorEnvironment.ADMIN_PASSWORD, plain);
        }
    }

    private Target target(String schema, String charset, String privileges) throws Exception {
        return target(MYSQL, schema, charset, privileges);
    }

    private Target journal(String schema, String privileges) throws Exception {
        return target(JOURNAL, schema, JOURNAL_CHARSET, privileges);
    }

    private Target target(MySQLContainer<?> server, String schema, String charset, String privileges) throws Exception {
        root(server, "CREATE DATABASE " + schema + " " + charset,
                "CREATE USER 'mig_" + schema + "'@'%' IDENTIFIED BY '" + dbPassword + "' REQUIRE SSL",
                "GRANT " + privileges + " ON " + schema + ".* TO 'mig_" + schema + "'@'%'");
        Map<String, String> values = new LinkedHashMap<>();
        values.put(MigratorEnvironment.URL, "jdbc:mysql://" + server.getHost() + ":" + server.getFirstMappedPort() + "/" + schema
                + "?sslMode=VERIFY_IDENTITY" + TLS.trustParameters() + "&serverTimezone=Asia/Tokyo");
        values.put(MigratorEnvironment.USER, "mig_" + schema);
        values.put(MigratorEnvironment.PASSWORD, dbPassword);
        values.put(MigratorEnvironment.EXPECTED_HOST, server.getHost());
        values.put(MigratorEnvironment.EXPECTED_SCHEMA, schema);
        return new Target(values);
    }

    /** 製品の location と同じ名前の directory（class path に足す）。 */
    private Path extraMigrations(String name, Map<String, String> scripts) throws IOException {
        Path root = work.resolve("extra-" + name);
        Path directory = Files.createDirectories(root.resolve("db/migration"));
        for (Map.Entry<String, String> script : scripts.entrySet()) {
            Files.writeString(directory.resolve(script.getKey()), script.getValue());
        }
        return root;
    }

    private MigratorProcess process(Map<String, String> environment) {
        return new MigratorProcess(work.resolve("run-" + sequence++)).env(environment).timeoutSeconds(600);
    }

    private MigratorProcess.Result run(Target target, String... args) throws Exception {
        return run(target.values(), args);
    }

    private MigratorProcess.Result run(Map<String, String> environment, String... args) throws Exception {
        return process(environment).run(args);
    }

    private MigratorProcess.Result refused(int expected, Map<String, String> environment, String... args) throws Exception {
        MigratorProcess.Result result = run(environment, args);
        assertExit(expected, result);
        return result;
    }

    private void assertExit(int expected, MigratorProcess.Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
        assertClean(result);
    }

    private void assertClean(MigratorProcess.Result result) {
        MigratorApplicationTest.assertNoSecret(result.output(), dbPassword, appPassword, plain, hash);
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "$2a$", "runbook", ".kiro");
    }

    private static JsonNode failed(MigratorProcess.Result result) {
        ArrayNode failed = JsonNodeFactory.instance.arrayNode();
        result.evidence().path("checks").forEach(check -> {
            if (check.path("ok").isBoolean() && !check.path("ok").asBoolean()) {
                failed.add(check);
            }
        });
        return failed;
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        List<String> titles = new ArrayList<>();
        failed(result).forEach(check -> titles.add(check.path("title").asText()));
        return titles;
    }

    private static List<String> phases(JsonNode evidence) {
        List<String> phases = new ArrayList<>();
        evidence.path("checks").forEach(check -> phases.add(check.path("phase").asText()));
        return phases.stream().distinct().toList();
    }

    private static void assertEmpty(String schema) throws Exception {
        assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = '" + schema + "'")).as("何も変えていない").isZero();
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

    private static long count(String sql) throws SQLException {
        return Long.parseLong(text(sql));
    }

    private static String text(String sql) throws SQLException {
        return text(MYSQL, sql);
    }

    private static String text(MySQLContainer<?> server, String sql) throws SQLException {
        try (Connection connection = connect(server); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        }
    }
}
