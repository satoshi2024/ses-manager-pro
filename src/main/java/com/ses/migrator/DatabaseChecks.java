package com.ses.migrator;

import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 変更の前の検査（全て読取りだけ）。結果を証拠へ書き、1つでも不合格なら変更を始めない。途中の不合格で止めず、全てを調べてから
 * {@link #requirePassed} で止める（企業の IT が1回の実行で直す点を全て知れるようにする）。
 */
final class DatabaseChecks {

    static final String TARGET = "対象の DB";
    static final String PRIVILEGES = "DB の利用者";
    static final String SERVER = "DB の設定";
    static final String SHAPE = "schema の状態";
    static final String STOPPED = "app の停止";
    static final String LOCK = "他の作業";

    /** app の instance が止まったと見なす、最後の生存の記録からの秒数（backup の静止と同じ）。 */
    static final int APP_DEAD_SECONDS = 300;
    /** 動いている app の instance の数。 */
    static final String RUNNING_APPLICATIONS_SQL = "SELECT COUNT(*) FROM sys_backup_quiesce_instance WHERE status <> 'STOPPED' "
            + "AND (last_beat_at IS NULL OR TIMESTAMPDIFF(SECOND, last_beat_at, UTC_TIMESTAMP(6)) <= " + APP_DEAD_SECONDS + ")";

    private static final Logger log = LoggerFactory.getLogger(DatabaseChecks.class);

    /** schema の中の物の数。 */
    record Objects(long tables, long views, long triggers, long routines, long events) {

        long total() {
            return tables + views + triggers + routines + events;
        }

        String describe() {
            return "table " + tables + "、view " + views + "、trigger " + triggers + "、routine " + routines + "、event " + events;
        }
    }

    private final Connection connection;
    private final MigratorEvidence evidence;
    private final Map<String, String> values;

    private DatabaseChecks(Connection connection, MigratorEvidence evidence, Map<String, String> values) {
        this.connection = connection;
        this.evidence = evidence;
        this.values = values;
    }

    /** server の設定を読む。 */
    static DatabaseChecks open(Connection connection, MigratorEvidence evidence) throws MigratorException {
        try {
            Map<String, String> values = ServerConditions.read(connection);
            evidence.server("version", values.get("version"));
            evidence.server("serverUuid", values.get("server_uuid"));
            evidence.server("hostname", values.get("hostname"));
            evidence.server("timeZone", values.get("time_zone"));
            return new DatabaseChecks(connection, evidence, values);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SERVER, failure);
        }
    }

    String serverUuid() {
        return values.get("server_uuid");
    }

    /** 接続した schema が期待したものか。 */
    void target(JdbcTarget target) {
        String database = values.get("database");
        evidence.check(TARGET, "接続した schema が期待した schema と同じ", target.schema().equals(database),
                database.isEmpty() ? "（schema が選ばれていない）" : database, "接続先と期待の値を確かめてください");
    }

    /** 接続した利用者の権限が期待と完全に一致するか。 */
    void privileges(Set<String> expected, JdbcTarget target) throws MigratorException {
        privileges(expected, target, "変更に使う利用者の権限が、決めた " + expected.size() + " の権限とちょうど同じ");
    }

    void privileges(Set<String> expected, JdbcTarget target, String title) throws MigratorException {
        try {
            List<String> grants = MigratorConnections.rows(connection, "SHOW GRANTS").stream().map(row -> row.get(0)).toList();
            List<String> problems = DatabasePrivileges.problems(expected, target.schema(), grants, values.get("current_user"),
                    values.get("current_role"), values.get("mandatory_roles"));
            evidence.check(PRIVILEGES, title, problems.isEmpty(),
                    problems.isEmpty() ? "一致（" + expected.size() + "）" : String.join("。", problems),
                    "利用者を、手順書のとおりの権限で作り直してください");
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(PRIVILEGES, failure);
        }
    }

    /** server の設定の条件。 */
    void server(List<ServerConditions.Finding> findings) {
        findings.forEach(finding -> evidence.check(SERVER, finding.title(), finding.ok(), finding.observed(), finding.fix()));
    }

    Map<String, String> values() {
        return values;
    }

    /** {@code fresh}: 何も無い schema か。 */
    void empty() throws MigratorException {
        Objects objects = objects();
        evidence.check(SHAPE, "schema に何も無い（table・view・trigger・routine・event が 0）", objects.total() == 0, objects.describe(),
                "初回の作成は空の schema にだけ行います。接続先の誤りでないことを確かめてください。前の初回の作成が失敗した後なら、schema を"
                        + "削除し、同じ文字集合と照合順序で空で作り直してください");
    }

    /** schema の中の物の数。 */
    Objects objects() throws MigratorException {
        try {
            return objects(connection);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
    }

    static Objects objects(Connection connection) throws SQLException {
        return new Objects(
                MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_type <> 'VIEW'"),
                MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.views WHERE table_schema = DATABASE()"),
                MigratorConnections.count(connection,
                        "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()"),
                MigratorConnections.count(connection,
                        "SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = DATABASE()"),
                MigratorConnections.count(connection,
                        "SELECT COUNT(*) FROM information_schema.events WHERE event_schema = DATABASE()"));
    }

    /** 表が在るか（名前は code の定数だけを渡す）。 */
    static boolean tableExists(Connection connection, String table) throws SQLException {
        return MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'") > 0;
    }

    /** {@code upgrade}: 履歴表があり、記録と製品の JAR が続きの関係にあるか。 */
    MigrationPlan upgradable(String resource, JdbcTarget target, String user, String password, String fromVersion)
            throws MigratorException {
        String history = FlywayJob.historyTable(resource);
        try {
            if (!tableExists(connection, history)) {
                evidence.check(SHAPE, "適用の記録の表がある", false, "無い",
                        "更新は、初回の作成を終えた schema にだけ行います。接続先を確かめてください（初回なら --mode=fresh）");
                return null;
            }
            MigrationPlan plan = MigrationPlan.read(FlywayJob.inspection(resource, target, user, password), fromVersion);
            evidence.check(SHAPE, "適用の記録が成功だけで、--from-version と一致し、これから適用する変更が続きだけ",
                    plan.problems().isEmpty(),
                    plan.problems().isEmpty() ? "今の版 " + plan.current() + "、適用後の版 " + plan.latest() + "、適用する変更 "
                            + plan.pending().size() + " 件" : String.join("。", plan.problems()),
                    "配備の記録と、今使っている製品の版を確かめてください。記録の表を手で直さないでください");
            return plan;
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
    }

    /** {@code upgrade}: app の全ての instance が止まっているか。 */
    void applicationsStopped() throws MigratorException {
        String title = "app の全ての instance が止まっている";
        String fix = "ECS service の task 数を 0 にし、全ての task が止まってから実行してください（異常に止まった task は、最後の生存の記録から "
                + APP_DEAD_SECONDS + " 秒を待ちます）";
        try {
            if (!tableExists(connection, "sys_backup_quiesce_instance")) {
                evidence.check(STOPPED, title, false, "instance の記録の表が無く、確かめられない", fix);
                return;
            }
            long running = MigratorConnections.count(connection, RUNNING_APPLICATIONS_SQL);
            evidence.check(STOPPED, title, running == 0, "動いている、または止まったと確かめられない instance " + running + " 件", fix);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(STOPPED, failure);
        }
    }

    /**
     * 変更を止めている他の作業（backup の静止、別の migrator）が無いか。読むだけで lock は取らない（取るのは変更の直前の既存の
     * callback）。
     */
    void unlocked() throws MigratorException {
        try {
            boolean free = MigratorConnections.count(connection,
                    "SELECT IS_FREE_LOCK('" + ProductionBackupDdlFreezeFlywayCallback.LOCK_NAME + "')") == 1;
            if (!free) {
                evidence.check(LOCK, "DB の変更を止めている他の作業が無い", false, "他の作業が lock を持っている",
                        "backup か、別の DB の変更の作業が終わってから実行し直してください");
                throw new MigratorException(MigratorExit.LOCKED, "backup か別の DB の変更の作業が動いています。終わってから、同じ命令を実行し直してください");
            }
            evidence.check(LOCK, "DB の変更を止めている他の作業が無い", true, "無い");
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(LOCK, failure);
        }
    }

    /** ここまでの検査に不合格があれば止める。 */
    static void requirePassed(MigratorEvidence evidence, MigratorExit exit, String what) throws MigratorException {
        List<MigratorEvidence.Check> failed = evidence.failedChecks();
        if (failed.isEmpty()) {
            return;
        }
        for (MigratorEvidence.Check check : failed) {
            log.error("不合格 [{}] {} — 実測: {}{}", check.group(), check.title(), check.observed(),
                    check.fix() == null ? "" : " — 直し方: " + check.fix());
        }
        throw new MigratorException(exit, what + "（不合格 " + failed.size() + " 件: "
                + String.join("、", failed.stream().map(MigratorEvidence.Check::title).toList()) + "）");
    }

    private static MigratorException unreadable(String what, Exception failure) {
        return new MigratorException(MigratorExit.TARGET_MISMATCH,
                "「" + what + "」を確かめられません（" + SafeFailure.describe(failure) + "）。DB の利用者の権限と接続を確かめてください");
    }
}
