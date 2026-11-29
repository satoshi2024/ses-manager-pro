package com.ses.migrator;

import com.ses.config.ProductionSchemaVersionGuard;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * 業務の DB の事後の確認（全て読取りだけ）。適用の記録と製品の JAR の一致、schema の形、初期の data、権限、trigger の所有者、公開されている
 * 初期の password や開発用の data が無いことを確かめる。1つでも違えば {@link MigratorExit#VERIFICATION_FAILED}。
 */
final class SchemaVerification {

    static final String RECORDS = "適用の記録";
    static final String CONTENT = "schema の内容";
    static final String USERS = "利用者";
    static final String TRIGGERS = "trigger";

    /** BCrypt の形でない password（平文・他の形式）を持つ利用者の数。 */
    static final String UNHASHED_PASSWORD_SQL = "SELECT COUNT(*) FROM sys_user WHERE NOT REGEXP_LIKE(password, "
            + "'^[$]2[aby][$](1[0-9]|2[0-9]|3[01])[$][./A-Za-z0-9]{53}$', 'c')";
    /** 開発用の見本の data の変更（本番の製品には入っていない）の数。 */
    static final String DEVELOPMENT_SEED_SQL = "SELECT COUNT(*) FROM flyway_schema_history WHERE script LIKE '%seed\\_r3\\_%'";
    /** 変更に使う利用者の外が所有する trigger の数。 */
    static final String FOREIGN_DEFINER_SQL = "SELECT COUNT(*) FROM information_schema.triggers "
            + "WHERE trigger_schema = DATABASE() AND definer <> CURRENT_USER()";

    private static final Logger log = LoggerFactory.getLogger(SchemaVerification.class);

    private final JdbcTarget target;
    private final String user;
    private final String password;
    private final MigratorEvidence evidence;

    SchemaVerification(JdbcTarget target, String user, String password, MigratorEvidence evidence) {
        this.target = target;
        this.user = user;
        this.password = password;
        this.evidence = evidence;
    }

    /**
     * @param app app 用の利用者（指定が無ければ {@code null}。自分の権限しか読めないため、その利用者で接続して確かめる）
     */
    void verify(MigrationMode mode, AppUser app) throws MigratorException {
        log.info("事後の確認を始めます（読取りだけ）");
        evidence.phase(MigratorEvidence.AFTER);
        Connection connection = null;
        try {
            connection = MigratorConnections.openReadOnly(target, user, password);
            DatabaseChecks checks = DatabaseChecks.open(connection, evidence);
            checks.target(target);
            checks.privileges(DatabasePrivileges.MIGRATOR, target);
            checks.server(ServerConditions.application(checks.values()));
            records(connection);
            items(connection, mode);
            scalar(connection, USERS, "全ての利用者の password が hash で保存されている", UNHASHED_PASSWORD_SQL);
            scalar(connection, USERS, "開発用の見本の data が入っていない", DEVELOPMENT_SEED_SQL);
            scalar(connection, TRIGGERS, "全ての trigger の所有者が、変更に使う利用者と同じ", FOREIGN_DEFINER_SQL);
            DatabaseChecks.Objects objects = checks.objects();
            evidence.schema("tables", objects.tables());
            evidence.schema("views", objects.views());
            evidence.schema("triggers", objects.triggers());
            evidence.schema("routines", objects.routines());
        } catch (SQLException | RuntimeException failure) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED,
                    "事後の確認を終えられません（" + SafeFailure.describe(failure) + "）");
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
        if (app != null) {
            application(app);
        }
        DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "事後の確認が期待と違います");
        log.info("事後の確認が全て合格しました（{} 項目）", evidence.passedChecks());
    }

    /** 適用の記録と製品の JAR の一致（app が起動の時に行う照合と、適用済みの内容の照合）。 */
    private void records(Connection connection) throws SQLException {
        Flyway inspection = FlywayJob.inspection(FlywayJob.APPLICATION, target, user, password);
        if (!DatabaseChecks.tableExists(connection, FlywayJob.historyTable(FlywayJob.APPLICATION))) {
            evidence.check(RECORDS, "適用の記録の表がある", false, "無い");
            return;
        }
        MigrationPlan plan = MigrationPlan.read(inspection, null);
        evidence.check(RECORDS, "適用の記録が製品の JAR の内容と一致し、未適用の変更が無い",
                plan.problems().isEmpty() && plan.pending().isEmpty(),
                plan.problems().isEmpty() ? "最新の版 " + plan.current() + "、未適用 " + plan.pending().size() + " 件"
                        : String.join("。", plan.problems()));
        boolean startable;
        String observed;
        try {
            observed = "最新の版 " + new ProductionSchemaVersionGuard(inspection.getConfiguration().getDataSource(),
                    FlywayJob.locations(FlywayJob.APPLICATION), false).verify();
            startable = true;
        } catch (IllegalStateException refused) {
            observed = "app の起動の時の照合に合わない";
            startable = false;
        }
        evidence.check(RECORDS, "app の起動の時の照合に合う", startable, observed);
        evidence.schema("latestVersion", plan.current());
    }

    private void items(Connection connection, MigrationMode mode) throws SQLException {
        Map<String, String> values = artifactValues();
        for (VerificationChecks.Item item : VerificationChecks.load()) {
            if (!item.appliesTo(mode)) {
                continue;
            }
            List<List<String>> actual;
            try {
                actual = MigratorConnections.rows(connection, item.sql());
            } catch (SQLException missing) {
                // 表が無い等。1つの項目の失敗で残りの確認を止めない
                evidence.check(CONTENT, item.title(), false, "読めない（" + SafeFailure.describe(missing) + "）");
                continue;
            }
            if (item.recordOnly()) {
                evidence.observe(CONTENT, item.title(), item.observed(actual));
            } else {
                evidence.check(CONTENT, item.title(), item.matches(actual, values), item.observed(actual));
            }
        }
    }

    /** 製品の JAR の最新の版と件数（期待の値に使う）。 */
    private Map<String, String> artifactValues() {
        List<MigrationVersion> versions = Arrays.stream(
                        FlywayJob.inspection(FlywayJob.APPLICATION, target, user, password).info().all())
                .filter(info -> info.getVersion() != null && info.getState().isResolved())
                .map(info -> info.getVersion()).distinct().sorted().toList();
        return Map.of("latest", versions.isEmpty() ? "" : versions.get(versions.size() - 1).getVersion(),
                "versioned", String.valueOf(versions.size()));
    }

    private void scalar(Connection connection, String group, String title, String sql) {
        try {
            long count = MigratorConnections.count(connection, sql);
            evidence.check(group, title, count == 0, "該当 " + count + " 件");
        } catch (SQLException missing) {
            evidence.check(group, title, false, "読めない（" + SafeFailure.describe(missing) + "）");
        }
    }

    private void application(AppUser app) throws MigratorException {
        String title = "app 用の利用者の権限が、決めた " + DatabasePrivileges.APPLICATION.size() + " の権限とちょうど同じ";
        Connection connection;
        try {
            connection = MigratorConnections.openReadOnly(target, app.name(), app.password());
        } catch (MigratorException refused) {
            evidence.check(DatabaseChecks.PRIVILEGES, title, false, refused.getMessage(), "app 用の利用者の名前と password を確かめてください");
            return;
        }
        try {
            // 別の利用者の接続なので、server の記録は上書きせず、権限だけを確かめる
            DatabaseChecks.open(connection, evidence).privileges(DatabasePrivileges.APPLICATION, target, title);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }
    }

    /** app 用の DB の利用者（{@code --app-user} と {@link MigratorEnvironment#APP_PASSWORD}）。 */
    record AppUser(String name, String password) {

        static final String OPTION = "app-user";

        /** どちらも無ければ {@code null}。片方だけは終了 code 2。 */
        static AppUser of(MigratorContext context, String migratorUser) throws MigratorException {
            String name = context.arguments().optional(OPTION);
            String password = context.environment().optional(MigratorEnvironment.APP_PASSWORD);
            if (name == null && password == null) {
                return null;
            }
            if (name == null || password == null) {
                throw new MigratorException(MigratorExit.USAGE, "app 用の利用者を確かめるには、--" + OPTION + "=<利用者名> と環境変数 "
                        + MigratorEnvironment.APP_PASSWORD + " の両方が必要です（確かめないなら両方を外します）");
            }
            if (!name.matches("[A-Za-z0-9_.-]{1,32}")) {
                throw new MigratorException(MigratorExit.USAGE, "--" + OPTION + " は DB の利用者名だけを書きます");
            }
            if (name.equals(migratorUser)) {
                throw new MigratorException(MigratorExit.USAGE, "app 用の利用者と、変更に使う利用者は分けてください");
            }
            return new AppUser(name, password);
        }

        @Override
        public String toString() {
            return "AppUser";
        }
    }
}
