package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import com.ses.migrator.MigrationRun.History;
import com.ses.migrator.MigrationRun.Outcome;
import com.ses.migrator.MigrationRun.Recovery;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 失敗の後に企業の IT へ何と言うか。実際の Flyway を H2 で動かし、変更を始めた後・始める前・lock・停止の信号・記録の接続の喪失のそれぞれで、
 * 「変わっていない」「そのまま再実行してよい」を、証明できる時だけ言うことを確かめる（実 MySQL での接続の KILL は MigratorMySqlTest）。
 */
class MigrationGateTest {

    private static final History NONE = new History(true, false, 0, 0, 0, null);
    private static final History EMPTY_TABLE = new History(true, true, 0, 0, 0, null);
    private static final History CURRENT = new History(true, true, 202, 3, 0, "203");
    private static final History NEXT = new History(true, true, 203, 3, 0, "204");

    @TempDir
    Path work;

    // ---- 記録を書く接続が切れた（変更は確定しているのに、成功の行も失敗の行も残らない）

    @Test
    void 変更を始めた後に記録が増えないまま失敗したら変わったものとして扱い再実行させない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        History before = database.history();
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorEvidence evidence = evidence();
        MigrationGate gate = gate(new MigratorShutdown(), new ArrayList<>());
        // 変更の直後（Flyway が適用の記録を書く前）の失敗。実際には、記録を書く接続が server に切られた時に同じ形になる
        Callback connectionLost = callback("Zzz", Event.AFTER_EACH_MIGRATE, () -> {
            throw new FlywayException("connection lost");
        });

        MigratorException failure = run(database, before, evidence, gate, connectionLost);

        assertThat(failure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(database.history()).as("記録は増えていない").isEqualTo(before);
        JsonNode recovery = recovery(evidence, failure);
        assertThat(recovery.path("changedByThisRun").isNull()).as("変わっていないとは言わない").isTrue();
        assertThat(recovery.path("rerunAsIs").asBoolean(true)).as("同じ命令を実行し直させない").isFalse();
        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
        assertThat(recovery.path("next").asText()).contains("snapshot").contains("再実行せず").doesNotContain("変えていません", "削除");
        assertThat(recovery.path("startedMigrations").asInt()).isEqualTo(1);
    }

    @Test
    void 変更を始める前の失敗だけが変わっていないと言える() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        History before = database.history();
        MigratorEvidence evidence = evidence();
        Callback early = callback("Aaa", Event.BEFORE_MIGRATE, () -> {
            throw new FlywayException("placeholder");
        });

        MigratorException failure = run(database, before, evidence, gate(new MigratorShutdown(), new ArrayList<>()), early);

        JsonNode recovery = recovery(evidence, failure);
        assertThat(recovery.path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery.path("changedByThisRun").isNull()).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean()).isTrue();
    }

    @Test
    void 判断はどこで失敗したかと記録で決まり証明できない時は最も安全な側に倒す() {
        // 変更を始めた後: 記録が同じでも、変わっていないとは言わない
        for (DatabaseKind kind : DatabaseKind.values()) {
            for (History after : List.of(CURRENT, NEXT, History.UNKNOWN)) {
                Recovery upgrade = Recovery.decide(kind, MigrationMode.UPGRADE, CURRENT, after, Outcome.STARTED);
                assertThat(upgrade.changed()).isEqualTo(after == NEXT ? Boolean.TRUE : null);
                assertThat(upgrade.rerunAsIs()).isFalse();
                assertThat(upgrade.recreateSchema()).isFalse();
                assertThat(upgrade.next()).contains("snapshot").doesNotContain("変えていません", "削除");
            }
            for (History after : List.of(EMPTY_TABLE, NEXT, History.UNKNOWN)) {
                Recovery fresh = Recovery.decide(kind, MigrationMode.FRESH, NONE, after, Outcome.STARTED);
                assertThat(fresh.recreateSchema()).as("この実行の初めに空だったと確かめた").isTrue();
                assertThat(fresh.rerunAsIs()).isFalse();
                assertThat(fresh.changed()).isNotEqualTo(Boolean.FALSE);
            }
            // 変更を始めていない
            Recovery same = Recovery.decide(kind, MigrationMode.UPGRADE, CURRENT, CURRENT, Outcome.NOT_STARTED);
            assertThat(same.changed()).isFalse();
            assertThat(same.rerunAsIs()).isTrue();
            Recovery leftover = Recovery.decide(kind, MigrationMode.FRESH, NONE, EMPTY_TABLE, Outcome.NOT_STARTED);
            assertThat(leftover.recreateSchema()).as("空の記録の表だけが残った").isTrue();
            assertThat(leftover.rerunAsIs()).isFalse();
            // 始めていないが読み直せない・他の作業が変えた
            Recovery unknown = Recovery.decide(kind, MigrationMode.FRESH, NONE, History.UNKNOWN, Outcome.NOT_STARTED);
            assertThat(unknown.changed()).isNull();
            assertThat(unknown.recreateSchema()).isFalse();
            assertThat(unknown.rerunAsIs()).isFalse();
            for (MigrationMode mode : MigrationMode.values()) {
                for (Outcome outcome : List.of(Outcome.LOCK_BUSY, Outcome.REFUSED, Outcome.NOT_STARTED)) {
                    Recovery others = Recovery.decide(kind, mode, CURRENT, NEXT, outcome);
                    assertThat(others.changed()).isFalse();
                    assertThat(others.recreateSchema()).as("他の作業の schema の削除を勧めない").isFalse();
                    assertThat(others.rerunAsIs()).isFalse();
                    assertThat(others.next()).contains("他の作業").contains("schema を削除せず");
                }
            }
        }
        assertThat(Recovery.decide(DatabaseKind.JOURNAL, MigrationMode.UPGRADE, CURRENT, NEXT, Outcome.STARTED).next())
                .as("保全の記録は、戻すと snapshot の後の記録を失う").contains("保全の記録が増えていないこと").contains("増えていれば戻さずに")
                .contains("app の全ての task が止まっていたこと");
    }

    // ---- lock を取った後の読み直し

    @Test
    void lockを取った後の読み直しが合わなければ1件も始めない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        MigratorEvidence evidence = evidence();
        List<String> order = new ArrayList<>();
        MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> {
            order.add("recheck");
            throw new MigratorException(MigratorExit.TARGET_MISMATCH, "検査の後に変わった");
        }, connection -> order.add("begin"), connection -> order.add("end"));

        MigratorException failure = run(database, NONE, evidence, gate);

        assertThat(failure).as("止める").isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(order).as("読み直しが合わなければ、印も書かない").containsExactly("recheck");
        assertThat(gate.begun()).isFalse();
        assertThat(database.history().versioned()).isZero();
        assertThat(recovery(evidence, failure).path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery(evidence, failure).path("recreateSchema").asBoolean(true)).isFalse();
    }

    @Test
    void 読み直しと印は変更の前に適用の終わりの印は全ての変更の後に行う() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        List<String> order = new ArrayList<>();
        MigrationGate gate = gate(new MigratorShutdown(), order);
        Callback each = callback("Zzz", Event.AFTER_EACH_MIGRATE, () -> order.add("migrated"));

        assertThat(run(database, NONE, evidence(), gate, each)).as("成功").isNull();

        assertThat(order).containsExactly("recheck", "begin", "migrated", "migrated", "end");
        assertThat(gate.started()).isEqualTo(2);
    }

    @Test
    void callbackの名前の順はhashの検査とlockの後で補償のDDLの前になり終わりの印はlockを返す前になる() {
        MigrationGate gate = gate(new MigratorShutdown(), new ArrayList<>());
        assertThat(gate.getCallbackName()).isGreaterThan("BackupDdlFreezeLock").isLessThan("LegacyDatabaseFlywayCallback");
        assertThat(gate.applied().getCallbackName()).isLessThan("BackupDdlFreezeLock");
        assertThat(gate.supports(Event.BEFORE_MIGRATE, null)).isTrue();
        assertThat(gate.supports(Event.BEFORE_EACH_MIGRATE, null)).isTrue();
        assertThat(gate.supports(Event.AFTER_MIGRATE, null)).isFalse();
        assertThat(gate.applied().supports(Event.AFTER_MIGRATE, null)).isTrue();
        assertThat(gate.applied().supports(Event.AFTER_MIGRATE_ERROR, null)).isFalse();
    }

    @Test
    void 検査の時と同じ状態の時だけ始める() {
        SchemaFacts empty = facts(1, true, null);
        SchemaFacts marked = facts(1, true, MigrationMark.begin(MigrationMode.UPGRADE, "203", ""));
        assertThat(GateSteps.unchanged(MigrationMode.FRESH, NONE, EMPTY_TABLE, empty)).as("Flyway が作った空の表だけ").isTrue();
        assertThat(GateSteps.unchanged(MigrationMode.FRESH, NONE, EMPTY_TABLE, facts(2, true, null))).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.FRESH, NONE, NEXT, empty)).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.FRESH, NONE, EMPTY_TABLE, marked)).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, CURRENT, CURRENT, facts(200, true, null))).isTrue();
        assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, CURRENT, NEXT, facts(200, true, null))).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, CURRENT, CURRENT, marked)).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, CURRENT, History.UNKNOWN, facts(200, true, null))).isFalse();
        assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, CURRENT, new History(true, true, 202, 3, 1, "203"), facts(200, true, null)))
                .as("失敗の行が増えた").isFalse();
    }

    // ---- 停止の信号

    @Test
    void 停止の信号を受けたら次の変更を始めずに止め失敗の行を残さない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorShutdown shutdown = new MigratorShutdown();
        MigratorEvidence evidence = evidence();
        evidence.mode("fresh");
        CompletableFuture<Integer> signal = new CompletableFuture<>();
        Callback stop = callback("Zzz", Event.AFTER_EACH_MIGRATE, () -> {
            CompletableFuture.supplyAsync(shutdown::awaitFinish).thenAccept(signal::complete);
            while (!shutdown.stopping()) {
                Thread.onSpinWait();
            }
        });
        MigrationGate gate = gate(shutdown, new ArrayList<>());

        MigratorException failure = run(database, NONE, evidence, gate, stop);

        assertThat(failure).as("止める").isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(failure.getMessage()).contains("停止の信号を受けたため、次の変更を始めずに止めました");
        assertThat(gate.started()).isEqualTo(1);
        assertThat(database.history().versioned()).as("2 つ目は始めていない").isEqualTo(1);
        assertThat(database.history().failed()).as("失敗の行も書かない").isZero();
        JsonNode recovery = recovery(evidence, failure);
        assertThat(recovery.path("changedByThisRun").asBoolean()).isTrue();
        assertThat(recovery.path("recreateSchema").asBoolean()).isTrue();
        assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
        shutdown.finish(failure.exit().code());
        assertThat(signal.get(10, TimeUnit.SECONDS)).isEqualTo(6);
    }

    // ---- lock の判定

    @Test
    void 変更のSQLにlockの名前があっても何も変えていないとは言わない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        Files.writeString(database.location.resolve("V2__bad.sql"), "INSERT INTO no_such_table (x) VALUES ('"
                + ProductionBackupDdlFreezeFlywayCallback.BUSY_PREFIX + "');");
        MigratorEvidence evidence = evidence();

        MigratorException failure = run(database, NONE, evidence, gate(new MigratorShutdown(), new ArrayList<>()));

        assertThat(failure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(recovery(evidence, failure).path("failedScript").asText()).isEqualTo("V2__bad.sql");
        assertThat(recovery(evidence, failure).path("changedByThisRun").asBoolean()).isTrue();
        try {
            database.flyway().migrate();
        } catch (FlywayException expected) {
            assertThat(MigrationRun.lockBusy(expected)).isFalse();
        }
    }

    @Test
    void lockを他の作業が持っている時と確かめられない時を分ける() throws Exception {
        for (String prefix : List.of(ProductionBackupDdlFreezeFlywayCallback.BUSY_PREFIX, ProductionBackupDdlFreezeFlywayCallback.FAILURE_PREFIX)) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            Callback freeze = callback("BackupDdlFreezeLock", Event.BEFORE_MIGRATE, () -> {
                throw new FlywayException(prefix + ": x");
            });

            MigratorException failure = run(database, NONE, evidence, gate(new MigratorShutdown(), new ArrayList<>()), freeze);

            boolean busy = prefix.equals(ProductionBackupDdlFreezeFlywayCallback.BUSY_PREFIX);
            assertThat(failure.exit()).isEqualTo(busy ? MigratorExit.LOCKED : MigratorExit.CONNECTION_FAILED);
            assertThat(failure.getMessage()).as("lock を確かめられないのは、別の作業が動いていることではない")
                    .contains(busy ? "作業が動いている" : "lock を確かめられない");
            assertThat(recovery(evidence, failure).path("changedByThisRun").asBoolean(true)).isFalse();
        }
    }

    // ---- 終了の hook

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void 枠の外の失敗でも終了を知らせて最後の行を出し待ち続けない() {
        for (Throwable outside : List.of(new NoClassDefFoundError("x"), new IllegalStateException("password=secret-value"))) {
            MigratorShutdown shutdown = new MigratorShutdown();
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            int code = MigratorMain.run(shutdown, new MigratorConsole(raw, new SecretRedactor()), () -> {
                if (outside instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) outside;
            });

            assertThat(code).isEqualTo(6);
            assertThat(shutdown.awaitFinish()).as("終了の hook が待ち続けない").isEqualTo(6);
            JsonNode evidence = new MigratorProcess.Result(code, raw.toString(StandardCharsets.UTF_8)).evidence();
            assertThat(evidence.path("exitCode").asInt()).isEqualTo(6);
            assertThat(evidence.path("recovery").path("rerunAsIs").asBoolean(true)).isFalse();
            assertThat(raw.toString(StandardCharsets.UTF_8)).doesNotContain("secret-value");
        }
        MigratorShutdown normal = new MigratorShutdown();
        assertThat(MigratorMain.run(normal, new MigratorConsole(new ByteArrayOutputStream(), new SecretRedactor()), () -> 3)).isEqualTo(3);
        assertThat(normal.awaitFinish()).isEqualTo(3);
    }

    @Test
    void app用の利用者の確認は変更を始める前に行う() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/ses/migrator/MigrateCommand.java"));
        int applicationUser = source.indexOf("DatabaseChecks.applicationUser(app, target, evidence)");
        assertThat(applicationUser).as("変更の前に確かめる").isPositive()
                .isLessThan(source.indexOf("DatabaseChecks.requirePassed(")).isLessThan(source.indexOf(".beginChanges()"));
    }

    // ---- 部品

    /** H2 の DB（schema の名前を database の名前と同じにし、migrator の照会をそのまま動かす）。 */
    private final class Database {

        private final String name = "migr_" + UUID.randomUUID().toString().replace("-", "");
        private final String url = "jdbc:h2:mem:" + name + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;"
                + "DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS " + name + "\\;SET SCHEMA " + name;
        private final Path location;

        private Database(Path location) {
            this.location = location;
        }

        Flyway flyway(Callback... callbacks) {
            return Flyway.configure().dataSource(url, "sa", "").locations("filesystem:" + location).createSchemas(false)
                    .callbacks(callbacks).load();
        }

        void migrate() {
            flyway().migrate();
        }

        JdbcTarget target() {
            return new JdbcTarget(url, "h2", name, null);
        }

        History history() throws MigratorException, SQLException {
            try (Connection connection = MigratorConnections.openReadOnly(target(), "sa", "")) {
                return History.read(connection, "flyway_schema_history");
            }
        }
    }

    private Database database(String script, String sql) throws IOException {
        Path location = Files.createDirectories(work.resolve("location-" + UUID.randomUUID()));
        Files.writeString(location.resolve(script), sql + ";");
        return new Database(location);
    }

    private static MigrationGate gate(MigratorShutdown shutdown, List<String> order) {
        return new MigrationGate(shutdown, connection -> order.add("recheck"), connection -> order.add("begin"),
                connection -> order.add("end"));
    }

    /** 実行し、失敗なら例外を返す（成功は {@code null}）。 */
    private static MigratorException run(Database database, History before, MigratorEvidence evidence, MigrationGate gate,
                                         Callback... extra) {
        List<Callback> callbacks = new ArrayList<>(List.of(extra));
        callbacks.add(gate);
        callbacks.add(gate.applied());
        MigrationMode mode = before.versioned() > 0 ? MigrationMode.UPGRADE : MigrationMode.FRESH;
        try {
            new MigrationRun(database.target(), "sa", "", DatabaseKind.APPLICATION, mode, evidence)
                    .migrate(database.flyway(callbacks.toArray(Callback[]::new)), before, gate);
            return null;
        } catch (MigratorException failure) {
            return failure;
        }
    }

    private static Callback callback(String name, Event event, Runnable body) {
        return new Callback() {
            @Override
            public boolean supports(Event candidate, Context context) {
                return candidate == event;
            }

            @Override
            public boolean canHandleInTransaction(Event candidate, Context context) {
                return true;
            }

            @Override
            public void handle(Event candidate, Context context) {
                body.run();
            }

            @Override
            public String getCallbackName() {
                return name;
            }
        };
    }

    private static MigratorEvidence evidence() {
        return new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, "1", "c", null), null, line -> {
        });
    }

    private static JsonNode recovery(MigratorEvidence evidence, MigratorException failure) {
        assertThat(failure).as("失敗すること").isNotNull();
        return new MigratorProcess.Result(0, evidence.line(failure.exit(), failure.getMessage())).evidence().path("recovery");
    }

    private static SchemaFacts facts(long tables, boolean history, MigrationMark mark) {
        return new SchemaFacts(new SchemaFacts.Objects(tables, 0, 0L, 0L), history, 0, 0, null, mark, true);
    }
}
