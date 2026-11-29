package com.ses.migrator;

import com.ses.backup.quiesce.BackupQuiesceRunningInstances;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * schema の今の状態（読取りだけ）。「削除してよい」と言えるのは、利用者の data が無いと証明できた時だけなので、証明できたかを
 * {@link #provenNoData} に分けて持つ（読めない・分からない時は {@code false}）。
 *
 * @param applied 成功した変更の件数（版のある変更と繰返しの変更）
 * @param latest  成功した最新の版（無ければ {@code null}）
 * @param mark    変更が終わっていない印（無ければ {@code null}）
 */
record SchemaFacts(Objects objects, boolean historyTable, long applied, long failed, String latest, MigrationMark mark,
                   boolean provenNoData) {

    /** schema の中の物の数。権限が無く見えない種類は {@code null}（0 とは書かない）。 */
    record Objects(long tables, long views, Long triggers, Long routines) {

        static Objects read(Connection connection, DatabaseKind kind) throws SQLException {
            return new Objects(
                    MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.tables "
                            + "WHERE table_schema = DATABASE() AND table_type <> 'VIEW'"),
                    MigratorConnections.count(connection,
                            "SELECT COUNT(*) FROM information_schema.views WHERE table_schema = DATABASE()"),
                    kind.seesTriggersAndRoutines() ? MigratorConnections.count(connection,
                            "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()") : null,
                    kind.seesTriggersAndRoutines() ? MigratorConnections.count(connection,
                            "SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = DATABASE()") : null);
        }

        /** 見える物の数。 */
        long total() {
            return tables + views + (triggers == null ? 0 : triggers) + (routines == null ? 0 : routines);
        }

        String describe() {
            return "table " + tables + "、view " + views + (triggers == null ? "" : "、trigger " + triggers)
                    + (routines == null ? "" : "、routine " + routines);
        }
    }

    static SchemaFacts read(Connection connection, DatabaseKind kind) throws SQLException {
        Objects objects = Objects.read(connection, kind);
        String history = kind.historyTable();
        if (!DatabaseChecks.tableExists(connection, history)) {
            return new SchemaFacts(objects, false, 0, 0, null, null, objects.total() == 0);
        }
        MigrationRun.History records = MigrationRun.History.read(connection, history);
        MigrationMark mark = MigrationMark.parse(MigrationMark.read(connection, history));
        long applied = records.versioned() + records.repeatable();
        boolean onlyEmptyHistory = applied == 0 && records.failed() == 0 && objects.total() == 1 && objects.tables() == 1;
        return new SchemaFacts(objects, true, applied, records.failed(), records.latest(), mark,
                onlyEmptyHistory || noData(connection, kind));
    }

    /** 利用者の data が無いと証明できるか。読めない時は証明できない（{@code false}）。 */
    private static boolean noData(Connection connection, DatabaseKind kind) {
        try {
            if (kind == DatabaseKind.JOURNAL) {
                return empty(connection, "pj_head") && empty(connection, "pj_event");
            }
            // app が一度も動いておらず（起動のたびに instance の記録を書く）、利用者が初期管理者だけで、初回の login の前であること
            return empty(connection, BackupQuiesceRunningInstances.TABLE) && (!DatabaseChecks.tableExists(connection, "sys_user")
                    || MigratorConnections.count(connection, "SELECT COUNT(*) FROM sys_user WHERE NOT (username = 'admin' "
                    + "AND (password_change_required = 1 OR password = 'admin123'))") == 0);
        } catch (SQLException | RuntimeException unreadable) {
            return false;
        }
    }

    private static boolean empty(Connection connection, String table) throws SQLException {
        return !DatabaseChecks.tableExists(connection, table)
                || MigratorConnections.rows(connection, "SELECT 1 FROM `" + table + "` LIMIT 1").equals(List.of());
    }
}
