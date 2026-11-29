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
 * 変更の適用と、その結果の記録。失敗した時は、どこまで適用されたか・schema を作り直すべきか・そのまま再実行してよいかを、DB の
 * 適用の記録から求めて証拠に書く（MySQL の DDL は取り消せないため、Flyway の例外だけでは分からない）。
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
    }

    /**
     * 失敗の後の判断（DB に触れない）。
     *
     * @param changed        この実行で変えたか。{@code null} は確かめられない
     * @param recreateSchema 初回の作成で、schema を空で作り直すか
     * @param rerunAsIs      原因を直した後、同じ命令をそのまま実行してよいか
     */
    record Recovery(Boolean changed, boolean recreateSchema, boolean rerunAsIs, boolean locked, String next) {

        static Recovery decide(MigrationMode mode, History before, History after, boolean lockBusy) {
            if (lockBusy) {
                // lock を取れずに始めなかった。記録が増えていても、それは lock を持つ別の作業（同時に動かした migrator 等）の変更で、
                // ここで作り直しを勧めると、動いている作業の schema を消させてしまう
                return new Recovery(false, false, false, true, "この実行では何も変えていません。lock を持つ別の作業（backup、または同時に動かした DB の変更）が"
                        + "終わるのを待ち、その結果を確かめてから、必要なら同じ命令を実行し直してください。動いている作業の schema を削除しないでください");
            }
            boolean changed = !after.known() || after.versioned() != before.versioned() || after.repeatable() != before.repeatable()
                    || after.failed() != before.failed();
            // fresh では、適用が0件でも空の記録の表が残り得る（Flyway が始めに作る）。空の schema から始め直す
            boolean recreate = mode == MigrationMode.FRESH && (changed || after.tableExists());
            String next;
            if (recreate) {
                next = "この schema にはまだ data が無いので、schema を削除し、同じ文字集合と照合順序で空で作り直し、原因を直してから --mode=fresh を実行し直してください。"
                        + "記録の表を手で直さないでください";
            } else if (changed) {
                next = "途中まで変更されています。そのまま再実行せず、作業の前に取った snapshot から DB を戻し、この証拠の行を製品の提供元へ送ってください。"
                        + "記録の表を手で直さないでください";
            } else {
                next = "変更は1件も適用していません。原因を直してから、同じ命令を実行し直してください";
            }
            return new Recovery(after.known() ? changed : null, recreate, !changed && !recreate, false, next);
        }
    }

    private final JdbcTarget target;
    private final String user;
    private final String password;
    private final String resource;
    private final MigrationMode mode;
    private final MigratorEvidence evidence;

    MigrationRun(JdbcTarget target, String user, String password, String resource, MigrationMode mode, MigratorEvidence evidence) {
        this.target = target;
        this.user = user;
        this.password = password;
        this.resource = resource;
        this.mode = mode;
        this.evidence = evidence;
    }

    /** 適用する。{@code before} は検査の時の記録。1件でも適用したら {@code true}。 */
    boolean migrate(Flyway flyway, History before) throws MigratorException {
        try {
            flyway.migrate();
        } catch (RuntimeException failure) {
            throw failed(failure, before);
        }
        History after = readHistory();
        write(before, after);
        log.info("DB の変更を適用しました（版のある変更 {} 件、繰返しの変更 {} 件。最新の版 {}）",
                after.versioned() - before.versioned(), after.repeatable() - before.repeatable(), after.latest());
        return !after.known() || after.versioned() != before.versioned() || after.repeatable() != before.repeatable();
    }

    private MigratorException failed(RuntimeException failure, History before) {
        History after = readHistory();
        write(before, after);
        Recovery recovery = Recovery.decide(mode, before, after, lockBusy(failure));
        evidence.recovery("changedByThisRun", recovery.changed());
        evidence.recovery("recreateSchema", recovery.recreateSchema());
        evidence.recovery("rerunAsIs", recovery.rerunAsIs());
        evidence.recovery("next", recovery.next());

        if (recovery.locked()) {
            return new MigratorException(MigratorExit.LOCKED,
                    "backup か別の DB の変更の作業が動いているため、変更を始めませんでした。終わってから、その結果を確かめてください");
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

    private void write(History before, History after) {
        evidence.schema("latestVersion", after.known() ? after.latest() : null);
        evidence.schema("appliedVersioned", after.known() ? after.versioned() - before.versioned() : null);
        evidence.schema("appliedRepeatable", after.known() ? after.repeatable() - before.repeatable() : null);
        evidence.schema("totalVersioned", after.known() ? after.versioned() : null);
        evidence.schema("failedRecords", after.known() ? after.failed() : null);
    }

    private History readHistory() {
        try (Connection connection = MigratorConnections.openReadOnly(target, user, password)) {
            return History.read(connection, FlywayJob.historyTable(resource));
        } catch (MigratorException | SQLException | RuntimeException unreadable) {
            return History.UNKNOWN;
        }
    }

    /** 既存の callback が lock を取れずに止めたか（callback の message の lock の名前で見分ける。message は出力しない）。 */
    private static boolean lockBusy(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < 12; depth++) {
            if (current instanceof FlywayException && current.getMessage() != null
                    && current.getMessage().contains(ProductionBackupDdlFreezeFlywayCallback.LOCK_NAME)) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }
}
