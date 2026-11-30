package com.ses.migrator;

import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

/**
 * 変更の適用と、その結果の記録。失敗した時は、どこまで適用されたか・schema を作り直すか・そのまま再実行してよいかを証拠に書く。
 *
 * <p>MySQL の DDL は取り消せず、変更を行う接続が途中で切れると、DDL は確定しているのに適用の記録が1行も増えない（成功の行も失敗の行も、同じ
 * 接続で書くため）。<b>「変わっていない」は、変更を始める前に止まったと分かる時だけ言う</b>（{@link MigrationGate#begun()}）。「作り直す」は、
 * この実行の初めに空だったと確かめて始めた初回の作成か、空の適用の記録の表だけが残ったと読み直して確かめた時だけ言う。</p>
 */
final class MigrationRun {

    private static final Logger log = LoggerFactory.getLogger(MigrationRun.class);

    /** 適用の記録の写し。{@code known} でなければ読めなかった。 */
    record History(boolean known, boolean tableExists, long versioned, long repeatable, long failed, String latest) {

        static final History UNKNOWN = new History(false, false, 0, 0, 0, null);

        static History read(Connection connection, String table) throws SQLException {
            if (!DatabaseChecks.tableExists(connection, table)) {
                return new History(true, false, 0, 0, 0, null);
            }
            List<String> row = MigratorConnections.rows(connection, "SELECT COALESCE(SUM(version IS NOT NULL AND success = 1), 0), "
                    + "COALESCE(SUM(version IS NULL AND success = 1), 0), COALESCE(SUM(success = 0), 0) FROM `" + table + "`").get(0);
            String latest = MigratorConnections.scalar(connection, "SELECT version FROM `" + table
                    + "` WHERE version IS NOT NULL AND success = 1 ORDER BY installed_rank DESC LIMIT 1");
            return new History(true, true, Long.parseLong(row.get(0)), Long.parseLong(row.get(1)), Long.parseLong(row.get(2)),
                    latest);
        }

        /** 記録の行が同じか（表の有無は問わない。Flyway は始めに空の表を作る）。 */
        boolean sameRows(History other) {
            return known && other.known && versioned == other.versioned && repeatable == other.repeatable && failed == other.failed;
        }
    }

    /**
     * 失敗の後に読み直した状態。
     *
     * @param facts 読めなければ {@code null}
     * @param plan  記録と製品の JAR の照合（版のある変更が最後まで記録された時だけ。無い・読めなければ {@code null}）
     * @param quiet 読む前も後も、変更の lock を他の作業が持っていない（空いているか、この実行が持っている）
     */
    record After(History history, SchemaFacts facts, MigrationPlan plan, boolean quiet) {

        static final After UNKNOWN = new After(History.UNKNOWN, null, null, false);

        After(History history, SchemaFacts facts, boolean quiet) {
            this(history, facts, null, quiet);
        }
    }

    /** 失敗の後の状態の読み方。 */
    interface Probe {

        /** @param holder この実行の lock を持つ接続（取っていなければ {@code null}） */
        After read(Long holder) throws MigratorException, SQLException;

        /** 作り直しを案内する前に、もう一度読むまで待つ（別の task が今始めたところを「空の記録の表が残った」と見ない）。 */
        default void settle() {
        }

        /** @param own この実行が始めから持つ lock の接続（無ければ {@code null}） */
        static Probe of(JdbcTarget target, String user, String password, DatabaseKind kind, Long own) {
            return new Probe() {
                @Override
                public After read(Long holder) throws MigratorException, SQLException {
                    Connection connection = null;
                    try {
                        connection = MigratorConnections.openReadOnly(target, user, password);
                        boolean quietBefore = quiet(connection, kind, holder, own);
                        SchemaFacts facts = SchemaFacts.read(connection, kind);
                        History history = History.read(connection, kind.historyTable());
                        boolean quiet = quietBefore && quiet(connection, kind, holder, own);
                        return new After(history, facts, facts.reachedTarget() ? plan(target, user, password, kind) : null, quiet);
                    } finally {
                        MigratorConnections.closeQuietly(connection);
                    }
                }

                @Override
                public void settle() {
                    DatabaseChecks.settle();
                }
            };
        }

        private static MigrationPlan plan(JdbcTarget target, String user, String password, DatabaseKind kind) {
            try {
                return MigrationPlan.read(FlywayJob.inspection(kind, target, user, password), null);
            } catch (RuntimeException unreadable) {
                return null;
            }
        }

        private static boolean quiet(Connection connection, DatabaseKind kind, Long taken, Long own) throws SQLException {
            Long holder = GateSteps.lockHolder(connection, kind);
            return holder == null || holder.equals(taken) || holder.equals(own);
        }
    }

    /** どこで失敗したか。 */
    enum Outcome {
        /** lock を他の作業が持っていて、始めなかった。 */
        LOCK_BUSY,
        /** lock を取った後の読み直しが合わず、始めなかった（他の作業が変えた・app が動いている）。 */
        REFUSED,
        /** 変更を始める前の、その他の失敗（照合・lock の確認・接続・印を書けない・停止の信号）。 */
        NOT_STARTED,
        /** 変更を始めた後の失敗。 */
        STARTED,
        /** 全ての変更の適用が終わった後の失敗（適用が終わった印を書けない等）。 */
        ALL_APPLIED
    }

    /**
     * 失敗の後の判断（DB に触れない）。
     *
     * @param changed        この実行で変えたか。{@code null} は確かめられない（変わったものとして扱う）
     * @param recreateSchema schema を空で作り直すか
     * @param rerunAsIs      作り直しも復元もせずに、理由を直した後で同じ命令を実行してよいか
     */
    record Recovery(Boolean changed, boolean recreateSchema, boolean rerunAsIs, String next) {

        private static final Recovery OTHERS = new Recovery(false, false, false, MigratorEvidence.OTHERS);

        /**
         * @param mode  命令の形
         * @param scope 事後の確認の範囲（初回の確認が合格していない DB の更新では {@code fresh}）
         */
        static Recovery decide(DatabaseKind kind, MigrationMode mode, MigrationMode scope, History before, MigrationMark markBefore, After after,
                               Outcome outcome) {
            Boolean changed = before.known() && after.history().known() && !before.sameRows(after.history()) ? Boolean.TRUE : null;
            return switch (outcome) {
                // 記録が増えていても、それは lock を持っていた別の作業の変更。ここで作り直しや復元を勧めると、その作業の結果を消させてしまう
                case LOCK_BUSY, REFUSED -> OTHERS;
                case NOT_STARTED -> notStarted(mode, before, markBefore, after);
                case STARTED -> started(kind, mode, after, changed);
                case ALL_APPLIED -> new Recovery(changed, false, false, "DB の変更は全て適用済みで、作業の印だけを更新できませんでした。snapshot から戻さず、schema を"
                        + "削除せず、app を起動せずに、適用の記録の表を使っている他の接続を終わらせてから、" + verify(kind, scope) + " を実行してください。"
                        + "合格すれば、作業の印を消します");
            };
        }

        private static Recovery notStarted(MigrationMode mode, History before, MigrationMark markBefore, After after) {
            SchemaFacts facts = after.facts();
            if (facts == null || !after.history().known()) {
                return new Recovery(null, false, false, "変更は始めていませんが、DB の状態を読み直せません。DB の接続を確かめ、再実行せず、schema を削除せずに、"
                        + "verify（保全の記録の DB は journal verify）で状態を確かめ、その案内に従ってください");
            }
            if (!after.quiet() || !before.sameRows(after.history()) || !Objects.equals(facts.mark(), markBefore)) {
                return OTHERS;
            }
            if (mode == MigrationMode.UPGRADE || facts.objects().total() == 0) {
                return new Recovery(false, false, true, "この実行では DB を変えていません。原因を直してから、同じ命令を実行し直してください");
            }
            return facts.onlyEmptyHistory() ? new Recovery(false, true, false, SchemaSituation.RECREATE_EMPTY) : OTHERS;
        }

        /** 変わっていないと証明できない。記録の行が増えていなくても、変わったものとして扱う。 */
        private static Recovery started(DatabaseKind kind, MigrationMode mode, After after, Boolean changed) {
            if (mode == MigrationMode.FRESH) {
                return new Recovery(changed, true, false, "初回の作成が途中で終わりました。この実行の初めに schema が空だったことを確かめているので、利用者の data は"
                        + "ありません。schema を削除し、同じ文字集合と照合順序で空で作り直し、原因を直してから --mode=fresh を実行してください。"
                        + "記録の表を手で直さないでください");
            }
            if (after.facts() != null && SchemaSituation.continuable(after.facts(), after.plan())) {
                // 残りは繰返しの変更と確認だけ。事後の確認（verify）と同じ案内にする。lock を他の作業が持っていれば、先に状態を確かめさせる
                return new Recovery(changed, false, false, after.quiet() ? SchemaSituation.continuation(after.facts().mark())
                        : "更新の残りだけが終わっていませんが、他の作業が DB の変更の lock を持っています。その作業が終わるのを待ち、再実行も復元もせずに、まず "
                        + verify(kind, MigrationMode.UPGRADE) + " で状態を確かめ、その案内に従ってください");
            }
            if (kind == DatabaseKind.JOURNAL) {
                return new Recovery(changed, false, false, "更新が途中で終わりました（どこまで変わったか確かめられません）。そのまま再実行しないでください。戻す前に、"
                        + "app の全ての task が止まっていたことと、作業の前の snapshot の後に保全の記録が増えていないこと（証拠の schema.journalBefore と "
                        + "schema.journalAfter が同じ）を確かめ、snapshot から DB を戻してください。増えている・確かめられない（空）時は戻さずに、証拠の行を製品の"
                        + "提供元へ送ってください");
            }
            return new Recovery(changed, false, false, "更新が途中で終わりました（どこまで変わったか確かめられません）。そのまま再実行せず、作業の前に取った snapshot "
                    + "から DB を戻し（uploads も同じ時点に揃える）、証拠の行を製品の提供元へ送ってください。記録の表を手で直さないでください");
        }
    }

    /** 事後の確認の命令（形つき）。 */
    static String verify(DatabaseKind kind, MigrationMode mode) {
        return (kind == DatabaseKind.JOURNAL ? "journal verify" : "verify") + " --mode=" + mode.word();
    }

    private final Probe probe;
    private final DatabaseKind kind;
    private final MigrationMode mode;
    private final MigrationMode scope;
    private final MigratorEvidence evidence;

    MigrationRun(Probe probe, DatabaseKind kind, MigrationMode mode, MigrationMode scope, MigratorEvidence evidence) {
        this.probe = probe;
        this.kind = kind;
        this.mode = mode;
        this.scope = scope;
        this.evidence = evidence;
    }

    /** 適用する。{@code before}・{@code markBefore} は検査の時の記録と印。 */
    void migrate(Flyway flyway, History before, MigrationMark markBefore, MigrationGate gate) throws MigratorException {
        try {
            flyway.migrate();
        } catch (RuntimeException | Error failure) {
            // memory 不足等の Error も同じ判断を通す（始めたかどうか・lock・印を見ずに、案内を決めない）
            throw failed(failure, before, markBefore, gate);
        }
        History after = read(gate).history();
        write(before, after);
        recordLock(gate);
        if (after.known() && before.known()) {
            log.info("DB の変更を適用しました（版のある変更 {} 件、繰返しの変更 {} 件。最新の版 {}）",
                    after.versioned() - before.versioned(), after.repeatable() - before.repeatable(), after.latest());
        } else {
            log.warn("DB の変更は終わりましたが、適用の記録を読み直せません。事後の確認で確かめます");
        }
    }

    /** 最後の変更の間に lock を失ったことを残す（全ての変更は終わっているので失敗にはしない。終わりの印を書けなかった時も残す）。 */
    private void recordLock(MigrationGate gate) {
        if (gate.lockLostAtEnd()) {
            log.warn("最後の変更の間に、DB の変更の lock を失った可能性があります。変更は全て終わっています。作業の間に取られた backup・snapshot を復元に使わないでください");
            evidence.observe(DatabaseChecks.LOCK, "DB の変更の lock", "最後の変更の間に失った可能性がある（作業の間に取られた backup・snapshot を復元に使わない）");
        }
    }

    private MigratorException failed(Throwable failure, History before, MigrationMark markBefore, MigrationGate gate) {
        Outcome outcome = outcome(failure, gate);
        After after = read(gate);
        write(before, after.history());
        recordLock(gate);
        Recovery recovery = Recovery.decide(kind, mode, scope, before, markBefore, after, outcome);
        if (outcome == Outcome.NOT_STARTED && recovery.recreateSchema()) {
            probe.settle();
            recovery = Recovery.decide(kind, mode, scope, before, markBefore, read(gate), outcome);
        }
        evidence.recovery(recovery.changed(), recovery.recreateSchema(), recovery.rerunAsIs(), recovery.next());
        evidence.recovery("startedMigrations", gate.started());

        if (outcome == Outcome.ALL_APPLIED) {
            return new MigratorException(MigratorExit.VERIFICATION_FAILED, gate.refusal() != null ? gate.refusal().getMessage()
                    : "DB の変更は全て適用しましたが、その後の処理に失敗しました（" + SafeFailure.describe(failure) + "）");
        }
        if (gate.refusal() != null) {
            return gate.refusal();
        }
        if (outcome == Outcome.LOCK_BUSY) {
            return new MigratorException(MigratorExit.LOCKED,
                    "backup か別の DB の変更の作業が動いているため、変更を始めませんでした。終わってから、その結果を確かめてください");
        }
        if (outcome == Outcome.NOT_STARTED && lockUnknown(failure)) {
            return new MigratorException(MigratorExit.CONNECTION_FAILED,
                    "DB の変更の lock を確かめられないため、変更を始めませんでした（DB の接続・権限の失敗）。" + SafeFailure.describe(failure));
        }
        String script = SafeFailure.failedScript(failure);
        int line = SafeFailure.failedLine(failure);
        if (script != null) {
            evidence.recovery("failedScript", script);
            if (line > 0) {
                evidence.recovery("failedLine", line);
            }
        }
        SQLException sql = SafeFailure.sql(failure);
        return new MigratorException(MigratorExit.MIGRATION_FAILED, "DB の変更に失敗しました"
                + (script == null ? "" : "（" + script + (line > 0 ? " の " + line + " 行目の文" : "") + "）")
                + (sql == null ? "" : "。SQLSTATE " + sql.getSQLState() + "、code " + sql.getErrorCode())
                + "。" + SafeFailure.describe(failure));
    }

    /** どこで失敗したか。変更を始めた後かどうかは、message ではなく {@link MigrationGate} を通ったかで決める。 */
    static Outcome outcome(Throwable failure, MigrationGate gate) {
        if (gate.finished()) {
            return Outcome.ALL_APPLIED;
        }
        if (gate.begun() || SafeFailure.failedScript(failure) != null) {
            return Outcome.STARTED;
        }
        if (gate.refusal() != null) {
            return gate.refusal().exit() == MigratorExit.TARGET_MISMATCH ? Outcome.REFUSED : Outcome.NOT_STARTED;
        }
        return lockBusy(failure) ? Outcome.LOCK_BUSY : Outcome.NOT_STARTED;
    }

    /**
     * 既存の callback が、lock を他の作業が持っているために止めたか。変更の失敗（SQL の文を message に含む）は対象にしない
     * （文に lock の名前があるだけで「何も変えていない」と誤らないため）。
     */
    static boolean lockBusy(Throwable failure) {
        return SafeFailure.failedScript(failure) == null
                && message(failure, ProductionBackupDdlFreezeFlywayCallback.BUSY_PREFIX);
    }

    /** 既存の callback が、lock を確かめられずに（接続・SQL の失敗）止めたか。 */
    static boolean lockUnknown(Throwable failure) {
        return SafeFailure.failedScript(failure) == null
                && message(failure, ProductionBackupDdlFreezeFlywayCallback.FAILURE_PREFIX);
    }

    private static boolean message(Throwable failure, String prefix) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 12; depth++) {
            if (current instanceof FlywayException && current.getMessage() != null && current.getMessage().contains(prefix)) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private void write(History before, History after) {
        boolean known = after.known() && before.known();
        evidence.schema("latestVersion", after.known() ? after.latest() : null);
        evidence.schema("appliedVersioned", known ? after.versioned() - before.versioned() : null);
        evidence.schema("appliedRepeatable", known ? after.repeatable() - before.repeatable() : null);
        evidence.schema("totalVersioned", after.known() ? after.versioned() : null);
        evidence.schema("failedRecords", after.known() ? after.failed() : null);
    }

    private After read(MigrationGate gate) {
        try {
            After after = probe.read(gate.holder());
            // lock を取った後に、その持ち主（自分の接続）を読めなかった時: lock は空いていないが、他の作業とも自分とも言えない
            boolean unidentified = gate.holder() == null && gate.refusal() != null && !after.quiet();
            return unidentified ? After.UNKNOWN : after;
        } catch (MigratorException | SQLException | RuntimeException | Error unreadable) {
            return After.UNKNOWN;
        }
    }
}
