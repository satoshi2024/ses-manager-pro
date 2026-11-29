package com.ses.migrator;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 保全の記録の DB（Journal。業務の DB とは別の DB instance）の作成・更新と事後の確認。業務の DB の命令とは、設定 file・履歴表・
 * 利用者の権限・server の条件が別で、初期管理者の password を受け付けない（環境変数が在れば拒む）。
 *
 * <p>URL の検査は業務の DB と同じ（{@link JdbcTarget}。「#」・複数の host・弱い TLS・許さない属性を拒む）。業務の DB と同じ instance への
 * 作成は、業務の DB の {@code server_uuid}（{@code migrate} の証拠に出る）を引数で受けて拒む。</p>
 */
final class JournalCommands {

    private static final Logger log = LoggerFactory.getLogger(JournalCommands.class);

    static final String APP_SERVER_UUID = "app-server-uuid";
    static final String CHECKS = "migrator/journal-verify-checks.sql";
    private static final String GROUP = "保全の記録の DB";
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    /** 業務の DB にしか無い表。 */
    private static final String APPLICATION_TABLES_SQL = "SELECT COUNT(*) FROM information_schema.tables "
            + "WHERE table_schema = DATABASE() AND table_name IN ('flyway_schema_history', 'sys_user', 't_engineer', 't_contract')";

    private JournalCommands() {
    }

    /** {@code journal migrate}。 */
    static final class Migrate implements MigratorCommand {

        @Override
        public String name() {
            return "journal migrate";
        }

        @Override
        public Set<String> options() {
            return Set.of(MigrationMode.OPTION, MigrationMode.FROM_VERSION, APP_SERVER_UUID);
        }

        @Override
        public Set<String> environment() {
            return MigratorEnvironment.CONNECTION;
        }

        @Override
        public String usage() {
            return "journal migrate --mode=fresh --app-server-uuid=<業務の DB の server_uuid>\n"
                    + "      業務の DB とは別の DB instance の空の schema に、保全の記録の DB を作り、事後の確認を行う\n"
                    + "  journal migrate --mode=upgrade --from-version=<今の版> --app-server-uuid=<業務の DB の server_uuid>\n"
                    + "      保全の記録の DB を、この製品の版へ更新し、事後の確認を行う";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigrationMode mode = MigrationMode.of(context.arguments());
            context.evidence().mode(mode.word());
            String fromVersion = mode.fromVersion(context.arguments());
            Access access = Access.of(context);

            MigrationRun.History before;
            Connection connection = null;
            try {
                connection = access.open();
                log.info("DB の条件を確かめます（読取りだけ）");
                DatabaseChecks checks = access.check(connection);
                if (mode == MigrationMode.FRESH) {
                    checks.empty();
                } else {
                    checks.upgradable(FlywayJob.JOURNAL, access.target, access.user, access.password, fromVersion);
                }
                DatabaseChecks.requirePassed(context.evidence(), MigratorExit.TARGET_MISMATCH,
                        "DB の変更の前の条件に合いません。何も変えていません");
                before = MigrationRun.History.read(connection, FlywayJob.historyTable(FlywayJob.JOURNAL));
            } catch (SQLException failure) {
                throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                        "DB の条件を確かめる接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
            } finally {
                MigratorConnections.closeQuietly(connection);
            }

            Flyway flyway = FlywayJob.migration(FlywayJob.JOURNAL, access.target, access.user, access.password, null);
            context.shutdown().beginChanges();
            log.info("DB の変更を始めます（終わるまで task を止めないでください）");
            boolean changed = new MigrationRun(access.target, access.user, access.password, FlywayJob.JOURNAL, mode,
                    context.evidence()).migrate(flyway, before);
            try {
                access.verify(mode);
            } catch (MigratorException failure) {
                throw MigrateCommand.verificationFailed(context.evidence(), changed, failure);
            }
            return "保全の記録の DB の変更と事後の確認が終わりました";
        }
    }

    /** {@code journal verify}。 */
    static final class Verify implements MigratorCommand {

        @Override
        public String name() {
            return "journal verify";
        }

        @Override
        public Set<String> options() {
            return Set.of(MigrationMode.OPTION, APP_SERVER_UUID);
        }

        @Override
        public Set<String> environment() {
            return MigratorEnvironment.CONNECTION;
        }

        @Override
        public String usage() {
            return "journal verify --mode=fresh|upgrade --app-server-uuid=<業務の DB の server_uuid>\n"
                    + "      保全の記録の DB の事後の確認だけを行う（fresh は記録を始める前、upgrade はそれ以外）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigrationMode mode = MigrationMode.of(context.arguments());
            context.evidence().mode(mode.word());
            Access.of(context).verify(mode);
            return "保全の記録の DB の事後の確認が全て合格しました";
        }
    }

    /** 検査済みの接続先と、共通の検査。 */
    private static final class Access {

        private final JdbcTarget target;
        private final String user;
        private final String password;
        private final String applicationUuid;
        private final MigratorEvidence evidence;

        private Access(JdbcTarget target, String user, String password, String applicationUuid, MigratorEvidence evidence) {
            this.target = target;
            this.user = user;
            this.password = password;
            this.applicationUuid = applicationUuid;
            this.evidence = evidence;
        }

        static Access of(MigratorContext context) throws MigratorException {
            MigratorEnvironment environment = context.environment();
            String uuid = context.arguments().required(APP_SERVER_UUID);
            if (!UUID.matcher(uuid).matches()) {
                throw new MigratorException(MigratorExit.USAGE, "--" + APP_SERVER_UUID
                        + " は、業務の DB の migrate か verify の証拠に出る server.serverUuid の値です");
            }
            JdbcTarget target = JdbcTarget.parse(environment.required(MigratorEnvironment.URL),
                    environment.required(MigratorEnvironment.EXPECTED_HOST), environment.required(MigratorEnvironment.EXPECTED_SCHEMA));
            context.redactor().register(target.trustStorePassword());
            return new Access(target, environment.required(MigratorEnvironment.USER),
                    environment.required(MigratorEnvironment.PASSWORD), uuid, context.evidence());
        }

        Connection open() throws MigratorException {
            return MigratorConnections.openReadOnly(target, user, password);
        }

        /** 対象・権限・server の条件（変更の前と事後で同じ）。 */
        DatabaseChecks check(Connection connection) throws MigratorException {
            DatabaseChecks checks = DatabaseChecks.open(connection, evidence);
            checks.target(target);
            evidence.check(GROUP, "業務の DB とは別の DB instance", separate(checks.serverUuid()),
                    separate(checks.serverUuid()) ? "server_uuid が異なる" : "server_uuid が業務の DB と同じ",
                    "保全の記録は、業務の DB とは別の DB instance に作ってください");
            try {
                long application = MigratorConnections.count(connection, APPLICATION_TABLES_SQL);
                evidence.check(GROUP, "schema に業務の表が無い", application == 0, "業務の表 " + application + " 件",
                        "業務の DB の schema を指定していないか、接続先を確かめてください");
            } catch (SQLException failure) {
                evidence.check(GROUP, "schema に業務の表が無い", false, "読めない（" + SafeFailure.describe(failure) + "）",
                        "DB の利用者の権限を確かめてください");
            }
            checks.privileges(DatabasePrivileges.JOURNAL_MIGRATOR, target);
            checks.server(ServerConditions.journal(checks.values()));
            return checks;
        }

        private boolean separate(String serverUuid) {
            return serverUuid != null && !serverUuid.isBlank() && !serverUuid.equalsIgnoreCase(applicationUuid);
        }

        void verify(MigrationMode mode) throws MigratorException {
            log.info("事後の確認を始めます（読取りだけ）");
            evidence.phase(MigratorEvidence.AFTER);
            Connection connection = null;
            try {
                connection = open();
                DatabaseChecks checks = check(connection);
                if (!DatabaseChecks.tableExists(connection, FlywayJob.historyTable(FlywayJob.JOURNAL))) {
                    evidence.check(SchemaVerification.RECORDS, "適用の記録の表がある", false, "無い");
                } else {
                    MigrationPlan plan = MigrationPlan.read(FlywayJob.inspection(FlywayJob.JOURNAL, target, user, password), null);
                    evidence.check(SchemaVerification.RECORDS, "適用の記録が製品の JAR の内容と一致し、未適用の変更が無い",
                            plan.problems().isEmpty() && plan.pending().isEmpty(),
                            plan.problems().isEmpty() ? "最新の版 " + plan.current() + "、未適用 " + plan.pending().size() + " 件"
                                    : String.join("。", plan.problems()));
                    evidence.schema("latestVersion", plan.current());
                }
                VerificationChecks.run(connection, VerificationChecks.load(CHECKS), mode, Map.of(), evidence, GROUP);
                DatabaseChecks.Objects objects = checks.objects();
                evidence.schema("tables", objects.tables());
                evidence.schema("views", objects.views());
                evidence.schema("triggers", objects.triggers());
                evidence.schema("routines", objects.routines());
                evidence.check(GROUP, "表の外の物（view・trigger・routine・event）が無い", objects.total() == objects.tables(),
                        objects.describe());
            } catch (SQLException | RuntimeException failure) {
                throw new MigratorException(MigratorExit.VERIFICATION_FAILED,
                        "事後の確認を終えられません（" + SafeFailure.describe(failure) + "）");
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "事後の確認が期待と違います");
            log.info("事後の確認が全て合格しました");
        }
    }

    static List<MigratorCommand> all() {
        return List.of(new Migrate(), new Verify());
    }
}
