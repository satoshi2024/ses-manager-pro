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
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 移行用の image の main を class から別の process で動かし、実 MySQL で確かめる。server は本番（RDS）と同じ条件にする: binlog 有効・
 * {@code log_bin_trust_function_creators=1}・日本時間・{@code require_secure_transport}・root でない 14 の権限の利用者・
 * {@code sslMode=VERIFY_IDENTITY}（他の実 MySQL の試験は root・{@code --skip-log-bin} で、この条件を確かめていなかった）。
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
    private static final String EMPTY_TITLE = "schema に何も無い（table・view・trigger・routine が 0）";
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
    private final List<Process> children = Collections.synchronizedList(new ArrayList<>());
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
        for (MySQLContainer<?> server : List.of(MYSQL, JOURNAL)) {
            // 時刻帯の表は初期化の後に入り、Testcontainers の起動の確認は TLS を使わないため、起動の引数ではなく後から設定する
            root(server, "SET GLOBAL time_zone = 'Asia/Tokyo'", "SET GLOBAL require_secure_transport = ON");
        }
    }

    /** 前の試験の lock が残っていれば（子の process が終わっていない）、空くまで待つ。空かなければ、持ち主を出して失敗する。 */
    @BeforeEach
    void 変更のlockが空くまで待つ() throws Exception {
        free(MYSQL, "ses_backup_ddl_freeze");
        free(JOURNAL, "ses_migrator_journal");
    }

    /** 失敗した試験でも、子の process を必ず終わらせ、終わるのを待つ（lock と、使用中の file を次の試験・片付けへ残さない）。 */
    @AfterEach
    void 子のprocessを終わらせる() throws Exception {
        for (Process child : List.copyOf(children)) {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
            assertThat(child.waitFor(60, TimeUnit.SECONDS)).as("子の process が終わる").isTrue();
        }
    }

    // ---- 作成・事後の確認・更新

    @Test
    @Timeout(value = 1500, unit = TimeUnit.SECONDS)
    void 初回の作成と事後の確認と更新を本番と同じ条件で行い失敗の条件を全て拒む() throws Exception {
        Target target = target("ses_main", APPLICATION_CHARSET, PRIVILEGES);
        root(MYSQL, "CREATE USER 'app_ses_main'@'%' IDENTIFIED BY '" + appPassword + "' REQUIRE SSL",
                "GRANT SELECT, INSERT, UPDATE, DELETE ON ses_main.* TO 'app_ses_main'@'%'");
        Target withApp = target.plain(plain).with(MigratorEnvironment.APP_PASSWORD, appPassword);

        // app 用の利用者の誤りは、取り消せない変更の前に見つける
        for (Target wrong : List.of(withApp.with(MigratorEnvironment.APP_PASSWORD, MigratorApplicationTest.secret()))) {
            refused(3, wrong, "migrate", "--mode=fresh", "--app-user=app_ses_main");
            assertEmpty("ses_main");
        }

        // 初回の作成（平文の password を渡す）
        MigratorProcess.Result created = run(withApp, "migrate", "--mode=fresh", "--app-user=app_ses_main");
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
        assertThat(MigratorProcess.checks(created.output())).as("検査は1項目1行").hasSizeGreaterThan(80)
                .anyMatch(check -> check.path("phase").asText().equals("before")).anyMatch(check -> check.path("phase").asText().equals("after"))
                .noneMatch(check -> check.path("ok").asBoolean(false) && check.path("title").asText().contains("event"));
        assertThat(created.evidence().path("checks").path("total").asInt()).isEqualTo(MigratorProcess.checks(created.output()).size());
        assertThat(created.output().lines().mapToInt(line -> line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).max().orElseThrow())
                .as("log の基盤が切る長さの行が無い").isLessThan(16_000);
        assertThat(comment("ses_main")).as("事後の確認まで合格したら、作業の印を消して元に戻す").isEmpty();
        assertThat(count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE version = '74.3' AND type = 'JDBC' AND success = 1"))
                .as("Java の変更").isEqualTo(1);
        assertThat(BCRYPT.matches(plain, text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'")))
                .as("渡した平文で login できる").isTrue();
        assertThat(text("SELECT password_change_required FROM ses_main.sys_user WHERE username = 'admin'")).isIn("1", "true");
        assertThat(text("SELECT GROUP_CONCAT(DISTINCT definer) FROM information_schema.triggers WHERE trigger_schema = 'ses_main'"))
                .isEqualTo("mig_ses_main@%");
        assertExit(0, run(withApp, "verify", "--mode=fresh", "--app-user=app_ses_main"));

        // 作成済みの DB への誤った初回の作成: 削除へ誘わない
        MigratorProcess.Result again = refused(3, target.hash(hash), "migrate", "--mode=fresh");
        assertThat(failedTitles(again)).containsExactly(EMPTY_TITLE);
        JsonNode recovery = again.evidence().path("recovery");
        assertThat(recovery.path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
        assertThat(recovery.path("next").asText()).contains("作成済みです。削除しないでください").contains("--from-version=" + latest);
        assertThat(again.output()).doesNotContain("schema を削除し、", "同じ命令を実行し直");

        // app 用の利用者の権限の過不足は事後の確認でも不合格
        root(MYSQL, "GRANT CREATE ON ses_main.* TO 'app_ses_main'@'%'");
        try {
            refused(7, withApp, "verify", "--mode=fresh", "--app-user=app_ses_main");
        } finally {
            root(MYSQL, "REVOKE CREATE ON ses_main.* FROM 'app_ses_main'@'%'");
        }

        // 更新: 適用するものが無い更新は 0 件で成功し、初期管理者を変えない（hash を渡す・平文を渡す・何も渡さない）
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        for (Target environment : List.of(target.hash(hash), target.plain(plain), target)) {
            MigratorProcess.Result upgraded = run(environment, "migrate", "--mode=upgrade", "--from-version=" + latest);
            assertExit(0, upgraded);
            assertThat(upgraded.evidence().path("schema").path("appliedVersioned").asLong()).isZero();
            assertThat(text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'")).isEqualTo(adminHash);
            assertThat(comment("ses_main")).isEmpty();
        }
        assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest));
        MigratorProcess.Result idempotent = run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
        assertExit(0, idempotent);
        assertThat(idempotent.evidence().path("schema").path("appliedRepeatable").asLong()).as("同じ hash なら 0 件").isZero();

        refusedUpgrades(target, latest);
        failedVerifications(target, latest);
        unfinishedMarks(target, latest);
        interruptedAtTheEnd(target, latest);
        firstVerificationCannotBeSkipped(target, latest);
        lostConnection(target, latest);
        lostLock(target, latest);
        busyHistoryAtTheEnd(target, latest);
        failedUpgrade(target, latest);
    }

    /** 更新の前の条件: 版の違い・記録の異常・app の稼働・初期管理者の初期の状態。どれも何も変えない。 */
    private void refusedUpgrades(Target target, String latest) throws Exception {
        String from = "--from-version=" + latest;
        MigratorProcess.Result newer = refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=1");
        assertThat(newer.evidence().path("recovery").path("rerunAsIs").asBoolean(true)).isFalse();
        assertThat(newer.evidence().path("recovery").path("next").asText()).contains("--from-version を DB に合わせて書き換えて続けず");

        String history = "ses_main.flyway_schema_history";
        around(MYSQL, "UPDATE " + history + " SET checksum = checksum + 1 WHERE version = '2'",
                "UPDATE " + history + " SET checksum = checksum - 1 WHERE version = '2'", () -> {
                    assertThat(failedTitles(refused(3, target.hash(hash), "migrate", "--mode=upgrade", from)))
                            .singleElement().asString().startsWith("適用の記録が成功だけで");
                    refused(7, target, "verify", "--mode=upgrade");
                });
        around(MYSQL, "INSERT INTO " + history + " (installed_rank, version, description, type, script, checksum, installed_by, "
                + "execution_time, success) VALUES (90001, '9998', 'x', 'SQL', 'V9998__x.sql', 1, 'x', 1, 1)",
                "DELETE FROM " + history + " WHERE installed_rank = 90001", () -> {
                    refused(3, target.hash(hash), "migrate", "--mode=upgrade", from);
                    root(MYSQL, "UPDATE " + history + " SET success = 0 WHERE installed_rank = 90001");
                    // 印の無い失敗の記録（この image の外の道具の跡）では、data が無いと証明できても、作り直しを案内しない
                    MigratorProcess.Result foreign = refused(3, target.hash(hash), "migrate", "--mode=upgrade", from);
                    assertThat(foreign.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
                    assertThat(foreign.evidence().path("recovery").path("next").asText()).contains("snapshot から DB を戻して");
                    assertThat(foreign.output()).doesNotContain("schema を削除し、", "作り直し");
                });

        // 版の抜け（適用済みの最新より前に、適用されていない変更がある）
        Path gap = extraMigrations("gap", Map.of("V50_5__gap.sql", "CREATE TABLE migrator_gap (id INT);\n"));
        assertExit(3, process(target.hash(hash)).classPath(gap).run(target.args("migrate", "--mode=upgrade", from)));
        assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ses_main' "
                + "AND table_name = 'migrator_gap'")).as("何も変えない").isZero();

        // app の稼働
        String instances = "ses_main.sys_backup_quiesce_instance";
        around(MYSQL, "INSERT INTO " + instances + " (instance_id, host_name, db_client_host, db_connection_id, "
                + "app_commit, protocol_version, poll_interval_ms, heartbeat_interval_ms, fence_after_ms, max_hold_checkpoint_ms, "
                + "max_hold_full_ms, scheduling_enabled, status, gate_state, started_at, last_beat_at) VALUES "
                + "('00000000-0000-0000-0000-000000000001', 'h', 'h', 1, 'x', 1, 1, 1, 1, 1, 1, 1, 'RUNNING', 'OPEN', UTC_TIMESTAMP(6), "
                + "UTC_TIMESTAMP(6))", "DELETE FROM " + instances, () -> {
                    assertThat(failedTitles(refused(3, target.hash(hash), "migrate", "--mode=upgrade", from)))
                            .containsExactly("app の全ての instance が止まっている");
                    root(MYSQL, "UPDATE " + instances + " SET gate_state = 'DISABLED', last_beat_at = UTC_TIMESTAMP(6)");
                    refused(3, target.hash(hash), "migrate", "--mode=upgrade", from);
                    root(MYSQL, "UPDATE " + instances + " SET status = 'STOPPED', gate_state = 'SHUTDOWN'");
                    assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", from));
                    root(MYSQL, "UPDATE " + instances + " SET status = 'RUNNING', last_beat_at = UTC_TIMESTAMP(6) - INTERVAL 301 SECOND");
                    assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", from));
                });

        // 初期管理者が初期の状態なら、password を渡さない更新は拒む
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        around(MYSQL, "UPDATE ses_main.sys_user SET password = 'admin123' WHERE username = 'admin'",
                "UPDATE ses_main.sys_user SET password = '" + adminHash + "' WHERE username = 'admin'",
                () -> refused(4, target, "migrate", "--mode=upgrade", from));
    }

    /** 事後の確認: 1つでも違えば 7。実測に秘密の値を出さない。 */
    private void failedVerifications(Target target, String latest) throws Exception {
        String adminHash = text("SELECT password FROM ses_main.sys_user WHERE username = 'admin'");
        String restore = "UPDATE ses_main.sys_user SET password = '" + adminHash + "' WHERE username = 'admin'";
        around(MYSQL, "UPDATE ses_main.sys_user SET password = 'admin123' WHERE username = 'admin'", restore, () -> {
            MigratorProcess.Result published = refused(7, target, "verify", "--mode=upgrade");
            assertThat(failedTitles(published)).contains("公開されている初期の password を持つ利用者がいない",
                    "全ての利用者の password が hash で保存されている");
            String plaintext = MigratorApplicationTest.secret();
            root(MYSQL, "UPDATE ses_main.sys_user SET password = '" + plaintext + "' WHERE username = 'admin'");
            MigratorApplicationTest.assertNoSecret(refused(7, target, "verify", "--mode=fresh").output(), plaintext);
        });
        around(MYSQL, "CREATE PROCEDURE ses_main.leftover() SELECT 1", "DROP PROCEDURE ses_main.leftover", () -> {
            assertThat(failedTitles(refused(7, target, "verify", "--mode=upgrade"))).containsExactly("作業用の procedure が残っていない");
            // 更新の後の確認の不合格: 変更は終わっているので、直して verify を合格させるまで次の更新を始めない。snapshot からは戻させない
            MigratorProcess.Result unverified = refused(7, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
            assertThat(unverified.evidence().path("recovery").path("next").asText()).contains("verify --mode=upgrade を実行し直し")
                    .contains("schema を削除せず、snapshot からも戻さないで");
            assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLIED|" + latest);
            // 作成済みの DB への fresh は、確認を先に求める（削除・復元へ誘わない）
            MigratorProcess.Result blocked = refused(3, target.hash(hash), "migrate", "--mode=fresh");
            assertThat(blocked.evidence().path("recovery").path("next").asText()).contains("verify").contains("snapshot からも戻さず");
            // 弱い確認（形の違い）では印を消さない
            MigratorProcess.Result wrong = refused(7, target, "verify", "--mode=fresh");
            assertThat(wrong.evidence().path("recovery").path("next").asText()).contains("--mode=upgrade");
            assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLIED|" + latest);
        });
        assertExit(0, run(target, "verify", "--mode=upgrade"));
        assertThat(comment("ses_main")).as("事後の確認が合格したら印を消す").isEmpty();

        // 確認が合格しないまま（適用の終わりの印）からも、更新は続けられる（確認の誤りを直すのに新しい変更が要る時に、進めなくならない）
        around(MYSQL, "ALTER TABLE ses_main.flyway_schema_history COMMENT = 'SES_MIGRATOR|upgrade|APPLIED|1|" + latest + "|元の注記'",
                "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''", () -> {
                    refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=1");
                    // 同じ版の image（未適用が無い）では、確認を先に合格させる
                    MigratorProcess.Result same = refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
                    assertThat(same.evidence().path("recovery").path("next").asText()).contains("verify").contains("snapshot からも戻さず");
                    Path next = extraMigrations("next", Map.of("V99980__next.sql", "SELECT 1;\n"));
                    MigratorProcess.Result upgraded = process(target.hash(hash)).classPath(next)
                            .run(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
                    assertExit(0, upgraded);
                    assertThat(upgraded.evidence().path("schema").path("appliedVersioned").asInt()).isEqualTo(1);
                    assertThat(comment("ses_main")).as("元の comment を保つ").isEqualTo("元の注記");
                });
        root(MYSQL, "DELETE FROM ses_main.flyway_schema_history WHERE version = '99980'");

        // 変更に使う利用者の外が作った trigger
        around(MYSQL, "CREATE TRIGGER ses_main.foreign_definer BEFORE INSERT ON ses_main.m_customer FOR EACH ROW SET @x = 1",
                "DROP TRIGGER ses_main.foreign_definer", () -> assertThat(failedTitles(refused(7, target, "verify", "--mode=upgrade")))
                        .contains("trigger の件数がこの製品の件数と同じ", "全ての trigger の所有者が、変更に使う利用者と同じ"));

        // 業務の data は、初回の確認（fresh）では不合格、更新の後の確認（upgrade）では問わない
        around(MYSQL, "UPDATE ses_main.m_organization_unit SET code = 'CHANGED' WHERE code = 'LEGACY'",
                "UPDATE ses_main.m_organization_unit SET code = 'LEGACY' WHERE code = 'CHANGED'", () -> {
                    assertThat(failedTitles(refused(7, target, "verify", "--mode=fresh"))).containsExactly("組織は既存 data の移行用の1件だけ");
                    assertExit(0, run(target, "verify", "--mode=upgrade"));
                });
        assertExit(0, run(target, "verify", "--mode=upgrade"));
    }

    /** 強制終了（失敗の行が残らない）の跡: 印だけが残る。更新も事後の確認も合格させず、snapshot から戻すことだけを案内する。 */
    private void unfinishedMarks(Target target, String latest) throws Exception {
        around(MYSQL, "ALTER TABLE ses_main.flyway_schema_history COMMENT = 'SES_MIGRATOR|upgrade|APPLYING|1|99999|元の注記'",
                "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''", () -> {
                    for (String[] args : new String[][]{{"migrate", "--mode=upgrade", "--from-version=" + latest}, {"migrate", "--mode=fresh"}}) {
                        MigratorProcess.Result result = refused(3, target.hash(hash), args);
                        JsonNode recovery = result.evidence().path("recovery");
                        assertThat(recovery.path("next").asText()).contains("前の更新が終わっていません").contains("snapshot から DB を戻して");
                        assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
                        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
                        assertThat(result.output()).doesNotContain("schema を削除し、", "同じ命令を実行し直");
                    }
                    MigratorProcess.Result verified = refused(7, target, "verify", "--mode=upgrade");
                    assertThat(failedTitles(verified)).containsExactly("DB の変更が途中で終わっておらず、この製品の版まで適用されている");
                    assertThat(verified.evidence().path("recovery").path("next").asText()).contains("snapshot から DB を戻して");
                    assertThat(comment("ses_main")).as("途中の印は、確認では消さない").startsWith("SES_MIGRATOR|upgrade|APPLYING");
                });
        // 適用が終わった印は、事後の確認の合格で、元の comment へ戻す
        around(MYSQL, "ALTER TABLE ses_main.flyway_schema_history COMMENT = 'SES_MIGRATOR|fresh|APPLIED||" + latest + "|元の ''注記'' | \\\\ 2'",
                "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''", () -> {
                    // 初回の作成の印は、app をまだ起動していなければ、厳しい確認（fresh）だけで消す
                    refused(7, target, "verify", "--mode=upgrade");
                    assertExit(0, run(target, "verify", "--mode=fresh"));
                    assertThat(comment("ses_main")).isEqualTo("元の '注記' | \\ 2");
                    // 元の comment は、更新の印の後でも保つ
                    assertExit(0, run(target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest));
                    assertThat(comment("ses_main")).isEqualTo("元の '注記' | \\ 2");
                });
    }

    /**
     * 版のある変更が全て終わった後（残りは繰返しの変更と確認）に切れた跡。「確認を合格させる」と言い続けず（合格しない）、初回の作成は作り直し、
     * 更新は同じ版の image で続ける。
     */
    private void interruptedAtTheEnd(Target target, String latest) throws Exception {
        String history = "ses_main.flyway_schema_history";
        String admin = "script = '" + AdminInitialPassword.SCRIPT + "'";
        // 初回の作成: 初期管理者の変更が一度も成功していない
        around(MYSQL, "CREATE TABLE ses_migrator_admin.saved_history AS SELECT * FROM " + history + " WHERE " + admin,
                "DROP TABLE ses_migrator_admin.saved_history",
                () -> around(MYSQL, "DELETE FROM " + history + " WHERE " + admin, "INSERT INTO " + history + " SELECT * FROM ses_migrator_admin.saved_history",
                        () -> around(MYSQL, "ALTER TABLE " + history + " COMMENT = 'SES_MIGRATOR|fresh|APPLYING||" + latest + "|'",
                                "ALTER TABLE " + history + " COMMENT = ''", () -> {
                                    for (String command : List.of("migrate", "verify")) {
                                        MigratorProcess.Result result = refused(command.equals("migrate") ? 3 : 7, target.hash(hash), command, "--mode=fresh");
                                        assertThat(result.evidence().path("recovery").path("recreateSchema").asBoolean()).as(result.output()).isTrue();
                                    }
                                })));
        // 更新: 初期管理者の変更の途中（作業用の procedure が残る）。確認は不合格で、続きを案内し、続きが片付けて合格する
        around(MYSQL, "CREATE DEFINER='mig_ses_main'@'%' PROCEDURE ses_main.__ses_admin_initial_password() SELECT 1",
                "DROP PROCEDURE IF EXISTS ses_main.__ses_admin_initial_password",
                () -> around(MYSQL, "ALTER TABLE " + history + " COMMENT = 'SES_MIGRATOR|upgrade|APPLYING|" + latest + "|" + latest + "|元の注記'",
                        "ALTER TABLE " + history + " COMMENT = ''", () -> {
                            MigratorProcess.Result verified = refused(7, target, "verify", "--mode=upgrade");
                            assertThat(verified.evidence().path("recovery").path("next").asText())
                                    .contains("--mode=upgrade --from-version=" + latest).contains("snapshot からも戻さず");
                            assertThat(verified.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
                            assertThat(comment("ses_main")).as("不合格では消さない").startsWith("SES_MIGRATOR|upgrade|APPLYING|");
                            assertExit(0, run(target.plain(plain), "migrate", "--mode=upgrade", "--from-version=" + latest));
                            assertThat(comment("ses_main")).isEqualTo("元の注記");
                            assertThat(count("SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = 'ses_main'")).isZero();
                        }));
        // 作業の印を書けない長さの comment は、変更の直前ではなく検査で止める
        around(MYSQL, "ALTER TABLE " + history + " COMMENT = '" + "x".repeat(1_990) + "'", "ALTER TABLE " + history + " COMMENT = ''",
                () -> assertThat(failedTitles(refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest)))
                        .containsExactly("適用の記録の表の comment に、作業の印を書ける長さの余裕がある"));
    }

    /** 初回の確認を、同じ版の image の更新（弱い確認）で通り抜けさせない。新しい版の image で続けた時も、初回の範囲で確かめ、印も初回のまま。 */
    private void firstVerificationCannotBeSkipped(Target target, String latest) throws Exception {
        String history = "ses_main.flyway_schema_history";
        Path next = extraMigrations("fresh-next", Map.of("V99981__next.sql", "SELECT 1;\n"));
        try {
            around(MYSQL, "ALTER TABLE " + history + " COMMENT = 'SES_MIGRATOR|fresh|APPLIED||" + latest + "|'",
                    "ALTER TABLE " + history + " COMMENT = ''", () -> {
                        MigratorProcess.Result same = refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
                        assertThat(same.evidence().path("recovery").path("next").asText()).contains("verify");
                        around(MYSQL, "UPDATE ses_main.m_organization_unit SET code = 'CHANGED' WHERE code = 'LEGACY'",
                                "UPDATE ses_main.m_organization_unit SET code = 'LEGACY' WHERE code = 'CHANGED'", () -> {
                                    MigratorProcess.Result continued = process(target.hash(hash)).classPath(next)
                                            .run(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
                                    assertExit(7, continued);
                                    assertThat(failedTitles(continued)).containsExactly("組織は既存 data の移行用の1件だけ");
                                    assertThat(continued.evidence().path("recovery").path("next").asText()).contains("verify --mode=fresh");
                                    assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|fresh|APPLIED|" + latest + "|99981|");
                                });
                        assertExit(7, process(target).classPath(next).run(target.args("verify", "--mode=upgrade")));
                        assertExit(0, process(target).classPath(next).run(target.args("verify", "--mode=fresh")));
                        assertThat(comment("ses_main")).isEmpty();
                    });
            // 新しい版が途中で失敗した時は、data が無いように見えても、作り直さずに snapshot から戻す（実行の証拠も、後の確認も）
            root(MYSQL, "DELETE FROM " + history + " WHERE version = '99981'");
            Path broken = extraMigrations("fresh-broken", Map.of("V99982__broken.sql", "SELECT * FROM migrator_no_such_table;\n"));
            around(MYSQL, "ALTER TABLE " + history + " COMMENT = 'SES_MIGRATOR|fresh|APPLIED||" + latest + "|'",
                    "ALTER TABLE " + history + " COMMENT = ''", () -> {
                        MigratorProcess.Result failed = process(target.hash(hash)).classPath(broken)
                                .run(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
                        assertExit(6, failed);
                        assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|fresh|APPLYING|" + latest + "|99982|");
                        for (MigratorProcess.Result result : List.of(failed, refused(3, target.hash(hash), "migrate", "--mode=fresh"),
                                refused(7, target, "verify", "--mode=fresh"))) {
                            assertThat(result.evidence().path("recovery").path("recreateSchema").asBoolean(true)).as(result.output()).isFalse();
                            assertThat(result.evidence().path("recovery").path("next").asText()).contains("snapshot から DB を戻し");
                            assertThat(result.output()).doesNotContain("schema を削除し、");
                        }
                    });
        } finally {
            root(MYSQL, "DELETE FROM " + history + " WHERE version IN ('99981', '99982')");
        }
    }

    /** 変更（{@code SELECT SLEEP}）の実行中の接続の番号。役割は、数ではなく持っている lock と実行中の文で決める。 */
    private record Roles(long change, long flywayLock, long freezeLock) {
    }

    /**
     * 変更の実行中まで待ち、接続を役割で特定する: 変更を実行中の接続、Flyway の lock を持つ接続（適用の記録を書く接続）、DDL の lock を持つ接続。
     * そろわなければ、server の状態（接続の一覧と lock の持ち主）を出して失敗する。
     */
    private Roles roles(MigratorProcess process, Process running, CompletableFuture<String> output) throws Exception {
        String change = null;
        String flywayLock = null;
        String freezeLock = null;
        for (int attempt = 0; attempt < 1200 && running.isAlive(); attempt++) {
            change = text("SELECT MAX(id) FROM information_schema.processlist WHERE user = 'mig_ses_main' AND info LIKE 'SELECT SLEEP%'");
            flywayLock = text("SELECT MAX(t.processlist_id) FROM performance_schema.metadata_locks l JOIN performance_schema.threads t "
                    + "ON t.thread_id = l.owner_thread_id WHERE l.object_type = 'USER LEVEL LOCK' AND LOWER(l.object_name) LIKE 'flyway-%' "
                    + "AND l.lock_status = 'GRANTED' AND t.processlist_user = 'mig_ses_main'");
            freezeLock = text("SELECT IS_USED_LOCK('ses_backup_ddl_freeze')");
            if (change != null && flywayLock != null && freezeLock != null) {
                return new Roles(Long.parseLong(change), Long.parseLong(flywayLock), Long.parseLong(freezeLock));
            }
            Thread.sleep(100);
        }
        String state = state(MYSQL);
        throw new AssertionError("変更の実行中の接続がそろわない（変更 " + change + "、Flyway の lock " + flywayLock + "、DDL の lock " + freezeLock
                + "）。server の状態:\n" + state + "\n" + (running.isAlive() ? "（process は実行中）" : process.await(running, output).output()));
    }

    /**
     * 更新の途中で、変更の接続が切れる（root から KILL する）。変更（DDL）は確定しているのに、成功の行も失敗の行も残らない（Flyway は変更の実行と
     * 適用の記録を同じ接続で行う）。「変わっていない」「同じ命令を実行し直す」と言わず、印が残って次の更新を止める。
     */
    private void lostConnection(Target target, String latest) throws Exception {
        Path slow = extraMigrations("slow", Map.of("V99990__slow.sql", "CREATE TABLE migrator_kill (id INT);\nSELECT SLEEP(20);\n"));
        MigratorProcess process = process(target.hash(hash)).classPath(slow);
        Process running = process.start(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
        CompletableFuture<String> output = process.read(running);
        Roles roles = roles(process, running, output);
        String state = state(MYSQL);
        assertThat(roles.flywayLock()).as("変更の実行と適用の記録は同じ接続（別になるのは Percona の strict mode だけ）\n" + state).isEqualTo(roles.change());
        assertThat(roles.freezeLock()).as("DDL の lock は専用の接続\n" + state).isNotEqualTo(roles.change());
        assertThat(count("SELECT COUNT(*) FROM performance_schema.variables_by_thread v JOIN performance_schema.threads t "
                + "ON t.thread_id = v.thread_id WHERE t.processlist_user = 'mig_ses_main' AND v.variable_name = 'wait_timeout' "
                + "AND v.variable_value <> '86400'")).as("変更の間の接続は、server に切られないように長くしてある").isZero();
        root(MYSQL, "KILL " + roles.change());

        MigratorProcess.Result lost = process.await(running, output);

        try {
            assertExit(6, lost);
            assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ses_main' "
                    + "AND table_name = 'migrator_kill'")).as("変更は確定している").isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE version = '99990'")).as("記録は残らない").isZero();
            JsonNode recovery = lost.evidence().path("recovery");
            assertThat(recovery.path("changedByThisRun").isNull()).isTrue();
            assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
            assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
            assertThat(recovery.path("startedMigrations").asInt()).isEqualTo(1);
            assertThat(recovery.path("next").asText()).contains("snapshot");
            assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLYING|" + latest);
            MigratorProcess.Result again = refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + latest);
            assertThat(again.evidence().path("recovery").path("next").asText()).contains("snapshot から DB を戻して");
        } finally {
            root(MYSQL, "DROP TABLE IF EXISTS ses_main.migrator_kill", "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''");
        }
    }

    /** DDL の lock の接続だけが切れる: 実行中の変更は終わり、次の変更を始めずに止める（backup や別の作業が始められる状態で続けない）。 */
    private void lostLock(Target target, String latest) throws Exception {
        Path slow = extraMigrations("lost-lock", Map.of("V99990__slow.sql", "SELECT SLEEP(20);\n",
                "V99991__next.sql", "CREATE TABLE migrator_next (id INT);\n"));
        MigratorProcess process = process(target.hash(hash)).classPath(slow);
        Process running = process.start(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
        CompletableFuture<String> output = process.read(running);
        Roles roles = roles(process, running, output);
        root(MYSQL, "KILL " + roles.freezeLock());

        MigratorProcess.Result lost = process.await(running, output);

        try {
            assertExit(6, lost);
            assertThat(lost.evidence().path("message").asText()).contains("lock を途中で失ったため、次の変更を始めずに止めました");
            assertThat(lost.evidence().path("schema").path("appliedVersioned").asInt()).as("実行中の変更は終わる").isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'ses_main' AND table_name = 'migrator_next'"))
                    .as("次の変更は始めない").isZero();
            assertThat(count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE success = 0")).as("失敗の行も書かない").isZero();
            assertThat(lost.evidence().path("recovery").path("rerunAsIs").asBoolean(true)).isFalse();
            assertThat(lost.evidence().path("recovery").path("next").asText()).contains("snapshot");
            assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLYING|" + latest + "|99991|");
        } finally {
            root(MYSQL, "DELETE FROM ses_main.flyway_schema_history WHERE version = '99990'",
                    "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''");
        }
    }

    /**
     * 変更の間に、別の接続が履歴表を transaction の中で読んだままになる（DBA が進み具合を見た等）。終わりの印を書けないまま止まり続けず、
     * 「全て適用済み・印だけ未更新」と言い、確認で続けられる。
     */
    private void busyHistoryAtTheEnd(Target target, String latest) throws Exception {
        Path slow = extraMigrations("busy-end", Map.of("V99990__slow.sql", "SELECT SLEEP(20);\n"));
        MigratorProcess process = process(target.hash(hash)).classPath(slow);
        Process running = process.start(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));
        CompletableFuture<String> output = process.read(running);
        try {
            roles(process, running, output);
            MigratorProcess.Result busy;
            try (Connection reader = connect(MYSQL); Statement statement = reader.createStatement()) {
                reader.setAutoCommit(false);
                statement.executeQuery("SELECT COUNT(*) FROM ses_main.flyway_schema_history").close();
                busy = process.await(running, output);
                reader.rollback();
            }
            assertExit(7, busy);
            assertThat(busy.evidence().path("message").asText()).contains("全て適用しましたが、作業の印を更新できません").contains("1205");
            JsonNode recovery = busy.evidence().path("recovery");
            assertThat(recovery.path("changedByThisRun").asBoolean()).isTrue();
            assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
            assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
            assertThat(recovery.path("next").asText()).contains("全て適用済み").contains("snapshot から戻さず").contains("verify --mode=upgrade");
            assertThat(count("SELECT COUNT(*) FROM ses_main.flyway_schema_history WHERE version = '99990' AND success = 1")).isEqualTo(1);
            assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLYING|" + latest + "|99990|");
            // 次の更新は、確認を先に求める（snapshot から戻させない）。変更に使った版でない image では、確認も合格させない
            MigratorProcess.Result next = refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=99990");
            assertThat(next.evidence().path("recovery").path("next").asText()).contains("verify").contains("snapshot からも戻さず");
            MigratorProcess.Result other = refused(7, target, "verify", "--mode=upgrade");
            assertThat(other.evidence().path("recovery").path("next").asText()).as("内容の不合格の案内で覆わない")
                    .contains("変更に使った版の image で verify").doesNotContain("snapshot から DB を戻して");
            MigratorProcess.Result wrongMode = process(target).classPath(slow).run(target.args("verify", "--mode=fresh"));
            assertExit(7, wrongMode);
            assertThat(wrongMode.evidence().path("recovery").path("next").asText()).as("確認の形の違いの案内も覆わない")
                    .contains("--mode=upgrade で実行してください").doesNotContain("snapshot から DB を戻して");
            MigratorProcess.Result verified = process(target).classPath(slow).run(target.args("verify", "--mode=upgrade"));
            assertExit(0, verified);
            assertThat(comment("ses_main")).as("確認が合格したら、印を消す").isEmpty();
        } finally {
            root(MYSQL, "DELETE FROM ses_main.flyway_schema_history WHERE version = '99990'",
                    "ALTER TABLE ses_main.flyway_schema_history COMMENT = ''");
        }
    }

    /** 更新の途中の失敗: 作り直しでもそのままの再実行でもなく、snapshot から戻す。 */
    private void failedUpgrade(Target target, String latest) throws Exception {
        Path extra = extraMigrations("late", Map.of("V99998__late.sql", "CREATE TABLE migrator_late (id INT);\n",
                "V99999__broken.sql", "SELECT * FROM migrator_no_such_table;\n"));

        MigratorProcess.Result broken = process(target.hash(hash)).classPath(extra)
                .run(target.args("migrate", "--mode=upgrade", "--from-version=" + latest));

        assertExit(6, broken);
        JsonNode recovery = broken.evidence().path("recovery");
        assertThat(recovery.path("changedByThisRun").asBoolean()).isTrue();
        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
        assertThat(recovery.path("failedScript").asText()).isEqualTo("V99999__broken.sql");
        assertThat(recovery.path("next").asText()).contains("作業の前に取った snapshot から DB を戻し");
        assertThat(broken.evidence().path("schema").path("appliedVersioned").asInt()).isEqualTo(1);
        assertThat(broken.evidence().path("schema").path("latestVersion").asText()).isEqualTo("99998");
        assertThat(comment("ses_main")).startsWith("SES_MIGRATOR|upgrade|APPLYING|" + latest);
        // 失敗の記録と印が残るので、そのままの再実行も、版を書き換えた再実行も拒む
        for (String from : List.of(latest, "99998")) {
            refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=" + from);
        }
    }

    // ---- 変更の前の条件（空の schema。どれも何も変えない）

    @Test
    @Timeout(value = 400, unit = TimeUnit.SECONDS)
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
            try {
                MigratorProcess.Result result = refused(3, target.hash(hash), "migrate", "--mode=fresh");
                assertThat(failedTitles(result)).as(change[apply - 1])
                        .containsExactly("変更に使う利用者の権限が、決めた 14 の権限とちょうど同じ");
                assertThat(failed(result).get(0).path("fix").asText()).as("利用者を消させない（trigger の所有者）").contains("削除・作り直し・改名しないで");
            } finally {
                root(MYSQL, Arrays.copyOfRange(change, apply, change.length));
            }
        }
        // 全ての権限を持つ管理用の利用者（RDS の master に当たる）・app 用の利用者
        root(MYSQL, "CREATE USER 'master_ses_grants'@'%' IDENTIFIED BY '" + appPassword + "'",
                "GRANT ALL PRIVILEGES ON *.* TO 'master_ses_grants'@'%' WITH GRANT OPTION");
        refused(3, target.hash(hash).with(MigratorEnvironment.USER, "master_ses_grants").with(MigratorEnvironment.PASSWORD, appPassword),
                "migrate", "--mode=fresh");
        root(MYSQL, "CREATE USER 'app_ses_grants'@'%' IDENTIFIED BY '" + appPassword + "'",
                "GRANT SELECT, INSERT, UPDATE, DELETE ON ses_grants.* TO 'app_ses_grants'@'%'");
        refused(3, target.hash(hash).with(MigratorEnvironment.USER, "app_ses_grants").with(MigratorEnvironment.PASSWORD, appPassword),
                "migrate", "--mode=fresh");
        assertEmpty("ses_grants");
    }

    @Test
    @Timeout(value = 400, unit = TimeUnit.SECONDS)
    void 不正なserverの設定と文字集合と空でないschemaを拒み直し方を出す() throws Exception {
        Target target = target("ses_server", APPLICATION_CHARSET, PRIVILEGES);
        String sqlMode = text("SELECT @@GLOBAL.sql_mode");
        for (String[] change : new String[][]{
                {"SET GLOBAL log_bin_trust_function_creators = 0", "SET GLOBAL log_bin_trust_function_creators = 1", "log_bin_trust_function_creators を 1"},
                {"SET GLOBAL binlog_format = 'MIXED'", "SET GLOBAL binlog_format = 'ROW'", "binlog_format を ROW"},
                {"SET GLOBAL general_log = 1", "SET GLOBAL general_log = 0", "general_log を 0"},
                {"SET GLOBAL time_zone = '+00:00'", "SET GLOBAL time_zone = 'Asia/Tokyo'", "time_zone を Asia/Tokyo"},
                {"SET GLOBAL character_set_server = 'latin1'", "SET GLOBAL character_set_server = 'utf8mb4'", "collation_server を"},
                {"SET GLOBAL innodb_print_all_deadlocks = 0", "SET GLOBAL innodb_print_all_deadlocks = 1", "innodb_print_all_deadlocks を 1"},
                {"SET GLOBAL require_secure_transport = 0", "SET GLOBAL require_secure_transport = 1", "require_secure_transport を 1"},
                {"SET GLOBAL wait_timeout = 600", "SET GLOBAL wait_timeout = 28800", "wait_timeout を 28800"},
                {"SET GLOBAL sql_require_primary_key = 1", "SET GLOBAL sql_require_primary_key = 0", "sql_require_primary_key を 0"},
                {"SET GLOBAL init_connect = 'SET SESSION sort_buffer_size = 262144'", "SET GLOBAL init_connect = ''", "init_connect を空"},
                {"SET GLOBAL sql_mode = 'NO_ENGINE_SUBSTITUTION'", "SET GLOBAL sql_mode = '" + sqlMode + "'", "sql_mode を"},
                {"SET GLOBAL read_only = 1", "SET GLOBAL read_only = 0", "read replica ではなく"},
                {"ALTER DATABASE ses_server CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci", "ALTER DATABASE ses_server " + APPLICATION_CHARSET,
                        "COLLATE utf8mb4_unicode_ci"}}) {
            around(MYSQL, change[0], change[1], () -> {
                MigratorProcess.Result result = refused(3, target.hash(hash), "migrate", "--mode=fresh");
                assertThat(failed(result)).as(change[0]).anyMatch(check -> check.path("fix").asText().contains(change[2]))
                        .hasSizeLessThanOrEqualTo(2);
            });
        }
        for (String[] object : new String[][]{
                {"CREATE TABLE ses_server.left_over (id INT)", "DROP TABLE ses_server.left_over"},
                {"CREATE VIEW ses_server.left_over AS SELECT 1 AS x", "DROP VIEW ses_server.left_over"},
                {"CREATE PROCEDURE ses_server.left_over() SELECT 1", "DROP PROCEDURE ses_server.left_over"}}) {
            around(MYSQL, object[0], object[1], () -> {
                MigratorProcess.Result result = refused(3, target.hash(hash), "migrate", "--mode=fresh");
                assertThat(failedTitles(result)).as(object[0]).containsExactly(EMPTY_TITLE);
                assertThat(result.evidence().path("recovery").path("next").asText()).contains("削除しないでください").contains("接続先");
                assertThat(result.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
            });
        }
        // 履歴表の無い schema の更新・空でない schema を「適用済み」と見なさないこと
        around(MYSQL, "CREATE TABLE ses_server.some_table (id INT)", "DROP TABLE ses_server.some_table",
                () -> refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=9"));
        assertEmpty("ses_server");
    }

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 接続とTLSの失敗と他の作業のlockを拒む() throws Exception {
        Target target = target("ses_connect", APPLICATION_CHARSET, PRIVILEGES);
        refused(8, target.hash(hash).with(MigratorEnvironment.PASSWORD, MigratorApplicationTest.secret()), "migrate", "--mode=fresh");
        String url = target.values().get(MigratorEnvironment.URL);
        MigratorProcess.Result untrusted = refused(8, target.hash(hash).with(MigratorEnvironment.URL, url.substring(0, url.indexOf('&'))),
                "migrate", "--mode=fresh");
        assertThat(untrusted.evidence().path("message").asText()).contains("通信の暗号化の検証に失敗しました");
        // この利用者に見えない schema（host の名前が証明書と違う接続は、CI の verify-migrator-image.sh が確かめる）
        around(MYSQL, "CREATE DATABASE ses_connect_other", "DROP DATABASE ses_connect_other",
                () -> refused(8, target.hash(hash).with(MigratorEnvironment.URL, url.replace("/ses_connect?", "/ses_connect_other?"))
                        .schema("ses_connect_other"), "migrate", "--mode=fresh"));

        try (Connection holder = connect(MYSQL); Statement statement = holder.createStatement()) {
            statement.execute("SELECT GET_LOCK('ses_backup_ddl_freeze', 0)");
            MigratorProcess.Result locked = refused(5, target.hash(hash), "migrate", "--mode=fresh");
            assertThat(locked.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
            assertThat(locked.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
        }
        assertEmpty("ses_connect");

        // 別の task が初回の作成を実行中（印があり、lock を持っている）。途中の状態を見て、その schema の削除を案内しない
        around(MYSQL, "CREATE TABLE ses_connect.flyway_schema_history (installed_rank INT PRIMARY KEY, version VARCHAR(50), description VARCHAR(200), "
                + "type VARCHAR(20), script VARCHAR(1000), checksum INT, installed_by VARCHAR(100), installed_on TIMESTAMP, execution_time INT, "
                + "success BOOL) COMMENT = 'SES_MIGRATOR|fresh|APPLYING||1|'", "DROP TABLE ses_connect.flyway_schema_history", () -> {
                    try (Connection holder = connect(MYSQL); Statement statement = holder.createStatement()) {
                        statement.execute("SELECT GET_LOCK('ses_backup_ddl_freeze', 0)");
                        for (String command : List.of("migrate", "verify")) {
                            MigratorProcess.Result running = refused(5, target.hash(hash), command, "--mode=fresh");
                            assertThat(running.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
                            assertThat(running.output()).doesNotContain("schema を削除し、", "作り直し");
                        }
                    }
                    // 実行中でなければ（lock が空いている）、終わらなかった初回の作成
                    assertThat(refused(3, target.hash(hash), "migrate", "--mode=fresh").evidence().path("recovery").path("recreateSchema").asBoolean())
                            .isTrue();
                });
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

        MigratorProcess.Result broken = process(target.hash(hash)).classPath(extra).run(target.args("migrate", "--mode=fresh"));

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
        assertThat(comment("ses_broken")).startsWith("SES_MIGRATOR|fresh|APPLYING|");

        // そのままの再実行は拒む。利用者の data が無いと証明できるので、作り直しを案内する
        MigratorProcess.Result again = refused(3, target.hash(hash), "migrate", "--mode=fresh");
        assertThat(again.evidence().path("recovery").path("recreateSchema").asBoolean()).isTrue();
        assertThat(again.evidence().path("recovery").path("next").asText()).contains("利用者の data はまだ無いので、schema を削除し");
        // 途中の初回の作成を、更新で続けさせない
        refused(3, target.hash(hash), "migrate", "--mode=upgrade", "--from-version=0.1");
        // 利用者の data が無いと証明できなければ、同じ形でも削除を言わない（app の instance の記録・初期管理者でない利用者）
        for (String[] data : new String[][]{
                {"CREATE TABLE ses_broken.sys_backup_quiesce_instance AS SELECT 1 AS instance_id", "DROP TABLE ses_broken.sys_backup_quiesce_instance"},
                {"CREATE TABLE ses_broken.sys_user AS SELECT 'user1' AS username, 'x' AS password, 0 AS password_change_required",
                        "DROP TABLE ses_broken.sys_user"}}) {
            around(MYSQL, data[0], data[1], () -> {
                MigratorProcess.Result unknown = refused(3, target.hash(hash), "migrate", "--mode=fresh");
                assertThat(unknown.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
                assertThat(unknown.output()).doesNotContain("schema を削除し、");
            });
        }

        // 平文を渡した場合も、process の中で作った hash を含む文の失敗で値を出さない
        Target other = target("ses_broken_plain", APPLICATION_CHARSET, PRIVILEGES);
        assertExit(6, process(other.plain(plain)).classPath(extra).run(other.args("migrate", "--mode=fresh")));
    }

    /** 版のある変更の途中（利用者の表はあるが、初回の login の前を示す列がまだ無い）で終わった初回の作成も、作り直しを案内できる。 */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void 早い版で終わった初回の作成も利用者のdataが無いと証明して作り直しを案内する() throws Exception {
        Path extra = extraMigrations("early", Map.of("V2_5__broken.sql", "SELECT * FROM migrator_no_such_table;\n"));
        Target target = target("ses_early", APPLICATION_CHARSET, PRIVILEGES);
        assertExit(6, process(target.hash(hash)).classPath(extra).run(target.args("migrate", "--mode=fresh")));
        assertThat(count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'ses_early' AND table_name = 'sys_user' "
                + "AND column_name = 'password_change_required'")).as("列がまだ無い版").isZero();
        assertThat(count("SELECT COUNT(*) FROM ses_early.sys_user WHERE username = 'admin' AND password = 'admin123'")).isEqualTo(1);

        MigratorProcess.Result again = refused(3, target.hash(hash), "migrate", "--mode=fresh");
        assertThat(again.evidence().path("recovery").path("recreateSchema").asBoolean()).isTrue();
        MigratorProcess.Result verified = refused(7, target, "verify", "--mode=fresh");
        assertThat(verified.evidence().path("recovery").path("recreateSchema").asBoolean()).as("まず確認を実行しても同じ案内").isTrue();
        // 強制終了（失敗の行が残らない）でも同じ
        root(MYSQL, "DELETE FROM ses_early.flyway_schema_history WHERE success = 0");
        assertThat(refused(3, target.hash(hash), "migrate", "--mode=fresh").evidence().path("recovery").path("recreateSchema").asBoolean()).isTrue();
        // 利用者が増えていれば、削除を言わない
        around(MYSQL, "INSERT INTO ses_early.sys_user (username, password, real_name, role, email, status) VALUES ('user1', 'x', 'x', '営業', 'x@example.com', 1)",
                "DELETE FROM ses_early.sys_user WHERE username = 'user1'", () -> {
                    MigratorProcess.Result used = refused(3, target.hash(hash), "migrate", "--mode=fresh");
                    assertThat(used.evidence().path("recovery").path("recreateSchema").asBoolean(true)).isFalse();
                    assertThat(used.output()).doesNotContain("schema を削除し、", "作り直し");
                });
    }

    /** 2つの task を同時に実行しても、片方だけが作成し、もう片方は、動いている作業の schema の削除・復元を案内しない。 */
    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void 二つの初回の作成を同時に実行しても片方だけが作成しもう片方は削除を案内しない() throws Exception {
        Target target = target("ses_concurrent", APPLICATION_CHARSET, PRIVILEGES).hash(hash);
        List<MigratorProcess> processes = List.of(process(target), process(target));
        List<Process> running = new ArrayList<>();
        List<CompletableFuture<String>> outputs = new ArrayList<>();
        for (MigratorProcess process : processes) {
            Process started = process.start(target.args("migrate", "--mode=fresh"));
            running.add(started);
            outputs.add(process.read(started));
        }
        List<MigratorProcess.Result> results = new ArrayList<>();
        for (int index = 0; index < processes.size(); index++) {
            results.add(processes.get(index).await(running.get(index), outputs.get(index)));
        }
        String both = results.get(0).output() + "\n----\n" + results.get(1).output();
        assertThat(results.stream().filter(result -> result.exitCode() == 0)).as(both).hasSize(1);
        MigratorProcess.Result loser = results.stream().filter(result -> result.exitCode() != 0).findFirst().orElseThrow();
        assertThat(loser.exitCode()).as(both).isIn(3, 5, 6);
        assertThat(loser.evidence().path("recovery").path("recreateSchema").asBoolean(true)).as(both).isFalse();
        assertThat(loser.evidence().path("recovery").path("rerunAsIs").asBoolean(true)).as(both).isFalse();
        assertThat(loser.output()).doesNotContain("schema を削除し、", "作り直し");
        assertClean(loser);
        assertThat(comment("ses_concurrent")).isEmpty();
        assertExit(0, run(target, "verify", "--mode=fresh"));
    }

    // ---- 保全の記録の DB（Journal）

    /** 変更の前に、別の接続が履歴表を transaction の中で読んだまま: 止まり続けず、始めていないと確かめて終わる（そのまま実行し直せる）。 */
    @Test
    @Timeout(value = 500, unit = TimeUnit.SECONDS)
    void 始めの印を書けない時は止まり続けず変更を始めずに終わる() throws Exception {
        Target target = target(JOURNAL, "journal_busy", JOURNAL_CHARSET, JOURNAL_PRIVILEGES);
        String app = "--app-server-uuid=" + text("SELECT @@server_uuid");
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
        String app = "--app-server-uuid=" + text("SELECT @@server_uuid");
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

    // ---- 部品

    /** 接続先の環境変数と引数（変えずに写しを作る）。 */
    private record Target(Map<String, String> values, String host, String schema) {

        Target with(String name, String value) {
            Map<String, String> copy = new LinkedHashMap<>(values);
            copy.put(name, value);
            return new Target(copy, host, schema);
        }

        Target schema(String other) {
            return new Target(values, host, other);
        }

        Target hash(String hash) {
            return with(MigratorEnvironment.ADMIN_HASH, hash);
        }

        Target plain(String plain) {
            return with(MigratorEnvironment.ADMIN_PASSWORD, plain);
        }

        /** 接続するつもりの DB の引数を足す。 */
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

    /** 状態を変えて確かめ、失敗しても必ず元へ戻す（順序は乱数なので、他の試験へ残さない）。 */
    private static void around(MySQLContainer<?> server, String apply, String restore, Body body) throws Exception {
        root(server, apply);
        try {
            body.run();
        } finally {
            root(server, restore);
        }
    }

    private Target target(String schema, String charset, String privileges) throws Exception {
        return target(MYSQL, schema, charset, privileges);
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
        MigratorApplicationTest.assertNoSecret(result.output(), dbPassword, appPassword, plain, hash);
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "$2a$", "runbook", ".kiro");
    }

    private static List<JsonNode> failed(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream()
                .filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean()).toList();
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        return failed(result).stream().map(check -> check.path("title").asText()).toList();
    }

    /** 適用の記録の表の comment（作業の印）。 */
    private static String comment(String schema) throws SQLException {
        return text("SELECT table_comment FROM information_schema.tables WHERE table_schema = '" + schema
                + "' AND table_name = 'flyway_schema_history'");
    }

    private static String journalComment() throws SQLException {
        return text(JOURNAL, "SELECT table_comment FROM information_schema.tables WHERE table_schema = 'privacy_journal' "
                + "AND table_name = 'flyway_schema_history_privacy_journal'");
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

    /** 失敗の原因を1回の実行で分かるようにする server の状態: 全ての接続と、名前付き lock・履歴表の lock の持ち主。 */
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
