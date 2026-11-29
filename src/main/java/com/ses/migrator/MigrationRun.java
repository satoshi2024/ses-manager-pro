package com.ses.migrator;

import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * 変更の適用と、その結果の記録。失敗した時は、どこまで適用されたか・schema を作り直すか・そのまま再実行してよいかを証拠に書く。
 *
 * <p>MySQL の DDL は取り消せず、Flyway は変更を行う接続と適用の記録を書く接続が別なので、記録を書く接続が切れると、変更は確定しているのに
 * 記録が1行も増えない。<b>「変わっていない」は、変更を始める前に止まったと分かる時だけ言う</b>（{@link MigrationGate#begun()}）。</p>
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

    /** どこで失敗したか。 */
    enum Outcome {
        /** lock を他の作業が持っていて、始めなかった。 */
        LOCK_BUSY,
        /** lock を取った後の読み直しが合わず、始めなかった。 */
        REFUSED,
        /** 変更を始める前の、その他の失敗（照合・lock の確認・接続）。 */
        NOT_STARTED,
        /** 変更を始めた後の失敗。 */
        STARTED
    }

    /**
     * 失敗の後の判断（DB に触れない）。
     *
     * @param changed        この実行で変えたか。{@code null} は確かめられない（変わったものとして扱う）
     * @param recreateSchema schema を空で作り直すか
     * @param rerunAsIs      作り直しも復元もせずに、理由を直した後で同じ命令を実行してよいか
     */
    record Recovery(Boolean changed, boolean recreateSchema, boolean rerunAsIs, String next) {

        static Recovery decide(DatabaseKind kind, MigrationMode mode, History before, History after, Outcome outcome) {
            boolean others = outcome == Outcome.NOT_STARTED && after.known() && !before.sameRows(after);
            if (outcome == Outcome.LOCK_BUSY || outcome == Outcome.REFUSED || others) {
                // 記録が増えていても、それは lock を持っていた別の作業の変更。ここで作り直しや復元を勧めると、その作業の結果を消させてしまう
                return new Recovery(false, false, false, MigratorEvidence.OTHERS);
            }
            if (outcome == Outcome.NOT_STARTED && !after.known()) {
                return new Recovery(null, false, false, "変更は始めていませんが、DB の状態を読み直せません。DB の接続を確かめ、状態を確かめるまで再実行せず、"
                        + "schema を削除しないでください。証拠の行を製品の提供元へ送ってください");
            }
            if (outcome == Outcome.NOT_STARTED) {
                if (mode == MigrationMode.FRESH && after.tableExists()) {
                    return new Recovery(false, true, false, "変更は1件も始めていませんが、空の適用の記録の表が残りました。利用者の data は無いので、schema を"
                            + "削除し、同じ文字集合と照合順序で空で作り直し、原因を直してから --mode=fresh を実行してください");
                }
                return new Recovery(false, false, true, "この実行では DB を変えていません。原因を直してから、同じ命令を実行し直してください");
            }
            // ここからは、変わっていないと証明できない。記録の行が増えていなくても、変わったものとして扱う
            Boolean changed = before.known() && after.known() && !before.sameRows(after) ? Boolean.TRUE : null;
            if (mode == MigrationMode.FRESH) {
                return new Recovery(changed, true, false, "初回の作成が途中で終わりました。この実行の初めに schema が空だったことを確かめているので、利用者の data は"
                        + "ありません。schema を削除し、同じ文字集合と照合順序で空で作り直し、原因を直してから --mode=fresh を実行してください。"
                        + "記録の表を手で直さないでください");
            }
            if (kind == DatabaseKind.JOURNAL) {
                return new Recovery(changed, false, false, "更新が途中で終わりました（どこまで変わったか確かめられません）。そのまま再実行しないでください。戻す前に、"
                        + "app の全ての task が止まっていたことと、作業の前の snapshot の後に保全の記録が増えていないこと（証拠の schema.journalBefore と "
                        + "schema.journalAfter が同じ）を確かめ、snapshot から DB を戻してください。増えていれば戻さずに、証拠の行を製品の提供元へ送ってください");
            }
            return new Recovery(changed, false, false, "更新が途中で終わりました（どこまで変わったか確かめられません）。そのまま再実行せず、作業の前に取った snapshot "
                    + "から DB を戻し（uploads も同じ時点に揃える）、証拠の行を製品の提供元へ送ってください。記録の表を手で直さないでください");
        }
    }

    private final JdbcTarget target;
    private final String user;
    private final String password;
    private final DatabaseKind kind;
    private final MigrationMode mode;
    private final MigratorEvidence evidence;

    MigrationRun(JdbcTarget target, String user, String password, DatabaseKind kind, MigrationMode mode, MigratorEvidence evidence) {
        this.target = target;
        this.user = user;
        this.password = password;
        this.kind = kind;
        this.mode = mode;
        this.evidence = evidence;
    }

    /** 適用する。{@code before} は検査の時の記録。 */
    void migrate(Flyway flyway, History before, MigrationGate gate) throws MigratorException {
        try {
            flyway.migrate();
        } catch (RuntimeException failure) {
            throw failed(failure, before, gate);
        }
        History after = readHistory();
        write(before, after);
        if (after.known() && before.known()) {
            log.info("DB の変更を適用しました（版のある変更 {} 件、繰返しの変更 {} 件。最新の版 {}）",
                    after.versioned() - before.versioned(), after.repeatable() - before.repeatable(), after.latest());
        } else {
            log.warn("DB の変更は終わりましたが、適用の記録を読み直せません。事後の確認で確かめます");
        }
    }

    private MigratorException failed(RuntimeException failure, History before, MigrationGate gate) {
        Outcome outcome = outcome(failure, gate);
        History after = readHistory();
        write(before, after);
        Recovery recovery = Recovery.decide(kind, mode, before, after, outcome);
        evidence.recovery("changedByThisRun", recovery.changed());
        evidence.recovery("recreateSchema", recovery.recreateSchema());
        evidence.recovery("rerunAsIs", recovery.rerunAsIs());
        evidence.recovery("next", recovery.next());
        evidence.recovery("startedMigrations", gate.started());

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
        if (gate.begun() || SafeFailure.failedScript(failure) != null) {
            return Outcome.STARTED;
        }
        if (gate.refusal() != null) {
            return Outcome.REFUSED;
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

    private History readHistory() {
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            return History.read(connection, kind.historyTable());
        } catch (MigratorException | SQLException | RuntimeException unreadable) {
            return History.UNKNOWN;
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }
}
