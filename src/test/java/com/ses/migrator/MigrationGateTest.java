package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import com.ses.migrator.MigrationRun.After;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 失敗の後に企業の IT へ何と言うか。実際の Flyway を H2 で動かし、変更を始めた後・始める前・lock・停止の信号・記録の接続の喪失・印の書込みの
 * 失敗のそれぞれで、「変わっていない」「作り直す」「そのまま再実行してよい」を、証明できる時だけ言うことを確かめる（実 MySQL での接続の KILL・
 * 表の lock の待ちは MigratorMySqlTest）。
 */
class MigrationGateTest {

    private static final History NONE = new History(true, false, 0, 0, 0, null);
    private static final History EMPTY_TABLE = new History(true, true, 0, 0, 0, null);
    private static final History CURRENT = new History(true, true, 202, 3, 0, "203");
    private static final History NEXT = new History(true, true, 203, 3, 0, "204");
    private static final long OWN = 11L;

    @TempDir
    Path work;

    // ---- 変更の接続が切れた（変更は確定しているのに、成功の行も失敗の行も残らない）

    @Test
    void 変更を始めた後に記録が増えないまま失敗したら変わったものとして扱い再実行させない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        History before = database.history();
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorEvidence evidence = evidence();
        MigrationGate gate = gate(new MigratorShutdown(), new ArrayList<>());
        // 変更の直後（Flyway が適用の記録を書く前）の失敗。実際には、変更の接続が切れた時に同じ形になる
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
        assertThat(recovery.path("changedByThisRun").isNull()).isFalse();
        assertThat(recovery.path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean()).isTrue();
    }

    /** memory 不足等の Error でも、始めたかどうか・lock・印を見てから案内を決める（形だけを見て「作り直す」と言わない）。 */
    @Test
    void Errorも同じ判断を通し始めていない時や他の作業が動いている時は削除を案内しない() throws Exception {
        for (boolean quiet : new boolean[]{true, false}) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            Callback early = callback("Aaa", Event.BEFORE_MIGRATE, () -> {
                throw new NoClassDefFoundError("x");
            });

            MigratorException failure = run(database, NONE, evidence, gate(new MigratorShutdown(), new ArrayList<>()), quiet, early);

            assertThat(failure).as("Error も終了 code と証拠になる").isNotNull();
            JsonNode recovery = recovery(evidence, failure);
            assertThat(recovery.path("recreateSchema").asBoolean()).as("空の適用の記録の表だけが残り、誰も動いていない時だけ").isEqualTo(quiet);
            assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
        }
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorEvidence evidence = evidence();
        MigratorException started = run(database, new History(true, true, 1, 0, 0, "1"), evidence, gate(new MigratorShutdown(), new ArrayList<>()),
                callback("Zzz", Event.AFTER_EACH_MIGRATE, () -> {
                    throw new NoClassDefFoundError("x");
                }));
        assertThat(started).isNotNull();
        assertThat(recovery(evidence, started).path("changedByThisRun").isNull()).isTrue();
        assertThat(recovery(evidence, started).path("next").asText()).contains("snapshot");
    }

    @Test
    void 判断はどこで失敗したかと記録で決まり証明できない時は最も安全な側に倒す() {
        // 変更を始めた後: 記録が同じでも、変わっていないとは言わない
        for (DatabaseKind kind : DatabaseKind.values()) {
            for (History after : List.of(CURRENT, NEXT, History.UNKNOWN)) {
                Recovery upgrade = decide(kind, MigrationMode.UPGRADE, CURRENT, new After(after, full(null), true), Outcome.STARTED);
                assertThat(upgrade.changed()).isEqualTo(after == NEXT ? Boolean.TRUE : null);
                assertThat(upgrade.rerunAsIs()).isFalse();
                assertThat(upgrade.recreateSchema()).isFalse();
                assertThat(upgrade.next()).contains("snapshot").doesNotContain("変えていません", "削除");
            }
            for (After after : List.of(new After(EMPTY_TABLE, empty(), true), new After(NEXT, full(null), true), After.UNKNOWN)) {
                Recovery fresh = decide(kind, MigrationMode.FRESH, NONE, after, Outcome.STARTED);
                assertThat(fresh.recreateSchema()).as("この実行の初めに空だったと確かめて始めた").isTrue();
                assertThat(fresh.rerunAsIs()).isFalse();
                assertThat(fresh.changed()).isNotEqualTo(Boolean.FALSE);
            }
            // 全て適用した後（印だけが書けない）: 戻さず・削除せず・再実行せず、確認で続ける
            for (MigrationMode mode : MigrationMode.values()) {
                Recovery applied = decide(kind, mode, CURRENT, new After(NEXT, full(null), true), Outcome.ALL_APPLIED);
                assertThat(applied.changed()).isTrue();
                assertThat(applied.recreateSchema()).isFalse();
                assertThat(applied.rerunAsIs()).isFalse();
                assertThat(applied.next()).contains("全て適用済み").contains("snapshot から戻さず").contains("削除せず")
                        .contains(MigrationRun.verify(kind, mode)).doesNotContain("確かめられません");
            }
            // 変更を始めていない
            Recovery same = decide(kind, MigrationMode.UPGRADE, CURRENT, new After(CURRENT, full(null), true), Outcome.NOT_STARTED);
            assertThat(same.changed()).isFalse();
            assertThat(same.rerunAsIs()).isTrue();
            Recovery nothing = decide(kind, MigrationMode.FRESH, NONE, new After(NONE, facts(0, false, 0, 0, null), true), Outcome.NOT_STARTED);
            assertThat(nothing.rerunAsIs()).isTrue();
        }
        assertThat(decide(DatabaseKind.JOURNAL, MigrationMode.UPGRADE, CURRENT, new After(NEXT, full(null), true), Outcome.STARTED).next())
                .as("保全の記録は、戻すと snapshot の後の記録を失う").contains("保全の記録が増えていないこと").contains("増えている・確かめられない（空）時は戻さずに")
                .contains("app の全ての task が止まっていたこと");
    }

    /** 始めていない初回の作成で「schema を削除」と言うのは、空の適用の記録の表だけが残り、印が無く、誰も lock を持たないと読み直せた時だけ。 */
    @Test
    void 始めていない初回の作成の作り直しは読み直して証明できた時だけ案内する() {
        Recovery leftover = decide(DatabaseKind.APPLICATION, MigrationMode.FRESH, NONE, new After(EMPTY_TABLE, empty(), true), Outcome.NOT_STARTED);
        assertThat(leftover.recreateSchema()).as("空の記録の表だけが残った").isTrue();
        assertThat(leftover.rerunAsIs()).isFalse();
        MigrationMark running = MigrationMark.begin(MigrationMode.FRESH, null, "204", "");
        for (After after : List.of(
                new After(EMPTY_TABLE, empty(), false),
                new After(EMPTY_TABLE, facts(1, true, 0, 0, running), true),
                new After(EMPTY_TABLE, facts(5, true, 0, 0, null), true),
                new After(NEXT, facts(250, true, 203, 0, running), true),
                new After(EMPTY_TABLE, facts(1, true, 0, 1, null), true))) {
            Recovery others = decide(DatabaseKind.APPLICATION, MigrationMode.FRESH, NONE, after, Outcome.NOT_STARTED);
            assertThat(others.recreateSchema()).as(after.toString()).isFalse();
            assertThat(others.rerunAsIs()).isFalse();
            assertThat(others.next()).contains("他の作業").contains("schema を削除せず");
        }
        // 読み直せない
        Recovery unknown = decide(DatabaseKind.APPLICATION, MigrationMode.FRESH, NONE, After.UNKNOWN, Outcome.NOT_STARTED);
        assertThat(unknown.changed()).isNull();
        assertThat(unknown.recreateSchema()).isFalse();
        assertThat(unknown.rerunAsIs()).isFalse();
        assertThat(unknown.next()).contains("削除せずに").contains("verify");
        // 他の作業が lock を持つ・変えた
        for (MigrationMode mode : MigrationMode.values()) {
            for (Outcome outcome : List.of(Outcome.LOCK_BUSY, Outcome.REFUSED)) {
                Recovery others = decide(DatabaseKind.APPLICATION, mode, NONE, new After(EMPTY_TABLE, empty(), true), outcome);
                assertThat(others.changed()).isFalse();
                assertThat(others.recreateSchema()).as("他の作業の schema の削除を勧めない").isFalse();
                assertThat(others.rerunAsIs()).isFalse();
            }
        }
        // 確認だけが合格していない DB（適用の終わりの印）からの更新: 印が検査の時のままなら、変わっていない
        MigrationMark applied = MigrationMark.begin(MigrationMode.UPGRADE, "202", "203", "").applied();
        assertThat(Recovery.decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, MigrationMode.UPGRADE, CURRENT, applied,
                new After(CURRENT, full(applied), true), Outcome.NOT_STARTED).rerunAsIs()).isTrue();
        assertThat(Recovery.decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, MigrationMode.UPGRADE, CURRENT, applied,
                new After(CURRENT, full(null), true), Outcome.NOT_STARTED).rerunAsIs()).as("印が変わった").isFalse();
    }

    /**
     * 初回の確認が合格していない DB の更新: 確認の案内は初回の範囲。途中の失敗は snapshot から戻す（その DB は長く置かれ得て、data が無いという証明は
     * 表の全てを見ない。更新の前の snapshot は必ずある）。
     */
    @Test
    void 初回の確認が合格していないDBの更新は確認の範囲を初回のまま案内する() {
        MigrationMark applied = MigrationMark.begin(MigrationMode.FRESH, null, "203", "").applied();
        Recovery failed = Recovery.decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, MigrationMode.FRESH, CURRENT, applied,
                new After(NEXT, full(null), true), Outcome.STARTED);
        assertThat(failed.recreateSchema()).as("削除を案内しない").isFalse();
        assertThat(failed.next()).contains("作業の前に取った snapshot").doesNotContain("削除");
        assertThat(Recovery.decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, MigrationMode.FRESH, CURRENT, applied,
                new After(NEXT, full(null), true), Outcome.ALL_APPLIED).next()).contains("verify --mode=fresh");
        assertThat(Recovery.decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, MigrationMode.FRESH, CURRENT, applied,
                new After(CURRENT, full(applied), true), Outcome.NOT_STARTED).rerunAsIs()).as("始めていなければ、そのまま実行し直せる").isTrue();
    }

    /** 更新の残り（繰返しの変更と確認）だけが終わっていない時は、実行の証拠も、後の確認と同じ「続き」を案内する。 */
    @Test
    void 残りだけが終わっていない更新の失敗は確認と同じ続きを案内する() {
        MigrationMark mark = MigrationMark.begin(MigrationMode.UPGRADE, "202", "203", "");
        MigrationPlan same = new MigrationPlan("203", "203", List.of(), List.of("R__x.sql"), List.of());
        Recovery recovery = decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, CURRENT, new After(NEXT, full(mark), same, true), Outcome.STARTED);
        assertThat(recovery.next()).isEqualTo(SchemaSituation.continuation(mark)).contains("--mode=upgrade --from-version=203");
        assertThat(recovery.rerunAsIs()).isFalse();
        // lock を他の作業が持っている: 続けさせず、まず状態を確かめさせる
        Recovery busy = decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, CURRENT, new After(NEXT, full(mark), same, false), Outcome.STARTED);
        assertThat(busy.next()).contains("まず verify --mode=upgrade").doesNotContain("--from-version=");
        assertThat(busy.rerunAsIs()).isFalse();
        for (After after : List.of(new After(NEXT, full(mark), null, true), new After(NEXT, full(null), same, true),
                new After(NEXT, full(MigrationMark.begin(MigrationMode.UPGRADE, "202", "204", "")), same, true))) {
            assertThat(decide(DatabaseKind.APPLICATION, MigrationMode.UPGRADE, CURRENT, after, Outcome.STARTED).next()).contains("snapshot から DB を戻し");
        }
    }

    /** 空の記録の表だけが残ったように見えても、少し待って読み直し、別の task が始めていれば削除を案内しない。 */
    @Test
    void 作り直しを案内する前に待って読み直し別のtaskが始めていれば案内しない() throws Exception {
        for (boolean started : new boolean[]{true, false}) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            List<String> order = new ArrayList<>();
            MigrationRun.Probe probe = new MigrationRun.Probe() {
                @Override
                public After read(Long holder) throws MigratorException, SQLException {
                    order.add("read");
                    return database.after(!started || order.size() == 1);
                }

                @Override
                public void settle() {
                    order.add("settle");
                }
            };
            Callback early = callback("Aaa", Event.BEFORE_MIGRATE, () -> {
                throw new FlywayException("placeholder");
            });

            MigratorException failure = run(database, NONE, evidence, gate(new MigratorShutdown(), new ArrayList<>()), probe, early);

            assertThat(order).containsExactly("read", "settle", "read");
            assertThat(recovery(evidence, failure).path("recreateSchema").asBoolean()).isEqualTo(!started);
        }
    }

    /** lock を取った後に、その持ち主を読めない時: 空いていない lock を「他の作業」とも「自分」とも言わない。 */
    @Test
    void lockの持ち主を読めない時は他の作業が終わるのを待てとも作り直せとも言わない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        MigratorEvidence evidence = evidence();
        MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> {
            throw new SQLException("x", "08S01");
        }, connection -> { }, connection -> { }, connection -> { });

        MigratorException failure = run(database, NONE, evidence, gate, false);

        assertThat(failure.exit()).isEqualTo(MigratorExit.CONNECTION_FAILED);
        JsonNode recovery = recovery(evidence, failure);
        assertThat(recovery.path("changedByThisRun").isNull()).isTrue();
        assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
        assertThat(recovery.path("next").asText()).contains("verify").doesNotContain("他の作業");
    }

    // ---- lock を取った後の読み直し

    @Test
    void lockを取った後の読み直しが合わなければ1件も始めない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        MigratorEvidence evidence = evidence();
        List<String> order = new ArrayList<>();
        MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> {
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

    /** 読み直しの接続の失敗・lock を確かめられないのは、他の作業が動いていることではない。 */
    @Test
    void 読み直しの接続の失敗は他の作業が終わるのを待てとは言わない() throws Exception {
        List<MigrationGate> gates = List.of(
                new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> {
                    throw new MigratorException(MigratorExit.CONNECTION_FAILED, "接続できない");
                }, connection -> { }, connection -> { }),
                new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> {
                    throw new SQLException("x", "08S01");
                }, connection -> { }, connection -> { }),
                new MigrationGate(new MigratorShutdown(), connection -> null, connection -> { }, connection -> { }, connection -> { }));
        for (MigrationGate gate : gates) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            database.migrate();
            MigratorEvidence evidence = evidence();

            MigratorException failure = run(database, database.history(), evidence, gate);

            assertThat(failure).isNotNull();
            assertThat(failure.exit()).isEqualTo(MigratorExit.CONNECTION_FAILED);
            assertThat(gate.begun()).isFalse();
            assertThat(recovery(evidence, failure).path("rerunAsIs").asBoolean()).isTrue();
            assertThat(recovery(evidence, failure).path("next").asText()).doesNotContain("他の作業");
        }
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
        assertThat(gate.finished()).isTrue();
        assertThat(gate.holder()).isEqualTo(OWN);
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
        MigrationMark applying = MigrationMark.begin(MigrationMode.UPGRADE, "203", "204", "");
        assertThat(unchanged(MigrationMode.FRESH, NONE, null, EMPTY_TABLE, empty())).as("Flyway が作った空の表だけ").isTrue();
        assertThat(unchanged(MigrationMode.FRESH, NONE, null, EMPTY_TABLE, facts(2, true, 0, 0, null))).isFalse();
        assertThat(unchanged(MigrationMode.FRESH, NONE, null, NEXT, facts(1, true, 206, 0, null))).isFalse();
        assertThat(unchanged(MigrationMode.FRESH, NONE, null, EMPTY_TABLE, facts(1, true, 0, 0, applying))).isFalse();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, null, CURRENT, full(null))).isTrue();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, null, NEXT, full(null))).isFalse();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, null, CURRENT, full(applying))).isFalse();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, null, History.UNKNOWN, full(null))).isFalse();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, null, new History(true, true, 202, 3, 1, "203"), full(null)))
                .as("失敗の行が増えた").isFalse();
        // 確認だけが合格していない DB からの更新: 検査の時の印のままの時だけ
        MigrationMark applied = applying.applied();
        assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, applied, CURRENT, full(applied))).isTrue();
        for (MigrationMark other : new MigrationMark[]{null, applying, MigrationMark.begin(MigrationMode.UPGRADE, "202", "203", "").applied()}) {
            assertThat(unchanged(MigrationMode.UPGRADE, CURRENT, applied, CURRENT, full(other))).isFalse();
        }
    }

    /** 初回の確認が合格していない DB の更新: lock の後に、利用者の data が無いことも読み直す（検査の後に app が起動して止まったかもしれない）。 */
    @Test
    void 初回の確認が合格していないDBの更新はdataが無いことをlockの後に読み直す() {
        MigrationMark applied = MigrationMark.begin(MigrationMode.FRESH, null, "203", "").applied();
        for (boolean proven : new boolean[]{true, false}) {
            SchemaFacts facts = new SchemaFacts(new SchemaFacts.Objects(250, 0, 0L, 0L), true, 205, 0, "203", applied, proven);
            assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, MigrationMode.FRESH, CURRENT, applied, CURRENT, facts)).isEqualTo(proven);
            assertThat(GateSteps.unchanged(MigrationMode.UPGRADE, MigrationMode.UPGRADE, CURRENT, applied, CURRENT, facts)).isTrue();
        }
    }

    /** 残りの続きでは、更新の前の版を前の印のまま残す。それ以外は、この命令の版。 */
    @Test
    void 残りの続きでは更新の前の版を前の印のまま残す() {
        MigrationMark applying = MigrationMark.begin(MigrationMode.UPGRADE, "202", "203", "");
        assertThat(GateSteps.origin(applying, "203")).isEqualTo("202");
        assertThat(GateSteps.origin(applying.applied(), "203")).isEqualTo("203");
        assertThat(GateSteps.origin(null, "202")).isEqualTo("202");
        assertThat(GateSteps.origin(null, null)).isNull();
    }

    // ---- 印の書込みの失敗

    /** 他の接続が適用の記録の表を使っていて印を書けない（書けていないと確かめた）なら、変更は始めていない。 */
    @Test
    void 始めの印を書けていないと確かめられたら未開始として扱う() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        History before = database.history();
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorEvidence evidence = evidence();
        MigrationGate busy = new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> { }, connection -> {
            throw new MigrationMark.NotWritten(new SQLException("x", "HY000", MigrationMark.LOCK_WAIT_TIMEOUT));
        }, connection -> { });

        MigratorException failure = run(database, before, evidence, busy);

        assertThat(failure.exit()).isEqualTo(MigratorExit.LOCKED);
        assertThat(failure.getMessage()).contains("適用の記録の表を他の接続が使っている").contains("変更を始めませんでした");
        assertThat(busy.begun()).isFalse();
        assertThat(database.history()).isEqualTo(before);
        JsonNode recovery = recovery(evidence, failure);
        assertThat(recovery.path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery.path("rerunAsIs").asBoolean()).isTrue();

        // 書けたかどうか分からない失敗は、始めたものとして扱う
        MigratorEvidence unknown = evidence();
        MigrationGate lost = new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> { }, connection -> {
            throw new SQLException("x", "08S01");
        }, connection -> { });
        MigratorException unsure = run(database, before, unknown, lost);
        assertThat(unsure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(recovery(unknown, unsure).path("changedByThisRun").isNull()).isTrue();
        assertThat(recovery(unknown, unsure).path("rerunAsIs").asBoolean(true)).isFalse();
    }

    /** comment が長すぎる・停止の信号: 書く前に分かるので、始めたことにしない（更新なのに snapshot から戻させない）。 */
    @Test
    void 印を書く前に分かる失敗は始めたことにしない() throws Exception {
        for (boolean stop : new boolean[]{false, true}) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            database.migrate();
            MigratorShutdown shutdown = new MigratorShutdown();
            MigratorEvidence evidence = evidence();
            MigrationGate gate = new MigrationGate(shutdown, connection -> OWN, connection -> { }, connection -> {
                if (!stop) {
                    throw new MigrationMark.NotWritten();
                }
                stop(shutdown, new CompletableFuture<>());
                throw new MigrationMark.NotWritten(new SQLException("x", "HY000", MigrationMark.LOCK_WAIT_TIMEOUT));
            }, connection -> { });

            MigratorException failure = run(database, database.history(), evidence, gate);

            assertThat(failure.exit()).isEqualTo(stop ? MigratorExit.MIGRATION_FAILED : MigratorExit.TARGET_MISMATCH);
            assertThat(failure.getMessage()).contains(stop ? "停止の信号を受けたため" : "comment が長すぎて");
            assertThat(gate.begun()).isFalse();
            assertThat(recovery(evidence, failure).path("changedByThisRun").asBoolean(true)).isFalse();
            assertThat(recovery(evidence, failure).path("next").asText()).doesNotContain("作業の前に取った snapshot");
            shutdown.finish(6);
        }
    }

    /** 最後の変更の間に lock を失った: 次の変更が無いので止められない。変更は終わっているので失敗にせず、記録する。 */
    @Test
    void 最後の変更の間にlockを失ったら失敗にせず記録する() throws Exception {
        for (Long end : new Long[]{OWN, null, 99L}) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            Deque<Boolean> before = new ArrayDeque<>(List.of(true, true));
            MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> before.isEmpty() ? end : before.pop() ? Long.valueOf(OWN) : null,
                    connection -> { }, connection -> { }, connection -> { });

            assertThat(run(database, NONE, evidence, gate)).isNull();

            boolean lost = !Long.valueOf(OWN).equals(end);
            assertThat(gate.lockLostAtEnd()).isEqualTo(lost);
            assertThat(evidence.line(MigratorExit.SUCCESS, "x")).contains("\"recorded\":" + (lost ? 1 : 0));
        }
    }

    /** 終わりの印を書けなかった時も、lock を失っていたことを残す。 */
    @Test
    void 終わりの印を書けない時もlockを失ったことを記録する() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        MigratorEvidence evidence = evidence();
        Deque<Boolean> before = new ArrayDeque<>(List.of(true, true));
        MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> before.isEmpty() ? null : before.pop() ? Long.valueOf(OWN) : null,
                connection -> { }, connection -> { }, connection -> {
            throw new SQLException("x", "08S01");
        });

        MigratorException failure = run(database, NONE, evidence, gate);

        assertThat(failure.exit()).isEqualTo(MigratorExit.VERIFICATION_FAILED);
        assertThat(evidence.line(failure.exit(), "x")).contains("\"recorded\":1");
    }

    /** 全ての変更が終わった後に印だけが書けない: 戻させず、確認で続けさせる。 */
    @Test
    void 終わりの印を書けない時は全て適用済みと言いsnapshotから戻させない() throws Exception {
        for (SQLException cause : List.of(new SQLException("x", "08S01"),
                new MigrationMark.NotWritten(new SQLException("x", "HY000", MigrationMark.LOCK_WAIT_TIMEOUT)))) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> OWN, connection -> { }, connection -> { }, connection -> {
                throw cause;
            });

            MigratorException failure = run(database, NONE, evidence, gate);

            assertThat(failure.exit()).isEqualTo(MigratorExit.VERIFICATION_FAILED);
            assertThat(failure.getMessage()).contains("全て適用しましたが");
            JsonNode recovery = recovery(evidence, failure);
            assertThat(recovery.path("changedByThisRun").asBoolean()).isTrue();
            assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
            assertThat(recovery.path("next").asText()).contains("全て適用済み").contains("snapshot から戻さず").contains("verify --mode=fresh");
        }
    }

    // ---- 停止の信号と lock の喪失

    @Test
    void 停止の信号を受けたら次の変更を始めずに止め失敗の行を残さない() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorShutdown shutdown = new MigratorShutdown();
        MigratorEvidence evidence = evidence();
        evidence.mode("fresh");
        CompletableFuture<Integer> signal = new CompletableFuture<>();
        Callback stop = callback("Zzz", Event.AFTER_EACH_MIGRATE, () -> stop(shutdown, signal));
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

    /** lock を待つ間（最長 120 秒）に停止の信号を受けたら、印を書かずに終わる（更新なのに snapshot から戻させない）。 */
    @Test
    void lockを待つ間に停止の信号を受けたら印を書かずに変わっていないと言う() throws Exception {
        Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
        database.migrate();
        History before = database.history();
        Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
        MigratorShutdown shutdown = new MigratorShutdown();
        MigratorEvidence evidence = evidence();
        List<String> order = new ArrayList<>();
        MigrationGate gate = gate(shutdown, order);
        CompletableFuture<Integer> signal = new CompletableFuture<>();
        Callback waiting = callback("BackupDdlFreezeLock", Event.BEFORE_MIGRATE, () -> stop(shutdown, signal));

        MigratorException failure = run(database, before, evidence, gate, waiting);

        assertThat(failure).as("止める").isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(order).as("印を書かない").containsExactly("recheck");
        assertThat(gate.begun()).isFalse();
        assertThat(database.history()).isEqualTo(before);
        assertThat(recovery(evidence, failure).path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(recovery(evidence, failure).path("rerunAsIs").asBoolean()).isTrue();
        shutdown.finish(6);
    }

    @Test
    void lockを途中で失ったら次の変更を始めない() throws Exception {
        for (Long lost : new Long[]{null, 99L}) {
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            Files.writeString(database.location.resolve("V2__b.sql"), "CREATE TABLE b (id INT);");
            MigratorEvidence evidence = evidence();
            Deque<Boolean> held = new ArrayDeque<>(List.of(true, true, false));
            MigrationGate gate = new MigrationGate(new MigratorShutdown(), connection -> held.pop() ? Long.valueOf(OWN) : lost,
                    connection -> { }, connection -> { }, connection -> { });

            MigratorException failure = run(database, NONE, evidence, gate);

            assertThat(failure).as("止める").isNotNull();
            assertThat(failure.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
            assertThat(failure.getMessage()).contains("lock を途中で失ったため");
            assertThat(gate.started()).isEqualTo(1);
            assertThat(database.history().versioned()).isEqualTo(1);
            assertThat(database.history().failed()).isZero();
            assertThat(recovery(evidence, failure).path("rerunAsIs").asBoolean(true)).isFalse();
        }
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
        List<String> prefixes = List.of(ProductionBackupDdlFreezeFlywayCallback.BUSY_PREFIX, ProductionBackupDdlFreezeFlywayCallback.FAILURE_PREFIX);
        List<MigratorExit> exits = List.of(MigratorExit.LOCKED, MigratorExit.CONNECTION_FAILED);
        List<String> messages = List.of("作業が動いている", "lock を確かめられない");
        for (int index = 0; index < prefixes.size(); index++) {
            String prefix = prefixes.get(index);
            Database database = database("V1__a.sql", "CREATE TABLE a (id INT)");
            MigratorEvidence evidence = evidence();
            Callback freeze = callback("BackupDdlFreezeLock", Event.BEFORE_MIGRATE, () -> {
                throw new FlywayException(prefix + ": x");
            });

            MigratorException failure = run(database, NONE, evidence, gate(new MigratorShutdown(), new ArrayList<>()), freeze);

            assertThat(failure.exit()).isEqualTo(exits.get(index));
            assertThat(failure.getMessage()).as("lock を確かめられないのは、別の作業が動いていることではない").contains(messages.get(index));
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

        private JdbcTarget target() {
            return new JdbcTarget(url, "h2", name, null);
        }

        History history() throws MigratorException, SQLException {
            try (Connection connection = MigratorConnections.openReadOnly(target(), "sa", "")) {
                return history(connection);
            }
        }

        /** H2 では、Flyway が「表を作った」という行（版が無く、種類が TABLE）を1つ書く。MySQL には無いので数えない。 */
        private History history(Connection connection) throws SQLException {
            History read = History.read(connection, "flyway_schema_history");
            long created = read.tableExists()
                    ? MigratorConnections.count(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE type = 'TABLE'") : 0;
            return new History(true, read.tableExists(), read.versioned(), read.repeatable() - created, read.failed(), read.latest());
        }

        /** 失敗の後の状態（H2 には表の comment と lock が無いため、印は無く、{@code quiet} は試験が決める）。 */
        After after(boolean quiet) throws MigratorException, SQLException {
            try (Connection connection = MigratorConnections.openReadOnly(target(), "sa", "")) {
                History history = history(connection);
                long tables = MigratorConnections.count(connection,
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()");
                return new After(history, facts(tables, history.tableExists(), history.versioned() + history.repeatable(), history.failed(), null),
                        quiet);
            }
        }
    }

    private Database database(String script, String sql) throws IOException {
        Path location = Files.createDirectories(work.resolve("location-" + UUID.randomUUID()));
        Files.writeString(location.resolve(script), sql + ";");
        return new Database(location);
    }

    private static void stop(MigratorShutdown shutdown, CompletableFuture<Integer> signal) {
        Thread hook = new Thread(() -> signal.complete(shutdown.awaitFinish()), "test-shutdown-signal");
        hook.setDaemon(true);
        hook.start();
        while (!shutdown.stopping()) {
            Thread.onSpinWait();
        }
    }

    private static MigrationGate gate(MigratorShutdown shutdown, List<String> order) {
        return new MigrationGate(shutdown, connection -> OWN, connection -> order.add("recheck"), connection -> order.add("begin"),
                connection -> order.add("end"));
    }

    private static MigratorException run(Database database, History before, MigratorEvidence evidence, MigrationGate gate, Callback... extra) {
        return run(database, before, evidence, gate, true, extra);
    }

    private static MigratorException run(Database database, History before, MigratorEvidence evidence, MigrationGate gate, boolean quiet,
                                         Callback... extra) {
        return run(database, before, evidence, gate, holder -> database.after(quiet), extra);
    }

    /** 実行し、失敗なら例外を返す（成功は {@code null}）。 */
    private static MigratorException run(Database database, History before, MigratorEvidence evidence, MigrationGate gate, MigrationRun.Probe probe,
                                         Callback... extra) {
        List<Callback> callbacks = new ArrayList<>(List.of(extra));
        callbacks.add(gate);
        callbacks.add(gate.applied());
        MigrationMode mode = before.versioned() > 0 ? MigrationMode.UPGRADE : MigrationMode.FRESH;
        try {
            new MigrationRun(probe, DatabaseKind.APPLICATION, mode, mode, evidence)
                    .migrate(database.flyway(callbacks.toArray(Callback[]::new)), before, null, gate);
            return null;
        } catch (MigratorException failure) {
            return failure;
        }
    }

    private static Recovery decide(DatabaseKind kind, MigrationMode mode, History before, After after, Outcome outcome) {
        return Recovery.decide(kind, mode, mode, before, null, after, outcome);
    }

    private static boolean unchanged(MigrationMode mode, History before, MigrationMark markBefore, History now, SchemaFacts facts) {
        return GateSteps.unchanged(mode, mode, before, markBefore, now, facts);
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

    private static SchemaFacts facts(long tables, boolean history, long applied, long failed, MigrationMark mark) {
        return new SchemaFacts(new SchemaFacts.Objects(tables, 0, 0L, 0L), history, applied, failed, applied == 0 ? null : "203", mark, false);
    }

    private static SchemaFacts empty() {
        return facts(1, true, 0, 0, null);
    }

    private static SchemaFacts full(MigrationMark mark) {
        return facts(250, true, 205, 0, mark);
    }
}
