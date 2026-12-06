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
 * <p>URL の検査は業務の DB と同じ（{@link JdbcTarget}）。業務の DB と同じ instance への作成は、業務の DB の host と {@code server_uuid}
 * （{@code migrate} の証拠に出る）を引数で受けて拒む。{@code server_uuid} は snapshot から戻すと変わるため、host も比べる。</p>
 *
 * <p>Journal は保全の正本なので、更新の失敗で snapshot から戻すと、snapshot の後の記録を失う。更新の前・直前・失敗の後に記録の数を読み、
 * 作業の間に増えていない（app が止まっている）ことを確かめる。</p>
 */
final class JournalCommands {

    private static final Logger log = LoggerFactory.getLogger(JournalCommands.class);
    private static final DatabaseKind KIND = DatabaseKind.JOURNAL;

    static final String APP_SERVER_UUID = "app-server-uuid";
    static final String APP_DB_HOST = "app-db-host";
    static final String CHECKS = "migrator/journal-verify-checks.sql";
    private static final String GROUP = "保全の記録の DB";
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    /** 業務の DB にしか無い表。 */
    private static final String APPLICATION_TABLES_SQL = "SELECT COUNT(*) FROM information_schema.tables "
            + "WHERE table_schema = DATABASE() AND table_name IN ('flyway_schema_history', 'sys_user', 't_engineer', 't_contract')";
    private static final String TARGET_USAGE = "--expect-host=<保全の記録の DB の host> --expect-schema=<schema> "
            + "--app-db-host=<業務の DB の host> --app-server-uuid=<業務の DB の server_uuid>";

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
            return Set.of(MigrationMode.OPTION, MigrationMode.FROM_VERSION, JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA,
                    APP_DB_HOST, APP_SERVER_UUID);
        }

        @Override
        public Set<String> environment() {
            return MigratorEnvironment.CONNECTION;
        }

        @Override
        public String usage() {
            return "journal migrate --mode=fresh " + TARGET_USAGE + "\n"
                    + "      業務の DB とは別の DB instance の空の schema に、保全の記録の DB を作り、事後の確認を行う\n"
                    + "  journal migrate --mode=upgrade --from-version=<今の版> " + TARGET_USAGE + "\n"
                    + "      保全の記録の DB を更新し、事後の確認を行う（始める前に app の全ての task を止め、snapshot を取る）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            MigrationMode mode = MigrationMode.of(context.arguments());
            evidence.mode(mode.word());
            String fromVersion = mode.fromVersion(context.arguments());
            Access access = Access.of(context);

            MigrationRun.History before;
            MigrationMark markBefore = null;
            MigrationMode scope = mode;
            String latest;
            JournalRecords records = null;
            Connection connection = null;
            try {
                connection = access.open();
                log.info("DB の条件を確かめます（読取りだけ）");
                DatabaseChecks checks = access.check(connection);
                if (mode == MigrationMode.FRESH) {
                    checks.empty(access.target, access.user, access.password);
                } else {
                    SchemaFacts facts = checks.finished(access.target, access.user, access.password);
                    markBefore = facts.mark();
                    scope = SchemaSituation.scope(facts, mode);
                    checks.upgradable(access.target, access.user, access.password, fromVersion);
                }
                DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "DB の変更の前の条件に合いません。何も変えていません");
                checks.unlocked();
                before = MigrationRun.History.read(connection, KIND.historyTable());
                latest = checks.latest(access.target, access.user, access.password);
                if (mode == MigrationMode.UPGRADE) {
                    records = records(connection);
                    evidence.schema("journalBefore", records.toMap());
                }
            } catch (SQLException failure) {
                throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                        "DB の条件を確かめる接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
            } finally {
                MigratorConnections.closeQuietly(connection);
            }

            JournalRecords expected = records;
            MigrationGate gate = GateSteps.gate(access.target, access.user, access.password, KIND, mode, scope, fromVersion, latest, before,
                    markBefore, context.shutdown(), readOnly -> {
                        if (expected != null && !expected.equals(records(readOnly))) {
                            throw new MigratorException(MigratorExit.TARGET_MISMATCH, "検査の後、変更を始める前に、保全の記録が増えました。app が動いています。"
                                    + "全ての task を止め、snapshot を取り直してから実行し直してください。この実行では何も変えていません");
                        }
                    });
            Flyway flyway = FlywayJob.migration(KIND, access.target, access.user, access.password, null, gate);
            try (MigratorLock lock = MigratorLock.acquire(access.target, access.user, access.password, KIND.lockName())) {
                context.shutdown().beginChanges();
                log.info("DB の変更を始めます（終わるまで task を止めないでください）");
                MigrationRun.Probe probe = MigrationRun.Probe.of(access.target, access.user, access.password, KIND, lock.connectionId());
                new MigrationRun(probe, KIND, mode, scope, evidence).migrate(flyway, before, markBefore, gate);
            } catch (MigratorException failure) {
                if (mode == MigrationMode.UPGRADE) {
                    access.recordsAfter();
                }
                throw failure;
            }
            try {
                access.verify(scope);
            } catch (MigratorException failure) {
                throw MigrateCommand.verificationFailed(evidence, gate, KIND, scope, failure);
            } catch (RuntimeException | Error failure) {
                throw MigrateCommand.verificationFailed(evidence, gate, KIND, scope, MigrateCommand.unexpected(failure));
            }
            return "保全の記録の DB の変更と事後の確認が終わりました";
        }

        /** 保全の記録の数。読めないのは接続が切れた時だけではない（表・列が想定と違う）ので、分けて言う。 */
        private static JournalRecords records(Connection connection) throws MigratorException {
            try {
                return JournalRecords.read(connection);
            } catch (SQLException failure) {
                throw new MigratorException(MigratorExit.TARGET_MISMATCH, "保全の記録の数を読めません（" + SafeFailure.describe(failure)
                        + "）。何も変えていません。この schema を削除せず、証拠の行を製品の提供元へ送ってください");
            }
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
            return Set.of(MigrationMode.OPTION, JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA, APP_DB_HOST, APP_SERVER_UUID);
        }

        @Override
        public Set<String> environment() {
            return MigratorEnvironment.CONNECTION;
        }

        @Override
        public String usage() {
            return "journal verify --mode=fresh|upgrade " + TARGET_USAGE + "\n"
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
            JdbcTarget target = JdbcTarget.of(context);
            String uuid = applicationServer(context, target);
            return new Access(target, environment.required(MigratorEnvironment.USER),
                    environment.requiredPassword(MigratorEnvironment.PASSWORD), uuid, context.evidence());
        }

        Connection open() throws MigratorException {
            return MigratorConnections.openReadOnly(target, user, password);
        }

        /** 対象・権限・server の条件（変更の前と事後で同じ）。 */
        DatabaseChecks check(Connection connection) throws MigratorException {
            DatabaseChecks checks = DatabaseChecks.open(connection, KIND, evidence);
            separate(checks.serverUuid(), applicationUuid, evidence);
            try {
                long application = MigratorConnections.count(connection, APPLICATION_TABLES_SQL);
                evidence.check(DatabaseChecks.TARGET, "schema に業務の表が無い", application == 0, "業務の表 " + application + " 件",
                        "業務の DB の schema を指定していないか、接続先を確かめてください");
            } catch (SQLException failure) {
                evidence.check(DatabaseChecks.TARGET, "schema に業務の表が無い", false, "読めない（" + SafeFailure.describe(failure) + "）",
                        "DB の利用者の権限を確かめてください");
            }
            checks.environment(target);
            return checks;
        }

        /** 失敗の後の、保全の記録の数（戻す前に、snapshot の後に増えていないことを確かめるため）。 */
        void recordsAfter() {
            Connection connection = null;
            try {
                connection = open();
                evidence.schema("journalAfter", JournalRecords.read(connection).toMap());
            } catch (MigratorException | SQLException | RuntimeException unreadable) {
                evidence.schema("journalAfter", null);
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
        }

        void verify(MigrationMode mode) throws MigratorException {
            log.info("事後の確認を始めます（合格した時に作業の印を消すほかは、読取りだけ）");
            evidence.phase(MigratorEvidence.AFTER);
            MigrationMark marked = null;
            Connection connection = null;
            try {
                connection = open();
                DatabaseChecks checks = check(connection);
                SchemaFacts facts = checks.facts();
                MigrationPlan plan = facts.historyTable() ? MigrationPlan.read(FlywayJob.inspection(KIND, target, user, password), null) : null;
                SchemaSituation applied = checks.applied(facts, mode, plan);
                marked = facts.mark();
                if (plan == null) {
                    evidence.check(SchemaVerification.RECORDS, "適用の記録の表がある", false, "無い");
                } else {
                    evidence.check(SchemaVerification.RECORDS, "適用の記録が製品の JAR の内容と一致し、未適用の変更が無い",
                            plan.problems().isEmpty() && plan.pending().isEmpty(),
                            plan.problems().isEmpty() ? "最新の版 " + plan.current() + "、未適用 " + plan.pending().size() + " 件"
                                    : String.join("。", plan.problems()));
                    evidence.schema("latestVersion", plan.current());
                }
                VerificationChecks.run(connection, VerificationChecks.load(CHECKS), mode, Map.of(), evidence, GROUP);
                SchemaFacts.Objects objects = facts.objects();
                evidence.schema("tables", objects.tables());
                evidence.schema("views", objects.views());
                evidence.check(GROUP, "表の外の、見える物（view）が無い", objects.views() == 0, objects.describe());
                // 決めた権限では trigger・routine・event が見えない。0 件とも合格とも書かない
                checks.unseen();
                checks.interruptedIfContentFailed(applied, facts, plan);
            } catch (RuntimeException failure) {
                throw new MigratorException(MigratorExit.VERIFICATION_FAILED,
                        "事後の確認を終えられません（" + SafeFailure.describe(failure) + "）");
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "事後の確認が期待と違います");
            if (marked != null) {
                MigrationMark.clear(target, user, password, KIND, marked);
            }
            log.info("事後の確認が全て合格しました（{} 項目）", evidence.passedChecks());
        }
    }

    /** 業務の DB の host と {@code server_uuid} の引数を読み、host が同じなら接続せずに拒む。{@code server_uuid} を返す。 */
    static String applicationServer(MigratorContext context, JdbcTarget target) throws MigratorException {
        String uuid = context.arguments().required(APP_SERVER_UUID);
        if (!UUID.matcher(uuid).matches()) {
            throw new MigratorException(MigratorExit.USAGE, "--" + APP_SERVER_UUID
                    + " は、業務の DB の migrate か verify の証拠に出る server.serverUuid の値です");
        }
        String applicationHost = JdbcTarget.hostName(context.arguments().required(APP_DB_HOST));
        if (applicationHost == null) {
            throw new MigratorException(MigratorExit.USAGE, "--" + APP_DB_HOST + " は業務の DB の host 名だけを書きます");
        }
        if (applicationHost.equalsIgnoreCase(target.host())) {
            throw new MigratorException(MigratorExit.TARGET_MISMATCH, "保全の記録の DB の host が、業務の DB の host と同じです。保全の記録は、業務の DB とは"
                    + "別の DB instance に作ってください（DB には接続していません）");
        }
        return uuid;
    }

    /** 接続した server が、業務の DB の server と別か。 */
    static void separate(String serverUuid, String applicationUuid, MigratorEvidence evidence) {
        boolean separate = serverUuid != null && !serverUuid.isBlank() && !serverUuid.equalsIgnoreCase(applicationUuid);
        evidence.check(DatabaseChecks.TARGET, "業務の DB とは別の DB instance", separate,
                separate ? "server_uuid と host が異なる" : "server_uuid が業務の DB と同じ",
                "保全の記録は、業務の DB とは別の DB instance に作ってください");
    }

    static List<MigratorCommand> all() {
        return List.of(new Migrate(), new Verify());
    }
}
