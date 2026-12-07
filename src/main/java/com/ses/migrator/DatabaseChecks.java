package com.ses.migrator;

import com.ses.backup.quiesce.BackupQuiesceRunningInstances;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 変更の前の検査と、事後の確認の共通の部分（全て読取りだけ）。結果を証拠へ書き、1つでも不合格なら変更を始めない。途中の不合格で止めず、
 * 全てを調べてから {@link #requirePassed} で止める（企業の IT が1回の実行で直す点を全て知れるようにする）。
 */
final class DatabaseChecks {

    static final String TARGET = "対象の DB";
    static final String PRIVILEGES = "DB の利用者";
    static final String SERVER = "DB の設定";
    static final String SHAPE = "schema の状態";
    static final String STOPPED = "app の停止";
    static final String LOCK = "他の作業";

    /** app の instance が止まったと見なす、最後の生存の記録からの秒数（backup の静止と同じ）。 */
    static final int APP_DEAD_SECONDS = BackupQuiesceRunningInstances.DEAD_SECONDS;

    private static final Logger log = LoggerFactory.getLogger(DatabaseChecks.class);
    private static final int MAX_TITLES = 10;
    /** 作り直しを案内する前に、状態と lock をもう一度確かめるまでの時間。 */
    private static final long SETTLE_MILLIS = 5_000;
    /** 接続先・権限・server の設定・lock と、変更の状態（{@link #applied} が自分で案内する）の検査。schema の内容ではない。 */
    private static final Set<String> NOT_CONTENT = Set.of(TARGET, PRIVILEGES, SERVER, LOCK, STOPPED, SHAPE);
    private static final String UNLOCKED_TITLE = "DB の変更を止めている他の作業が無い";

    private final Connection connection;
    private final DatabaseKind kind;
    private final MigratorEvidence evidence;
    private final Map<String, String> values;
    /** 記録と製品の JAR の照合の読み方（印がある時だけ読む）。 */
    private JdbcTarget planTarget;
    private String planUser;
    private String planPassword;
    /** {@link #facts} を読んだ時に、他の作業が変更の lock を持っていたか。 */
    private boolean busy;

    private DatabaseChecks(Connection connection, DatabaseKind kind, MigratorEvidence evidence, Map<String, String> values) {
        this.connection = connection;
        this.kind = kind;
        this.evidence = evidence;
        this.values = values;
    }

    /** server の設定を読み、証拠に server の記録を書く。 */
    static DatabaseChecks open(Connection connection, DatabaseKind kind, MigratorEvidence evidence) throws MigratorException {
        try {
            Map<String, String> values = ServerConditions.read(connection);
            evidence.server("version", values.get("version"));
            evidence.server("serverUuid", values.get("server_uuid"));
            evidence.server("hostname", values.get("hostname"));
            evidence.server("timeZone", values.get("time_zone"));
            return new DatabaseChecks(connection, kind, evidence, values);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SERVER, failure);
        }
    }

    /** server の値。 */
    Map<String, String> values() {
        return values;
    }

    String serverUuid() {
        return values.get("server_uuid");
    }

    /** 対象・権限・server の設定（変更の前と事後で同じ）。 */
    void environment(JdbcTarget target) throws MigratorException {
        String database = values.get("database");
        evidence.check(TARGET, "接続した schema が期待した schema と同じ", target.schema().equals(database),
                database.isEmpty() ? "（schema が選ばれていない）" : database, "接続先と期待の値を確かめてください");
        privileges(connection, kind.privileges(), target, "変更に使う利用者の権限が、決めた " + kind.privileges().size()
                + " の権限とちょうど同じ", values, evidence);
        ServerConditions.of(kind, values)
                .forEach(finding -> evidence.check(SERVER, finding.title(), finding.ok(), finding.observed(), finding.fix()));
        ServerConditions.observations(values)
                .forEach(observation -> evidence.observe(SERVER, observation.title(), observation.observed()));
    }

    /**
     * app 用の利用者で接続し、権限を確かめる（自分の権限しか読めないため、その利用者で接続する）。接続できない・権限が違えば不合格。
     */
    static void applicationUser(SchemaVerification.AppUser app, JdbcTarget target, MigratorEvidence evidence) throws MigratorException {
        login(app.name(), app.password(), DatabasePrivileges.APPLICATION, target, "app 用の利用者の権限が、決めた "
                + DatabasePrivileges.APPLICATION.size() + " の権限とちょうど同じ", "app 用の利用者の名前と password を確かめてください", evidence);
    }

    /** その利用者で接続できることと、権限が期待とちょうど同じことを確かめる。 */
    static void login(String user, String password, Set<String> expected, JdbcTarget target, String title, String fix,
                      MigratorEvidence evidence) throws MigratorException {
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            privileges(connection, expected, target, title, ServerConditions.read(connection), evidence);
        } catch (MigratorException refused) {
            evidence.check(PRIVILEGES, title, false, refused.getMessage(), fix);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(PRIVILEGES, failure);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /** 表の単位の権限だけを持つ利用者（保全の記録の DB の app 用の利用者）で接続でき、表ごとの権限が期待とちょうど同じことを確かめる。 */
    static void tableLogin(String user, String password, Map<String, Set<String>> expected, JdbcTarget target, String title, String fix,
                           MigratorEvidence evidence) throws MigratorException {
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            Map<String, String> values = ServerConditions.read(connection);
            List<String> grants = MigratorConnections.rows(connection, "SHOW GRANTS").stream().map(row -> row.get(0)).toList();
            List<String> problems = DatabasePrivileges.tableProblems(expected, target.schema(), grants, values.get("current_user"),
                    values.get("current_role"), values.get("mandatory_roles"));
            evidence.check(PRIVILEGES, title, problems.isEmpty(), problems.isEmpty() ? "一致（表 " + expected.size() + "）" : String.join("。", problems), fix);
        } catch (MigratorException refused) {
            evidence.check(PRIVILEGES, title, false, refused.getMessage(), fix);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(PRIVILEGES, failure);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    private static void privileges(Connection connection, Set<String> expected, JdbcTarget target, String title,
                                   Map<String, String> values, MigratorEvidence evidence) throws MigratorException {
        try {
            List<String> grants = MigratorConnections.rows(connection, "SHOW GRANTS").stream().map(row -> row.get(0)).toList();
            List<String> problems = DatabasePrivileges.problems(expected, target.schema(), grants, values.get("current_user"),
                    values.get("current_role"), values.get("mandatory_roles"));
            evidence.check(PRIVILEGES, title, problems.isEmpty(),
                    problems.isEmpty() ? "一致（" + expected.size() + "）" : String.join("。", problems),
                    "DB の管理者が GRANT と REVOKE で直してください。利用者は削除・作り直し・改名しないでください（trigger の所有者がいなくなり、"
                            + "業務の書込みが失敗します）");
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(PRIVILEGES, failure);
        }
    }

    /**
     * schema の今の状態。変更の lock が空いているかを、読む前と後に確かめる（他の作業が動いている間に読んだ途中の状態を「終わっていない」と
     * 見なして、動いている作業の schema の削除や復元を案内しないため。{@link #settled} が止める）。
     */
    SchemaFacts facts() throws MigratorException {
        try {
            boolean freeBefore = lockFree();
            SchemaFacts facts = SchemaFacts.read(connection, kind);
            busy = !freeBefore || !lockFree();
            return facts;
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
    }

    /** {@code fresh}: 何も無い schema か。何かある時は、その状態に合う案内だけを出す。 */
    void empty(JdbcTarget target, String user, String password) throws MigratorException {
        plan(target, user, password);
        SchemaFacts facts = facts();
        SchemaSituation situation = settled(facts, SchemaSituation.fresh(facts, plan(facts)));
        if (situation.recreateSchema()) {
            // 別の task が今始めたところ（履歴表を作り、lock を取る直前）を「終わらなかった作成」と見ない
            facts = factsAgain();
            situation = settled(facts, SchemaSituation.fresh(facts, plan(facts)));
        }
        evidence.check(SHAPE, "schema に何も無い（" + kind.seen() + " が 0）", situation.ok(), situation.observed(), situation.fix());
        unseen();
        guide(situation);
    }

    /** 前の変更が終わっているか（{@code upgrade} の前）。今の状態を返す。 */
    SchemaFacts finished(JdbcTarget target, String user, String password) throws MigratorException {
        plan(target, user, password);
        SchemaFacts facts = facts();
        SchemaSituation situation = settled(facts, SchemaSituation.upgrade(facts, plan(facts)));
        evidence.check(SHAPE, "前の DB の変更が終わっている", situation.ok(), situation.observed(), situation.fix());
        guide(situation);
        markable(facts);
        return facts;
    }

    /** 作業の印を書けるか（適用の記録の表の comment が長すぎると書けない）。変更の直前ではなく、ここで見つける。 */
    private void markable(SchemaFacts facts) throws MigratorException {
        if (!facts.historyTable()) {
            return;
        }
        try {
            String comment = MigrationMark.read(connection, kind.historyTable());
            boolean fits = MigrationMark.fits(comment);
            evidence.check(SHAPE, "適用の記録の表の comment に、作業の印を書ける長さの余裕がある", fits,
                    (comment == null ? 0 : comment.length()) + " 文字", "DB の管理者が、適用の記録の表の comment を 1,850 文字以内に短くしてください");
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
    }

    private void plan(JdbcTarget target, String user, String password) {
        planTarget = target;
        planUser = user;
        planPassword = password;
    }

    /** 記録と製品の JAR の照合（前の変更の印がある時だけ要る。無ければ {@code null}）。 */
    private MigrationPlan plan(SchemaFacts facts) throws MigratorException {
        if (facts.mark() == null) {
            return null;
        }
        try {
            return MigrationPlan.read(FlywayJob.inspection(kind, planTarget, planUser, planPassword), null);
        } catch (RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
    }

    /**
     * 途中の印のまま版のある変更が最後まで記録された DB で、事後の確認の内容（接続先・権限・server の設定の外）が不合格の時: 残りの変更が途中で
     * 切れている。「確認を合格させる」ではなく、作り直し（初回）か続き（更新）を案内する。
     */
    void interruptedIfContentFailed(SchemaSituation applied, SchemaFacts facts, MigrationPlan plan) throws MigratorException {
        SchemaSituation situation = interruption(applied, evidence.failedChecks(), facts, plan);
        if (situation == null) {
            return;
        }
        SchemaSituation settled = settled(facts, situation);
        if (settled.recreateSchema()) {
            SchemaFacts again = factsAgain();
            settled = settled(again, SchemaSituation.interrupted(again, plan, situation.observed()));
        }
        guide(settled);
    }

    /**
     * 確認の内容の不合格から「途中で切れている」の案内を作る（作らなければ {@code null}）。
     *
     * @param applied 変更の状態の判定（{@link #applied}）。<b>不合格なら、その案内（別の版の image・確認の形の違い・未適用・途中）を覆わない</b>
     */
    static SchemaSituation interruption(SchemaSituation applied, List<MigratorEvidence.Check> failed, SchemaFacts facts, MigrationPlan plan) {
        boolean applying = facts.mark() != null && facts.mark().state() == MigrationMark.State.APPLYING;
        if (!applied.ok() || !applying || failed.stream().allMatch(check -> NOT_CONTENT.contains(check.group()))) {
            return null;
        }
        return SchemaSituation.interrupted(facts, plan, "作業の印 " + facts.mark().label());
    }

    /** 事後の確認: 変更が途中で終わっておらず、この製品の版まで適用されているか（確認だけが残っている時は、この確認で終わらせるので合格）。 */
    SchemaSituation applied(SchemaFacts facts, MigrationMode mode, MigrationPlan plan) throws MigratorException {
        SchemaFacts current = facts;
        SchemaSituation situation = settled(current, SchemaSituation.verify(current, mode, plan));
        if (situation.recreateSchema()) {
            current = factsAgain();
            situation = settled(current, SchemaSituation.verify(current, mode, plan));
        }
        evidence.check(SHAPE, "DB の変更が途中で終わっておらず、この製品の版まで適用されている", situation.ok(), situation.observed(), situation.fix());
        guide(situation);
        return situation;
    }

    private SchemaFacts factsAgain() throws MigratorException {
        settle();
        return facts();
    }

    static void settle() {
        try {
            Thread.sleep(SETTLE_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** 製品の JAR の最新の版（この変更で最後に適用する版）。 */
    String latest(JdbcTarget target, String user, String password) throws MigratorException {
        String latest;
        try {
            latest = MigrationPlan.latest(FlywayJob.inspection(kind, target, user, password));
        } catch (RuntimeException failure) {
            throw unreadable(SHAPE, failure);
        }
        if (latest == null) {
            throw new MigratorException(MigratorExit.TARGET_MISMATCH, "製品の JAR に変更がありません（JAR が壊れています）。何も変えていません");
        }
        return latest;
    }

    /** 見る権限が無い物は、合格とも 0 件とも書かない。 */
    void unseen() {
        evidence.observe(SHAPE, "確かめていない物", kind.unseen() + "（この利用者には見る権限が無い。DB の管理者の接続で確かめる）");
    }

    /** 他の作業が動いている時の途中の状態では、何も案内せず、合格とも「続けてよい」ともせずに止める。 */
    private SchemaSituation settled(SchemaFacts facts, SchemaSituation situation) throws MigratorException {
        boolean changing = facts.mark() != null && facts.mark().state() == MigrationMark.State.APPLYING;
        if (busy && (changing || !situation.ok())) {
            throw locked();
        }
        return situation;
    }

    /** 状態に合う「次にすること」を、通常の案内（直して実行し直す）の代わりに出す。 */
    private void guide(SchemaSituation situation) {
        if (!situation.ok()) {
            evidence.recovery(false, situation.recreateSchema(), situation.rerunAsIs(), situation.fix());
        }
    }

    /** 表が在るか（名前は code の定数だけを渡す）。 */
    static boolean tableExists(Connection connection, String table) throws SQLException {
        return MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = '" + table + "'") > 0;
    }

    /** {@code upgrade}: 履歴表があり、記録と製品の JAR が続きの関係にあるか。 */
    void upgradable(JdbcTarget target, String user, String password, String fromVersion) throws MigratorException {
        try {
            if (!tableExists(connection, kind.historyTable())) {
                evidence.check(SHAPE, "適用の記録の表がある", false, "無い",
                        "更新は、初回の作成を終えた schema にだけ行います。接続先を確かめてください（初回なら --mode=fresh）");
                return;
            }
            MigrationPlan plan = MigrationPlan.read(FlywayJob.inspection(kind, target, user, password), fromVersion);
            evidence.check(SHAPE, "適用の記録が成功だけで、--from-version と一致し、これから適用する変更が続きだけ",
                    plan.problems().isEmpty(),
                    plan.problems().isEmpty() ? "今の版 " + plan.current() + "、適用後の版 " + plan.latest() + "、適用する変更 "
                            + plan.pending().size() + " 件" : String.join("。", plan.problems()),
                    "配備の記録と、今使っている製品の版を確かめてください。記録の表を手で直さず、--from-version を DB に合わせて書き換えて続けないでください");
            if (!plan.problems().isEmpty() && !evidence.hasRecovery()) {
                evidence.recovery(false, false, false, "この実行では DB を変えていません。--from-version を DB に合わせて書き換えて続けず、前の更新の証拠と"
                        + "配備の記録を確かめてください。前の更新が途中で切れていれば、作業の前に取った snapshot から戻します");
            }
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
            if (!tableExists(connection, BackupQuiesceRunningInstances.TABLE)) {
                evidence.check(STOPPED, title, false, "instance の記録の表が無く、確かめられない", fix);
                return;
            }
            long running = runningApplications(connection);
            evidence.check(STOPPED, title, running == 0, "動いている、または止まったと確かめられない instance " + running + " 件", fix);
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(STOPPED, failure);
        }
    }

    static long runningApplications(Connection connection) throws SQLException {
        return MigratorConnections.count(connection, BackupQuiesceRunningInstances.COUNT_SQL);
    }

    /**
     * 変更を止めている他の作業（backup の静止、別の migrator）が無いか。読むだけで lock は取らない（取るのは変更の直前）。
     */
    void unlocked() throws MigratorException {
        try {
            if (!lockFree()) {
                throw locked();
            }
            evidence.check(LOCK, UNLOCKED_TITLE, true, "無い");
        } catch (SQLException | RuntimeException failure) {
            throw unreadable(LOCK, failure);
        }
    }

    private boolean lockFree() throws SQLException {
        return MigratorConnections.count(connection, "SELECT IS_FREE_LOCK('" + kind.lockName() + "')") == 1;
    }

    private MigratorException locked() {
        evidence.check(LOCK, UNLOCKED_TITLE, false, "他の作業が lock を持っている",
                "backup か、別の DB の変更の作業が終わってから、その結果を確かめてください");
        evidence.recovery(false, false, false, MigratorEvidence.OTHERS);
        return new MigratorException(MigratorExit.LOCKED, "backup か別の DB の変更の作業が動いています。終わってから、その結果を確かめてください");
    }

    /** ここまでの検査に不合格があれば止める（直し方は検査の行に出ている）。 */
    static void requirePassed(MigratorEvidence evidence, MigratorExit exit, String what) throws MigratorException {
        List<MigratorEvidence.Check> failed = evidence.failedChecks();
        if (failed.isEmpty()) {
            return;
        }
        for (MigratorEvidence.Check check : failed) {
            log.error("不合格 [{}] {} — 実測: {}{}", check.group(), check.title(), check.observed(),
                    check.fix() == null ? "" : " — 直し方: " + check.fix());
        }
        throw new MigratorException(exit, what + "（不合格 " + failed.size() + " 件: " + String.join("、",
                failed.stream().limit(MAX_TITLES).map(MigratorEvidence.Check::title).toList())
                + (failed.size() > MAX_TITLES ? " ほか" : "") + "）");
    }

    static MigratorException unreadable(String what, Exception failure) {
        return new MigratorException(MigratorExit.TARGET_MISMATCH,
                "「" + what + "」を確かめられません（" + SafeFailure.describe(failure) + "）。DB の利用者の権限と接続を確かめてください");
    }
}
