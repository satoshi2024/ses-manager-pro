package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterAll;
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
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DB を過去の時点に戻した後の命令（{@code restore advance-ids}・{@code restore lost-records}）を、class から別の process で動かし、実 MySQL で
 * 確かめる。2 つの server を、戻した DB（{@link #RESTORED}）と、名前を変えて残した古い instance（{@link #OLD}）に見立てる。どちらも同じ版で作り、
 * 古い instance にだけ、戻す時点より後の登録を足す。server は本番（RDS）と同じ条件（binlog・日本時間・{@code require_secure_transport}・
 * {@code sslMode=VERIFY_IDENTITY}・root でない 14 の権限の移行用の利用者）。
 */
@Tag("mysql")
@Testcontainers
class RestoreCommandsMySqlTest {

    private static final String SCHEMA = "ses_restore";
    private static final String USER = "mig_" + SCHEMA;
    private static final String PRIVILEGES = "CREATE, ALTER, DROP, INDEX, REFERENCES, SELECT, INSERT, UPDATE, DELETE, "
            + "CREATE TEMPORARY TABLES, CREATE ROUTINE, ALTER ROUTINE, EXECUTE, TRIGGER";
    private static final String PII = "氏名を出さない確認用";
    private static final String DB_PASSWORD = MigratorApplicationTest.secret();
    private static final String ADMIN_PASSWORD = MigratorApplicationTest.secret();
    private static final MigratorTestTls TLS = tls();
    private static final List<Process> CHILDREN = Collections.synchronizedList(new ArrayList<>());
    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> RESTORED = server();

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> OLD = server();

    @TempDir
    static Path work;

    private static MigratorTestTls tls() {
        try {
            Path target = Files.createDirectories(Path.of("target")).toAbsolutePath();
            return MigratorTestTls.create(Files.createTempDirectory(target, "ses-migrator-restore-tls-"),
                    DockerClientFactory.instance().dockerHostIpAddress());
        } catch (Exception failure) {
            throw new IllegalStateException("試験の TLS を作れません", failure);
        }
    }

    private static MySQLContainer<?> server() {
        try {
            return new MySQLContainer<>(MySqlTestImages.image())
                    .withDatabaseName("ses_restore_admin")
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

    /** 2 つの server を同じ版で作り、戻す時点までの登録を両方に、戻す時点より後の登録を古い instance にだけ入れる。 */
    @BeforeAll
    static void 戻したDBと古いinstanceを作る() throws Exception {
        for (MySQLContainer<?> server : List.of(RESTORED, OLD)) {
            root(server, "SET GLOBAL time_zone = 'Asia/Tokyo'", "SET GLOBAL require_secure_transport = ON",
                    "CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci",
                    "CREATE USER '" + USER + "'@'%' IDENTIFIED BY '" + DB_PASSWORD + "' REQUIRE SSL",
                    "GRANT " + PRIVILEGES + " ON " + SCHEMA + ".* TO '" + USER + "'@'%'");
        }
        CompletableFuture<MigratorProcess.Result> restored = CompletableFuture.supplyAsync(() -> fresh(RESTORED));
        CompletableFuture<MigratorProcess.Result> old = CompletableFuture.supplyAsync(() -> fresh(OLD));
        for (MigratorProcess.Result created : List.of(restored.get(900, TimeUnit.SECONDS), old.get(900, TimeUnit.SECONDS))) {
            assertThat(created.exitCode()).as(created.output()).isZero();
        }
        for (MySQLContainer<?> server : List.of(RESTORED, OLD)) {
            data(server, new long[]{5001, 5002, 5003, 5005}, 7001, 7002, 7003);
            numbered(server, false);
        }
        // 古い instance にだけある登録（5004 は、戻す時点の直前に始まり、後で確定した登録）
        data(OLD, new long[]{5004, 5006, 5007, 5009}, 7004, 7005, 7006, 7007);
        numbered(OLD, true);
    }

    @AfterAll
    static void 子のprocessを終わらせる() throws Exception {
        for (Process child : List.copyOf(CHILDREN)) {
            if (child.isAlive()) {
                child.destroyForcibly();
            }
            assertThat(child.waitFor(60, TimeUnit.SECONDS)).as("子の process が終わる").isTrue();
        }
    }

    @Test
    @Timeout(value = 900, unit = TimeUnit.SECONDS)
    void IDの続きを古いinstanceより先へ進め何度実行しても同じでappが動く間と型の上限を越える時は何も変えない() throws Exception {
        // 製品の ID の列は全て符号付きの bigint（余裕の既定の根拠。int の列を足す時は、余裕の既定を見直す）
        try (Connection connection = connect(RESTORED)) {
            connection.setCatalog(SCHEMA);
            List<IdCounters.Counter> counters = IdCounters.read(connection);
            assertThat(counters).hasSizeGreaterThan(100).allSatisfy(counter -> {
                assertThat(counter.dataType()).as(counter.table()).isEqualTo("bigint");
                assertThat(counter.unsigned()).as(counter.table()).isFalse();
            });
        }
        long engineerBefore = next(RESTORED, "t_engineer");
        String[] args = {"restore", "advance-ids", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA, "--compare-host=" + host(OLD),
                "--margin=1000"};

        // 引数の誤りは、接続の前に拒む
        assertExit(2, run(RESTORED, "restore", "advance-ids", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA,
                "--compare-host=" + host(RESTORED)));
        assertExit(2, run(RESTORED, "restore", "advance-ids", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA, "--margin=999"));

        // app が動いている間は、何も変えない
        root(RESTORED, "INSERT INTO " + SCHEMA + ".sys_backup_quiesce_instance (instance_id, host_name, db_client_host, db_connection_id, app_commit, "
                + "protocol_version, poll_interval_ms, heartbeat_interval_ms, fence_after_ms, max_hold_checkpoint_ms, max_hold_full_ms, scheduling_enabled, "
                + "status, gate_state, started_at, last_beat_at) VALUES ('00000000-0000-0000-0000-000000restor', 'app', '10.0.0.1', 1, 'test', 1, 1000, 1000, "
                + "30000, 60000, 60000, 0, 'RUNNING', 'OPEN', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))");
        try {
            MigratorProcess.Result running = run(RESTORED, args);
            assertExit(3, running);
            assertThat(failedTitles(running)).containsExactly("app の全ての instance が止まっている");
            assertThat(next(RESTORED, "t_engineer")).as("何も変えていない").isEqualTo(engineerBefore);
        } finally {
            root(RESTORED, "DELETE FROM " + SCHEMA + ".sys_backup_quiesce_instance WHERE instance_id = '00000000-0000-0000-0000-000000restor'");
        }

        // 列の型の上限を越える表が 1 つでもあれば、どの表も変えない
        root(RESTORED, "CREATE TABLE " + SCHEMA + ".zz_restore_small (id TINYINT AUTO_INCREMENT PRIMARY KEY)");
        try {
            MigratorProcess.Result overflow = run(RESTORED, args);
            assertExit(3, overflow);
            assertThat(failedTitles(overflow)).containsExactly("zz_restore_small の進める先が、列の型の上限に収まる");
            assertThat(next(RESTORED, "t_engineer")).as("何も変えていない").isEqualTo(engineerBefore);
        } finally {
            root(RESTORED, "DROP TABLE " + SCHEMA + ".zz_restore_small");
        }

        // 進める: 戻した DB の最大の ID・古い instance の続きの大きい方に、余裕を足す
        long oldEngineerNext = next(OLD, "t_engineer");
        long oldInvoiceNext = next(OLD, "t_invoice");
        assertThat(oldEngineerNext).isGreaterThanOrEqualTo(5010);
        MigratorProcess.Result advanced = run(RESTORED, args);
        assertExit(0, advanced);
        JsonNode schema = advanced.evidence().path("schema");
        assertThat(schema.path("compared").asBoolean()).isTrue();
        assertThat(schema.path("margin").asLong()).isEqualTo(1_000);
        assertThat(schema.path("changes").asInt()).isPositive();
        assertThat(schema.path("tables").asInt()).isGreaterThanOrEqualTo(schema.path("changes").asInt()).isGreaterThan(100);
        assertThat(advanced.evidence().path("server").path("serverUuid").asText()).isEqualTo(text(RESTORED, "SELECT @@server_uuid"));
        assertThat(schema.path("compare").path("serverUuid").asText()).isEqualTo(text(OLD, "SELECT @@server_uuid"));
        assertThat(next(RESTORED, "t_engineer")).isEqualTo(oldEngineerNext + 1_000);
        assertThat(next(RESTORED, "t_invoice")).isEqualTo(oldInvoiceNext + 1_000);
        JsonNode line = MigratorProcess.checks(advanced.output()).stream()
                .filter(check -> check.path("phase").asText().equals("after") && check.path("title").asText().equals("t_engineer")).findFirst().orElseThrow();
        assertThat(line.path("ok").asBoolean()).isTrue();
        assertThat(line.path("observed").asText()).startsWith("前 " + engineerBefore + " → 後 " + (oldEngineerNext + 1_000))
                .contains("戻した DB の最大の ID 5005", "古い instance の続き " + oldEngineerNext);
        assertThat(text(OLD, "SELECT AUTO_INCREMENT FROM information_schema.TABLES WHERE TABLE_SCHEMA = '" + SCHEMA + "' AND TABLE_NAME = 't_engineer'"))
                .as("古い instance は読むだけ").isEqualTo(String.valueOf(oldEngineerNext));

        // 何度実行しても同じ（変えない）
        MigratorProcess.Result again = run(RESTORED, args);
        assertExit(0, again);
        assertThat(again.evidence().path("schema").path("changes").asInt(-1)).isZero();
        assertThat(again.evidence().path("message").asText()).contains("何も変えていません");
        assertThat(next(RESTORED, "t_engineer")).isEqualTo(oldEngineerNext + 1_000);

        // 古い instance と比べない時は、余裕だけで進める（既に先にあるので変えない）
        MigratorProcess.Result alone = run(RESTORED, "restore", "advance-ids", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA,
                "--margin=1000");
        assertExit(0, alone);
        assertThat(alone.evidence().path("schema").path("compared").asBoolean(true)).isFalse();
        assertThat(alone.evidence().path("schema").path("changes").asInt(-1)).isZero();

        // 新しい登録は、進めた先から振られる（失われた ID を二度と振らない）
        root(RESTORED, "INSERT INTO " + SCHEMA + ".t_engineer (full_name, employment_type) VALUES ('" + PII + "', '正社員')");
        assertThat(text(RESTORED, "SELECT MAX(id) FROM " + SCHEMA + ".t_engineer")).isEqualTo(String.valueOf(oldEngineerNext + 1_000));
    }

    @Test
    @Timeout(value = 600, unit = TimeUnit.SECONDS)
    void 古いinstanceにだけある登録をIDと番号だけで一覧にしどちらも変えない() throws Exception {
        assertExit(2, run(RESTORED, "restore", "lost-records", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA));
        String before = text(OLD, "SELECT COUNT(*) FROM " + SCHEMA + ".t_engineer");

        MigratorProcess.Result listed = run(RESTORED, "restore", "lost-records", "--expect-host=" + host(RESTORED), "--expect-schema=" + SCHEMA,
                "--compare-host=" + host(OLD));
        assertExit(0, listed);
        JsonNode lost = listed.evidence().path("schema").path("lostRecords");
        assertThat(lost.path("t_engineer").asInt()).isEqualTo(4);
        assertThat(lost.path("t_invoice").asInt()).isEqualTo(4);
        assertThat(lost.path("t_contract").asInt()).isEqualTo(2);
        assertThat(lost.path("t_quotation").asInt()).isEqualTo(1);
        assertThat(lost.path("t_sales_order").asInt()).isEqualTo(1);
        assertThat(lost.path("t_service_request").asInt()).isEqualTo(1);
        assertThat(lost.path("m_customer").asInt(-1)).isZero();
        assertThat(listed.evidence().path("message").asText()).contains("13 件");
        Map<String, String> observed = new LinkedHashMap<>();
        for (JsonNode check : MigratorProcess.checks(listed.output())) {
            if (check.path("group").asText().equals(RestoreCommands.LOST)) {
                observed.put(check.path("title").asText(), check.path("observed").asText());
            }
        }
        assertThat(observed).containsEntry("要員の ID", "5004、5006〜5007、5009")
                .containsEntry("請求書の ID", "7004〜7007")
                .containsEntry("請求書の番号 2026-12（送付済）", "INV-202612-0004")
                .containsEntry("請求書の番号 2026-12（未送付）", "INV-202612-0005")
                .containsEntry("請求書の番号 2026-12（送付済・取消）", "INV-202612-0006")
                .containsEntry("請求書の番号 2027-01（送付済）", "INV-202701-0001")
                .containsEntry("請求書の番号 2026-12（戻した DB の最後の番号）", "INV-202612-0003（app が次に振るのは、この次の番号）")
                .containsEntry("請求書の番号 2027-01（戻した DB の最後の番号）", "無い（app が次に振るのは INV-202701-0001）")
                // 契約・見積・受注・お問い合わせの番号も同じ形（契約の 0002 は削除した物で、最後の番号に数える）
                .containsEntry("契約の ID", "6003〜6004")
                .containsEntry("契約の番号 2026-12（準備中）", "C-202612-0003")
                .containsEntry("契約の番号 2027-01（準備中）", "C-202701-0001")
                .containsEntry("契約の番号 2026-12（戻した DB の最後の番号）", "C-202612-0002（app が次に振るのは、この次の番号）")
                .containsEntry("契約の番号 2027-01（戻した DB の最後の番号）", "無い（app が次に振るのは C-202701-0001）")
                .containsEntry("見積の番号 2026-12（提出済）", "Q-202612-0031")
                .containsEntry("見積の番号 2026-12（戻した DB の最後の番号）", "Q-202612-0030（app が次に振るのは、この次の番号）")
                .containsEntry("受注の番号 2026-12（受領確認）", "O-202612-0001")
                .containsEntry("受注の番号 2026-12（戻した DB の最後の番号）", "無い（app が次に振るのは O-202612-0001）")
                .containsEntry("お問い合わせの番号 2026-12", "REQ-202612-0002")
                .containsEntry("お問い合わせの番号 2026-12（戻した DB の最後の番号）", "REQ-202612-0001（app が次に振るのは、この次の番号）");
        assertThat(observed.get("契約（外部システムへの公開の ID・契約書の PDF の保存先（contracts/<契約の ID>/）・契約の番号）")).startsWith("2 件（作成 ");
        assertThat(observed.get("要員（保全の対象・外部システムへの公開の ID）")).startsWith("4 件（作成 2026-12-08 10:");
        // 個人情報は読まない。どちらの DB も変えない
        assertThat(listed.output()).doesNotContain(PII);
        assertThat(text(OLD, "SELECT COUNT(*) FROM " + SCHEMA + ".t_engineer")).isEqualTo(before);
    }

    /** 名前の入替えが DNS にまだ反映されていない時（2 つの host 名が同じ server に繋がる）は、比べずに拒む。 */
    @Test
    void 比べる2つの接続が同じserverなら不合格にし別のserverなら合格にする() throws Exception {
        try (Connection restored = connect(RESTORED); Connection same = connect(RESTORED); Connection old = connect(OLD)) {
            for (Connection connection : List.of(restored, same, old)) {
                connection.setCatalog(SCHEMA);
            }
            Map<String, String> values = ServerConditions.read(restored);
            String version = RestoreCommands.latestVersion(restored);
            assertThat(version).isNotBlank();

            MigratorEvidence sameServer = evidence();
            RestoreCommands.compared(same, values, version, SCHEMA, sameServer);
            assertThat(sameServer.failedChecks()).extracting(MigratorEvidence.Check::title).containsExactly("比べる instance が、戻した DB と別の server");

            MigratorEvidence otherServer = evidence();
            RestoreCommands.compared(old, values, version, SCHEMA, otherServer);
            assertThat(otherServer.failedChecks()).isEmpty();

            MigratorEvidence otherVersion = evidence();
            RestoreCommands.compared(old, values, version + ".9", SCHEMA, otherVersion);
            assertThat(otherVersion.failedChecks()).extracting(MigratorEvidence.Check::title).containsExactly("比べる instance の DB の版が、戻した DB と同じ");
        }
    }

    // ---- 部品

    private static MigratorProcess.Result fresh(MySQLContainer<?> server) {
        try {
            return process(server).env(MigratorEnvironment.ADMIN_PASSWORD, ADMIN_PASSWORD)
                    .run("migrate", "--mode=fresh", "--expect-host=" + host(server), "--expect-schema=" + SCHEMA);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
        }
    }

    /** 要員と請求書の行（請求書の ID は 7001 から。7004〜7007 は番号 0004・0005・取り消した 0006・翌月の 0001）。 */
    private static void data(MySQLContainer<?> server, long[] engineers, long... invoices) throws SQLException {
        List<String> statements = new ArrayList<>(List.of("SET SESSION FOREIGN_KEY_CHECKS = 0"));
        for (long id : engineers) {
            statements.add("INSERT INTO " + SCHEMA + ".t_engineer (id, full_name, employment_type, created_at) VALUES (" + id + ", '" + PII
                    + "', '正社員', TIMESTAMP '2026-12-08 10:" + String.format("%02d", id % 60) + ":00')");
        }
        for (long id : invoices) {
            int index = (int) (id - 7000);
            String number = index <= 6 ? "INV-202612-" + String.format("%04d", index) : "INV-202701-0001";
            String status = index == 5 ? "未送付" : "送付済";
            statements.add("INSERT INTO " + SCHEMA + ".t_invoice (id, invoice_no, customer_id, billing_month, subtotal, tax, total, status, deleted_flag, "
                    + "created_at) VALUES (" + id + ", '" + number + "', 1, '" + number.substring(4, 8) + "-" + number.substring(8, 10) + "', 100, 10, 110, '"
                    + status + "', " + (index == 6 ? 1 : 0) + ", TIMESTAMP '2026-12-08 10:30:00')");
        }
        root(server, statements.toArray(String[]::new));
    }

    /**
     * 契約・見積・受注・お問い合わせの行と、お問い合わせの月ごとの採番の表。両方に入れる行（{@code oldOnly} が偽）と、古い instance にだけ入れる行
     * （戻す時点より後に作った物）。件名・本文は個人情報に見立て、一覧に出ないことを確かめる。
     */
    private static void numbered(MySQLContainer<?> server, boolean oldOnly) throws SQLException {
        List<String> statements = new ArrayList<>(List.of("SET SESSION FOREIGN_KEY_CHECKS = 0"));
        String contract = "INSERT INTO " + SCHEMA + ".t_contract (id, contract_no, engineer_id, project_id, customer_id, contract_type, start_date, "
                + "selling_price, cost_price, status, deleted_flag, created_at) VALUES ";
        String quotation = "INSERT INTO " + SCHEMA + ".t_quotation (id, quotation_no, customer_id, title, unit_price, status, deleted_flag, created_at) VALUES ";
        String request = "INSERT INTO " + SCHEMA + ".t_service_request (id, request_no, customer_id, category, priority, channel, subject, description, "
                + "created_at) VALUES ";
        if (!oldOnly) {
            statements.add(contract + "(6001, 'C-202612-0001', 1, 1, 1, '準委任', DATE '2026-12-01', 100, 50, '稼動中', 0, TIMESTAMP '2026-12-08 09:40:00'), "
                    + "(6002, 'C-202612-0002', 1, 1, 1, '準委任', DATE '2026-12-01', 100, 50, '準備中', 1, TIMESTAMP '2026-12-08 09:41:00')");
            statements.add(quotation + "(6101, 'Q-202612-0030', 1, '" + PII + "', 100, '提出済', 0, TIMESTAMP '2026-12-08 09:42:00')");
            statements.add(request + "(6301, 'REQ-202612-0001', 1, 'OTHER', 'P3', 'PORTAL', '" + PII + "', '" + PII + "', TIMESTAMP '2026-12-08 09:43:00')");
            statements.add("INSERT INTO " + SCHEMA + "." + LostRecords.REQUEST_COUNTER + " (tenant_id, request_month, last_number) VALUES ('default', '202612', 1)");
        } else {
            statements.add(contract + "(6003, 'C-202612-0003', 1, 1, 1, '準委任', DATE '2026-12-01', 100, 50, '準備中', 0, TIMESTAMP '2026-12-08 10:40:00'), "
                    + "(6004, 'C-202701-0001', 1, 1, 1, '準委任', DATE '2027-01-01', 100, 50, '準備中', 0, TIMESTAMP '2026-12-08 10:41:00')");
            statements.add(quotation + "(6102, 'Q-202612-0031', 1, '" + PII + "', 100, '提出済', 0, TIMESTAMP '2026-12-08 10:42:00')");
            statements.add("INSERT INTO " + SCHEMA + ".t_sales_order (id, order_no, customer_id, order_date, status, created_at) VALUES "
                    + "(6201, 'O-202612-0001', 1, DATE '2026-12-08', '受領確認', TIMESTAMP '2026-12-08 10:43:00')");
            statements.add(request + "(6302, 'REQ-202612-0002', 1, 'OTHER', 'P3', 'PORTAL', '" + PII + "', '" + PII + "', TIMESTAMP '2026-12-08 10:44:00')");
            statements.add("UPDATE " + SCHEMA + "." + LostRecords.REQUEST_COUNTER + " SET last_number = 2 WHERE tenant_id = 'default' AND request_month = '202612'");
        }
        root(server, statements.toArray(String[]::new));
    }

    private static String host(MySQLContainer<?> server) {
        return server.getHost() + ":" + server.getFirstMappedPort();
    }

    private static MigratorProcess process(MySQLContainer<?> server) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put(MigratorEnvironment.URL, "jdbc:mysql://" + host(server) + "/" + SCHEMA + "?sslMode=VERIFY_IDENTITY" + TLS.trustParameters()
                + "&serverTimezone=Asia/Tokyo");
        values.put(MigratorEnvironment.USER, USER);
        values.put(MigratorEnvironment.PASSWORD, DB_PASSWORD);
        return new MigratorProcess(work.resolve("run-" + SEQUENCE.incrementAndGet())).env(values).timeoutSeconds(600).onStart(CHILDREN::add);
    }

    private static MigratorProcess.Result run(MySQLContainer<?> server, String... args) throws Exception {
        return process(server).run(args);
    }

    private static void assertExit(int expected, MigratorProcess.Result result) {
        assertThat(result.exitCode()).as(result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
        MigratorApplicationTest.assertNoSecret(result.output(), DB_PASSWORD, ADMIN_PASSWORD);
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ");
    }

    private static List<String> failedTitles(MigratorProcess.Result result) {
        return MigratorProcess.checks(result.output()).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean())
                .map(check -> check.path("title").asText()).toList();
    }

    private static MigratorEvidence evidence() {
        return new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(false, null, null, null), null, ignored -> {
        });
    }

    /** 表の今の続き（統計の cache を使わない）。 */
    private static long next(MySQLContainer<?> server, String table) throws SQLException {
        try (Connection connection = connect(server); Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION information_schema_stats_expiry = 0");
            try (ResultSet result = statement.executeQuery("SELECT AUTO_INCREMENT FROM information_schema.TABLES WHERE TABLE_SCHEMA = '" + SCHEMA
                    + "' AND TABLE_NAME = '" + table + "'")) {
                assertThat(result.next()).as(table).isTrue();
                return result.getLong(1);
            }
        }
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
        try (Connection connection = connect(server); Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION information_schema_stats_expiry = 0");
            try (ResultSet result = statement.executeQuery(sql)) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }
}
