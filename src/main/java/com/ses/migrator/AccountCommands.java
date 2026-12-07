package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * schema と DB の利用者（{@code db accounts create|check}・{@code journal accounts create|check}）。RDS の master で1度だけ実行し、以後の
 * migrate と app は、ここで作った専用の利用者だけを使う。保全の記録の DB の app 用の利用者（{@code journal accounts} の {@code --app-user}）は
 * 表の単位の権限だけを持つので、{@code journal migrate --mode=fresh} で表を作った後に作る。
 *
 * <ul>
 *   <li>{@code create} は何度実行しても同じ結果になる（期待どおりなら何も変えない）。検査（読取りだけ）が全て合格した時だけ変更を始める。</li>
 *   <li>{@code check} は読取り専用の接続で読むだけ。migrator の権限では見えない event・trigger・routine も、ここで確かめる。</li>
 *   <li>password を含む文は、driver へ渡す1か所（{@link #apply}）の外へ出さない。SQL を書き残す server の設定（general log・短い slow log・
 *       監査の plugin）が有効なら、始めない。</li>
 * </ul>
 */
final class AccountCommands implements MigratorCommand {

    private static final Logger log = LoggerFactory.getLogger(AccountCommands.class);

    static final String MIGRATOR_USER = "migrator-user";
    static final String APP_USER = "app-user";
    static final String CLIENT_CIDR = "client-cidr";
    static final String ROTATE = "rotate-password";
    static final String DISCARD = "discard-old-password";

    private static final String RECORDS = "password の記録";
    private static final String EXTRA = "余分な利用者";
    private static final String HIDDEN = "他の利用者から見えない物";
    /** 同時に2つ実行させない。 */
    private static final String LOCK = "ses_migrator_accounts";
    private static final double MIN_LONG_QUERY_TIME = 1;
    /** 変更を始めた後の失敗の、次にすること。 */
    private static final String RERUN = "途中まで行いました（この命令は、何度実行しても同じ結果になります）。理由を直してから、同じ命令を同じ引数で、もう一度実行して"
            + "ください。snapshot から戻さず、利用者と schema を削除しないでください";
    private static final Set<String> AUDITED = Set.of("QUERY", "QUERY_DCL", "QUERY_DDL");

    private final DatabaseKind kind;
    private final boolean create;

    private AccountCommands(DatabaseKind kind, boolean create) {
        this.kind = kind;
        this.create = create;
    }

    static List<MigratorCommand> all() {
        return List.of(new AccountCommands(DatabaseKind.APPLICATION, true), new AccountCommands(DatabaseKind.APPLICATION, false),
                new AccountCommands(DatabaseKind.JOURNAL, true), new AccountCommands(DatabaseKind.JOURNAL, false));
    }

    @Override
    public String name() {
        return (kind == DatabaseKind.JOURNAL ? "journal" : "db") + " accounts " + (create ? "create" : "check");
    }

    @Override
    public Set<String> options() {
        Set<String> options = new LinkedHashSet<>(List.of(JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA, MIGRATOR_USER, CLIENT_CIDR));
        // 保全の記録の DB では --app-user は任意（表を作った後に足す）
        options.addAll(kind == DatabaseKind.JOURNAL ? List.of(JournalCommands.APP_DB_HOST, JournalCommands.APP_SERVER_UUID, APP_USER) : List.of(APP_USER));
        if (create) {
            options.addAll(List.of(ROTATE, DISCARD));
        }
        return options;
    }

    @Override
    public Set<String> environment() {
        Set<String> names = new LinkedHashSet<>(List.of(MigratorEnvironment.URL, MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD,
                MigratorEnvironment.MIGRATOR_PASSWORD));
        if (kind == DatabaseKind.JOURNAL) {
            // 保全の記録の DB の app の secret の username・password。CloudFormation の task は create・check のどちらにも、
            // --app-user の有無にかかわらず常に渡すので、どれでも受け付ける。使うのは --app-user を付けた時だけで、
            // username は --app-user と照合し（create・check）、password は create だけが新しい利用者に設定する
            names.add(MigratorEnvironment.APP_USER);
        }
        names.add(MigratorEnvironment.APP_PASSWORD);
        return names;
    }

    @Override
    public String usage() {
        String target = " --expect-host=<DB の host> --expect-schema=<schema> --migrator-user=<DB の変更に使う利用者> "
                + (kind == DatabaseKind.JOURNAL ? "--app-db-host=<業務の DB の host> --app-server-uuid=<業務の DB の server_uuid> "
                + "[--app-user=<app 用の利用者（journal migrate --mode=fresh の後。環境変数 APP_DB_USERNAME と同じ名前）>] " : "--app-user=<app 用の利用者> ")
                + "--client-cidr=<task を動かす subnet を含む範囲>";
        return name() + target + (create ? "\n      schema と利用者を作り、権限を決めた物とちょうど同じにする（何度実行しても同じ。RDS の master で実行する）"
                : "\n      schema と利用者と権限、余分な利用者、他の利用者から見えない物を確かめる（読むだけ。RDS の master で実行する）");
    }

    @Override
    public String execute(MigratorContext context) throws MigratorException {
        MigratorEvidence evidence = context.evidence();
        MigratorEnvironment environment = context.environment();
        JdbcTarget target = JdbcTarget.of(context);
        String applicationUuid = kind == DatabaseKind.JOURNAL ? JournalCommands.applicationServer(context, target) : null;
        String master = environment.required(MigratorEnvironment.MASTER_USER);
        String masterPassword = environment.requiredPassword(MigratorEnvironment.MASTER_PASSWORD);
        List<DatabaseAccount> accounts = accounts(context, master, masterPassword);
        Password password = create ? Password.of(context, accounts) : Password.NONE;

        Change change;
        Connection connection = null;
        try {
            connection = master(target, master, masterPassword, true);
            log.info("DB の条件を確かめます（読取りだけ）");
            Map<String, String> values = server(connection, applicationUuid, password.discard() != null, evidence);
            records(connection, values, evidence);
            Map<String, String> schema = AccountState.schema(connection, target.schema());
            if (schema != null || !create) {
                schema(schema, evidence);
            }
            client(connection, accounts.get(0).host(), evidence);
            tables(connection, target.schema(), accounts, evidence);
            change = Change.compute(connection, kind, target, accounts, password);
            report(change, evidence);
            if (!create) {
                extras(connection, target, accounts, evidence);
                DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "利用者の確認が期待と違います");
                return "schema と利用者の確認が全て合格しました";
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "利用者を作る前の条件に合いません。何も変えていません");
        } catch (SQLException | RuntimeException failure) {
            throw DatabaseChecks.unreadable("利用者の状態", failure);
        } finally {
            MigratorConnections.closeQuietly(connection);
        }

        // ここから書込みのできる接続。lock を取ってから、同じ接続で読み直す（検査から lock までの間に、別の task が利用者を変えたかもしれない。
        // 例えば、同じ新しい password での rotate が続けて2回行われると、前の password が失われ、動いている app が接続できなくなる）
        Connection writer = null;
        try {
            writer = master(target, master, masterPassword, false);
            lock(writer);
            Change again = Change.compute(writer, kind, target, accounts, password);
            if (!again.same(change)) {
                throw new MigratorException(MigratorExit.TARGET_MISMATCH, "検査の後、変更を始める前に、schema か利用者が変わりました。この実行では何も変えていません。"
                        + "動いていた他の作業の結果を確かめてから、実行し直してください");
            }
            context.shutdown().beginChanges();
            evidence.recovery(null, false, true, RERUN);
            List<DatabaseAccount.Statement> statements = again.statements();
            apply(writer, statements, evidence);
            verify(writer, target, accounts, password, evidence, !statements.isEmpty());
            return statements.isEmpty() ? "schema と利用者は既に期待どおりです。何も変えていません"
                    : "schema と利用者を作り、確かめました（変更 " + statements.size() + " 件）";
        } catch (SQLException | RuntimeException failure) {
            throw unexpected(context.shutdown().changesStarted(), failure);
        } finally {
            MigratorConnections.closeQuietly(writer);
        }
    }

    /** 書込みの接続での、想定していない失敗。変更を始めた後は 6（apply と verify は SQLException を全て判断のある失敗にしている）、前は 3。 */
    static MigratorException unexpected(boolean changesStarted, Exception failure) {
        return changesStarted ? new MigratorException(MigratorExit.MIGRATION_FAILED, "想定していない失敗です: " + SafeFailure.describe(failure))
                : DatabaseChecks.unreadable("利用者の状態", failure);
    }

    /** master の接続。RDS の master の権限は role で渡されることがあるため、付いている role を全て有効にする（この接続だけ）。 */
    private static Connection master(JdbcTarget target, String user, String password, boolean readOnly) throws MigratorException, SQLException {
        Connection connection = MigratorConnections.openServer(target, user, password, readOnly);
        try {
            execute(connection, "SET ROLE ALL");
            return connection;
        } catch (SQLException | RuntimeException failure) {
            MigratorConnections.closeQuietly(connection);
            throw failure;
        }
    }

    private List<DatabaseAccount> accounts(MigratorContext context, String master, String masterPassword) throws MigratorException {
        String host = DatabaseAccount.host(CLIENT_CIDR, context.arguments().required(CLIENT_CIDR));
        List<DatabaseAccount> accounts = new ArrayList<>();
        accounts.add(new DatabaseAccount(DatabaseAccount.Role.MIGRATOR, DatabaseAccount.name(MIGRATOR_USER, context.arguments().required(MIGRATOR_USER)),
                host, kind.privileges(), create ? DatabaseAccount.password(context.environment(), MigratorEnvironment.MIGRATOR_PASSWORD) : ""));
        String appUser = kind == DatabaseKind.APPLICATION ? context.arguments().required(APP_USER) : context.arguments().optional(APP_USER);
        if (appUser != null) {
            String appName = DatabaseAccount.name(APP_USER, appUser);
            if (kind == DatabaseKind.JOURNAL && !appName.equals(context.environment().required(MigratorEnvironment.APP_USER))) {
                // 別の名前で作ると、app は secret の username で接続できず（1045）、余分な利用者も残る
                throw new MigratorException(MigratorExit.USAGE, "--" + APP_USER + " が、環境変数 " + MigratorEnvironment.APP_USER
                        + "（app が保全の記録の DB へ接続する利用者。保全の記録の DB の app の secret の username）と違います。"
                        + "その secret の username と同じ名前にしてください");
            }
            // 保全の記録の DB の app 用の利用者は、表の単位の権限だけ（app の起動時の検査の許可集合）
            accounts.add(new DatabaseAccount(DatabaseAccount.Role.APP, appName, host,
                    kind == DatabaseKind.APPLICATION ? DatabasePrivileges.APPLICATION : Set.of(),
                    kind == DatabaseKind.APPLICATION ? Map.of() : DatabasePrivileges.JOURNAL_APPENDER,
                    create ? DatabaseAccount.password(context.environment(), MigratorEnvironment.APP_PASSWORD) : ""));
        }
        Set<String> names = accounts.stream().map(account -> account.name().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        if (names.size() != accounts.size() || names.contains(master.toLowerCase(Locale.ROOT))) {
            throw new MigratorException(MigratorExit.USAGE, "master・DB の変更に使う利用者・app 用の利用者は、別の名前にしてください");
        }
        Set<String> passwords = accounts.stream().map(DatabaseAccount::password).collect(Collectors.toSet());
        if (create && (passwords.size() != accounts.size() || passwords.contains(masterPassword))) {
            throw new MigratorException(MigratorExit.USAGE, "master・DB の変更に使う利用者・app 用の利用者の password は、別の値にしてください");
        }
        return accounts;
    }

    /** 対象の server と、その条件（schema が無くても読める物）。 */
    private Map<String, String> server(Connection connection, String applicationUuid, boolean discarding, MigratorEvidence evidence)
            throws MigratorException, SQLException {
        Map<String, String> values = DatabaseChecks.open(connection, kind, evidence).values();
        if (applicationUuid != null) {
            JournalCommands.separate(values.get("server_uuid"), applicationUuid, evidence);
        }
        ServerConditions.server(kind, values)
                .forEach(finding -> evidence.check(DatabaseChecks.SERVER, finding.title(), finding.ok(), finding.observed(), finding.fix()));
        evidence.check(DatabaseChecks.SERVER, "全ての利用者に付く role（mandatory_roles）が無い", values.get("mandatory_roles").isBlank(),
                values.get("mandatory_roles").isBlank() ? "空" : "設定されている", "RDS の DB parameter group の mandatory_roles を空にしてください");
        String lifetime = MigratorConnections.scalar(connection, "SELECT @@GLOBAL.default_password_lifetime");
        evidence.check(DatabaseChecks.SERVER, "利用者の password に期限が無い（期限が来ると app が接続できなくなる）", "0".equals(lifetime),
                "default_password_lifetime=" + lifetime, "RDS の DB parameter group の default_password_lifetime を 0 にしてください");
        if (discarding) {
            // 前の password を捨てる時は、渡された password を付け直す。再利用の制限があると、その文が拒まれる
            List<String> reuse = MigratorConnections.rows(connection, "SELECT @@GLOBAL.password_history, @@GLOBAL.password_reuse_interval").get(0);
            evidence.check(DatabaseChecks.SERVER, "password の再利用の制限が無い（前の password を使えなくする時、渡された password を付け直すため）",
                    "0".equals(reuse.get(0)) && "0".equals(reuse.get(1)), "password_history=" + reuse.get(0) + "、password_reuse_interval=" + reuse.get(1),
                    "作業の間、RDS の DB parameter group の password_history と password_reuse_interval を 0 にしてください");
        }
        return values;
    }

    /** 利用者を作る文（password の hash を含む）を server が書き残す設定。 */
    private void records(Connection connection, Map<String, String> values, MigratorEvidence evidence) throws SQLException {
        Map<String, String> variables = variables(connection);
        record(evidence, "SQL を書き換えずに log へ出す設定（log_raw）が無効", !on(variables.get("log_raw")), "log_raw=" + variables.get("log_raw"),
                "log_raw を無効にしてください");
        boolean slow = on(values.get("slow_query_log")) && seconds(values.get("long_query_time")) < MIN_LONG_QUERY_TIME;
        record(evidence, "遅い SQL を書き出す log（slow query log）が、短い SQL を書き出さない", !slow,
                "slow_query_log=" + values.get("slow_query_log") + "、long_query_time=" + values.get("long_query_time"),
                "作業の間、RDS の DB parameter group の slow_query_log を 0 にするか、long_query_time を 1 以上にしてください");
        List<String> plugins = MigratorConnections.rows(connection, "SELECT plugin_name FROM information_schema.plugins "
                + "WHERE plugin_status = 'ACTIVE' AND plugin_type = 'AUDIT' ORDER BY plugin_name").stream().map(row -> row.get(0)).toList();
        String events = variables.getOrDefault("server_audit_events", "");
        boolean audited = plugins.contains("SERVER_AUDIT") && on(variables.get("server_audit_logging"))
                && (events.isBlank() || List.of(events.toUpperCase(Locale.ROOT).split("\\s*,\\s*")).stream().anyMatch(AUDITED::contains));
        record(evidence, "監査の plugin が、利用者を作る SQL を書き出さない", !audited,
                plugins.isEmpty() ? "監査の plugin は無い" : String.join("、", plugins) + (plugins.contains("SERVER_AUDIT") ? "、server_audit_logging="
                        + variables.get("server_audit_logging") + "、server_audit_events=" + events : ""),
                "作業の間、RDS の option group の SERVER_AUDIT_EVENTS から QUERY・QUERY_DCL・QUERY_DDL を外してください（空は全ての SQL）");
        evidence.observe(RECORDS, "変更の記録（binlog）に残る物", on(values.get("log_bin"))
                ? "利用者を作る文の password は、server が hash（" + DatabaseAccount.PLUGIN + "）に書き換えて残す" : "binlog は無効");
    }

    /** {@code create} では守れない設定なら始めない。{@code check} では記録だけする（作業の時だけの条件のため）。 */
    private void record(MigratorEvidence evidence, String title, boolean ok, String observed, String fix) {
        if (create) {
            evidence.check(RECORDS, title, ok, observed, fix);
        } else {
            evidence.observe(RECORDS, title, observed);
        }
    }

    /** 表の単位の権限を付ける利用者は、表を作った後でなければ作れない（MySQL は無い表への GRANT を拒む）。 */
    private void tables(Connection connection, String schema, List<DatabaseAccount> accounts, MigratorEvidence evidence) throws SQLException {
        for (DatabaseAccount account : accounts) {
            if (account.tables().isEmpty()) {
                continue;
            }
            Set<String> missing = new TreeSet<>(account.tables().keySet());
            missing.removeAll(AccountState.tables(connection, schema));
            evidence.check(DatabaseChecks.SHAPE, account.role().label() + "に権限を付ける表がある（保全の記録の DB を作った後）", missing.isEmpty(),
                    missing.isEmpty() ? "ある（" + account.tables().size() + "）" : "無い表: " + String.join("、", missing),
                    "先に journal migrate --mode=fresh で保全の記録の DB を作り、その後で --" + APP_USER + " を付けて、この命令を実行してください");
        }
    }

    private void schema(Map<String, String> schema, MigratorEvidence evidence) {
        if (schema == null) {
            evidence.check(DatabaseChecks.SHAPE, "schema がある", false, "無い", name().replace("check", "create") + " を実行してください");
            return;
        }
        ServerConditions.Finding finding = ServerConditions.schemaCharset(schema, kind);
        evidence.check(DatabaseChecks.SHAPE, finding.title(), finding.ok(), finding.observed(), finding.fix());
    }

    /** 期待との差（読むだけで作る。証拠には書かない）。 */
    private record Change(List<DatabaseAccount.Statement> schema, List<Account> accounts) {

        record Account(DatabaseAccount account, DatabaseAccount.State state, DatabaseAccount.Plan plan, Password.Decision password) {
        }

        static Change compute(Connection connection, DatabaseKind kind, JdbcTarget target, List<DatabaseAccount> accounts, Password password)
                throws MigratorException, SQLException {
            List<DatabaseAccount.Statement> schema = AccountState.schema(connection, target.schema()) != null ? List.of()
                    : List.of(new DatabaseAccount.Statement("schema を作る", "CREATE DATABASE `" + target.schema() + "` CHARACTER SET "
                    + DatabaseKind.CHARACTER_SET + " COLLATE " + kind.collation()));
            boolean wildcard = AccountState.wildcard(connection);
            List<Account> planned = new ArrayList<>();
            for (DatabaseAccount account : accounts) {
                DatabaseAccount.State state = AccountState.of(connection, account, target.schema());
                DatabaseAccount.Plan plan = account.plan(state, target.schema(), wildcard);
                // 拒む利用者では、password での接続を試さない（login の失敗で lock される利用者を、動いている app ごと止めないため）
                planned.add(new Account(account, state, plan, plan.refusals().isEmpty() ? password.decide(account, state, target) : password.skipped(account)));
            }
            return new Change(schema, planned);
        }

        /** 実行する文（順に）。 */
        List<DatabaseAccount.Statement> statements() {
            List<DatabaseAccount.Statement> statements = new ArrayList<>(schema);
            for (Account account : accounts) {
                statements.addAll(account.plan().statements());
                statements.addAll(account.password().statements());
            }
            return statements;
        }

        /** 行うことも、拒む理由も、利用者の状態も同じか。 */
        boolean same(Change other) {
            return schema.equals(other.schema) && accounts.equals(other.accounts);
        }
    }

    /** 期待との差を証拠に書く。 */
    private void report(Change change, MigratorEvidence evidence) {
        for (Change.Account planned : change.accounts()) {
            DatabaseAccount account = planned.account();
            DatabaseAccount.State state = planned.state();
            List<String> problems = new ArrayList<>(planned.plan().refusals());
            if (!create) {
                planned.plan().statements().forEach(statement -> problems.add("違い: " + statement.title()));
                if (state.secondPassword()) {
                    evidence.observe(DatabaseChecks.PRIVILEGES, account.role().label() + "の前の password", "まだ使える（--" + DISCARD + " で使えなくする）");
                }
            }
            String title = account.role().label() + (create ? "を作れるか、そのまま使える" : "が期待とちょうど同じ");
            evidence.check(DatabaseChecks.PRIVILEGES, title, problems.isEmpty(), problems.isEmpty() ? state.exists() ? "ある" : "無い（作る）"
                            : String.join("。", problems),
                    create ? "名前の誤りでないことを確かめてください。正しければ、DB の管理者が直してください（自動では直しません。利用者を削除・改名しないで"
                            + "ください）" : name().replace("check", "create") + " で直せる違いは、それで直します。それ以外は DB の管理者が直してください");
            for (Password.Finding finding : planned.password().findings()) {
                if (finding.ok() == null) {
                    evidence.observe(DatabaseChecks.PRIVILEGES, finding.title(), finding.observed());
                } else {
                    evidence.check(DatabaseChecks.PRIVILEGES, finding.title(), finding.ok(), finding.observed(), finding.fix());
                }
            }
        }
    }

    /** この task の接続元が、login を許す範囲に入っているか（入っていなければ、作った利用者で接続できない）。 */
    private void client(Connection connection, String cidr, MigratorEvidence evidence) throws SQLException {
        String title = "この task の接続元が --" + CLIENT_CIDR + " の範囲に入っている";
        String address = AccountState.clientAddress(connection);
        Boolean contained = DatabaseAccount.contains(cidr, address);
        if (contained == null || !create) {
            evidence.observe(DatabaseChecks.TARGET, title, contained == null ? "確かめられない（server は接続元を名前で見ている）" : contained ? "入っている" : "入っていない");
        } else {
            evidence.check(DatabaseChecks.TARGET, title, contained, contained ? "入っている" : address + " は入っていない",
                    "--" + CLIENT_CIDR + " を、app と移行用の全ての task の subnet を含む範囲にしてください（DB の security group とは別の、login の条件です）");
        }
    }

    /** DB の変更・backup の lock と、この命令の lock を両方取り、接続を閉じるまで持つ。 */
    private void lock(Connection connection) throws MigratorException, SQLException {
        boolean taken = MigratorConnections.count(connection, "SELECT GET_LOCK('" + kind.lockName() + "', 0)") == 1
                && MigratorConnections.count(connection, "SELECT GET_LOCK('" + LOCK + "', 0)") == 1;
        if (!taken) {
            throw new MigratorException(MigratorExit.LOCKED, "DB の変更か backup か、利用者を作る別の作業が動いています。終わってから、その結果を確かめてください");
        }
    }

    /** 変更を行う。password を含む文を扱うのはここだけ。 */
    static void apply(Connection connection, List<DatabaseAccount.Statement> statements, MigratorEvidence evidence) throws MigratorException {
        int done = 0;
        for (DatabaseAccount.Statement statement : statements) {
            try {
                execute(connection, statement.sql());
            } catch (SQLException | RuntimeException failure) {
                evidence.schema("accountChanges", done);
                // 1つの文は、全て行われるか、何も行われないか。失敗した文の結果だけが分からない（応答の前に接続が切れた時）
                evidence.recovery(done > 0 ? Boolean.TRUE : null, false, true, statement.interrupted() != null ? statement.interrupted() : RERUN);
                throw new MigratorException(MigratorExit.MIGRATION_FAILED, "「" + statement.title() + "」に失敗しました（"
                        + SafeFailure.describe(failure) + "）" + reason(SafeFailure.sql(failure)));
            }
            done++;
            log.info("{}", statement.title());
            evidence.observe(DatabaseChecks.PRIVILEGES, statement.title(), "行った");
        }
        evidence.schema("accountChanges", done);
    }

    private static String reason(SQLException failure) {
        return switch (failure == null ? 0 : failure.getErrorCode()) {
            case 1819 -> "。password の強さの条件（validate_password）に合いません";
            case 1044, 1045, 1142, 1227, 1410 -> "。この利用者に必要な権限がありません。RDS の master で実行してください";
            default -> "";
        };
    }

    /** 作った後の確認。状態を読み直し、それぞれの利用者で実際に接続する。 */
    private void verify(Connection connection, JdbcTarget target, List<DatabaseAccount> accounts, Password password, MigratorEvidence evidence,
                        boolean changed) throws MigratorException {
        afterChange(evidence, changed, () -> {
            schema(AccountState.schema(connection, target.schema()), evidence);
            boolean wildcard = AccountState.wildcard(connection);
            for (DatabaseAccount account : accounts) {
                DatabaseAccount.State state = AccountState.of(connection, account, target.schema());
                DatabaseAccount.Plan plan = account.plan(state, target.schema(), wildcard);
                boolean same = plan.refusals().isEmpty() && plan.statements().isEmpty();
                evidence.check(DatabaseChecks.PRIVILEGES, account.role().label() + "が期待とちょうど同じ", same, same ? "同じ" : "違う");
                if (account.tables().isEmpty()) {
                    DatabaseChecks.login(account.name(), account.password(), account.privileges(), target, account.role().label()
                            + "で接続でき、権限が決めた " + account.privileges().size() + " の権限とちょうど同じ", password.fix(account), evidence);
                } else {
                    DatabaseChecks.tableLogin(account.name(), account.password(), account.tables(), target, account.role().label()
                            + "で接続でき、権限が決めた " + account.tables().size() + " の表の権限とちょうど同じ", password.fix(account), evidence);
                }
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "作った利用者の確認が期待と違います");
        });
    }

    /** 変更の後の確認の本体。 */
    interface AfterChange {
        void run() throws MigratorException, SQLException;
    }

    /**
     * 変更の後の確認。変更は終わっているので、次にすることを先に書き、どの失敗も「確認が期待と違う」（7）にする（4 章の2つ目の表。6 章の
     * 「snapshot から戻す」に向かわせない）。
     */
    static void afterChange(MigratorEvidence evidence, boolean changed, AfterChange body) throws MigratorException {
        evidence.phase(MigratorEvidence.AFTER);
        evidence.recovery(changed ? Boolean.TRUE : Boolean.FALSE, false, true, "schema と利用者の変更は終わっていますが、確認が合格していません（または終えられません）。"
                + "不合格の項目を直してから、同じ命令を同じ引数で実行し直してください（何度実行しても同じ結果になります）。snapshot から戻さず、利用者と schema を"
                + "削除しないでください");
        try {
            body.run();
        } catch (MigratorException failure) {
            throw failure.exit() == MigratorExit.VERIFICATION_FAILED ? failure : new MigratorException(MigratorExit.VERIFICATION_FAILED,
                    "作った利用者を確かめられません。" + failure.getMessage());
        } catch (SQLException | RuntimeException failure) {
            throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "作った利用者を確かめられません（" + SafeFailure.describe(failure) + "）");
        }
    }

    /** 余分な利用者と、migrator の権限では見えない物。 */
    private void extras(Connection connection, JdbcTarget target, List<DatabaseAccount> accounts, MigratorEvidence evidence)
            throws SQLException {
        // 名前と接続元の組で除く（同じ名前で別の接続元の利用者は、別の利用者として数える）
        Set<String> expected = accounts.stream().map(account -> account.name() + "@" + account.host()).collect(Collectors.toSet());
        AccountState.Login masterLogin = AccountState.current(connection);
        long anonymous = AccountState.anonymous(connection);
        evidence.check(EXTRA, "匿名の利用者がいない", anonymous == 0, anonymous + " 件", "DB の管理者が、名前の無い利用者を削除してください");
        long open = AccountState.openGrants(connection);
        evidence.check(EXTRA, "誰でも使える（名前の無い利用者への）schema の権限が無い", open == 0, open + " 件", "DB の管理者が、その権限を外してください");
        List<String> administrators = AccountState.administrators(connection, masterLogin);
        evidence.check(EXTRA, "master の外に、DB 全体を管理できる利用者がいない", administrators.isEmpty(), AccountState.listed(administrators),
                "要る利用者か確かめ、要らなければ DB の管理者が削除するか、権限を外してください");
        Set<String> tableWriters = new TreeSet<>();
        List<String> writers = AccountState.writers(connection, masterLogin, expected, target.schema(), kind, tableWriters);
        evidence.check(EXTRA, "決めた利用者の外に、この schema を書き換えられる利用者がいない（DB 全体・schema・表・列・routine の権限）", writers.isEmpty(),
                AccountState.listed(writers), "要る利用者か確かめ、要らなければ DB の管理者が権限を外してください");
        List<String> roleHolders = AccountState.roleHolders(connection, masterLogin, expected);
        evidence.check(EXTRA, "決めた利用者・master の権限を、role として受け取った利用者がいない", roleHolders.isEmpty(), AccountState.listed(roleHolders),
                "DB の管理者が REVOKE で、その利用者から role を外してください（受け取った利用者は SET ROLE で同じ権限を使えます）");
        evidence.observe(EXTRA, "決めた表への書込みだけを持つ利用者（記録。" + (kind == DatabaseKind.JOURNAL ? "保全の記録の追記" : "backup の静止の要求")
                + "）", AccountState.listed(List.copyOf(tableWriters)));
        evidence.observe(EXTRA, "master の権限（記録）", MigratorConnections.rows(connection, "SHOW GRANTS").stream().map(row -> row.get(0))
                .map(line -> line.replaceFirst(" TO .+?(?= WITH |$)", "")).collect(Collectors.joining("、")));
        evidence.observe(EXTRA, "その他の利用者（記録）", AccountState.listed(AccountState.others(connection, masterLogin, expected)));

        String schema = "'" + target.schema() + "'";
        long events = MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.events WHERE event_schema = " + schema);
        evidence.check(HIDDEN, "event が無い", events == 0, events + " 件", "要る物か確かめ、要らなければ DB の管理者が DROP EVENT で消してください");
        long routines = MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = " + schema);
        evidence.check(HIDDEN, "procedure・function が無い", routines == 0, routines + " 件",
                "要る物か確かめ、要らなければ DB の管理者が消してください（__ses_ で始まる procedure は、途中で終わった変更の跡です）");
        long triggers = MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = " + schema);
        if (kind == DatabaseKind.JOURNAL) {
            evidence.check(HIDDEN, "trigger が無い", triggers == 0, triggers + " 件", "証拠の行を製品の提供元へ送ってください");
        } else {
            DatabaseAccount migrator = accounts.get(0);
            long foreign = MigratorConnections.count(connection, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = " + schema
                    + " AND definer <> '" + migrator.name() + "@" + migrator.host() + "'");
            evidence.check(HIDDEN, "全ての trigger の所有者が、DB の変更に使う利用者", foreign == 0, "trigger " + triggers + " 件、所有者の違う物 " + foreign + " 件",
                    "証拠の行を製品の提供元へ送ってください（所有者を変えたり、利用者を作り直したりしないでください）");
        }
    }

    /** password を替える・前の password を使えなくする。 */
    private record Password(DatabaseAccount.Role rotate, DatabaseAccount.Role discard) {

        static final Password NONE = new Password(null, null);

        static Password of(MigratorContext context, List<DatabaseAccount> accounts) throws MigratorException {
            String rotate = context.arguments().optional(ROTATE);
            String discard = context.arguments().optional(DISCARD);
            if (rotate != null && discard != null) {
                throw new MigratorException(MigratorExit.USAGE, "--" + ROTATE + " と --" + DISCARD + " は、一緒に使えません（app を全て替えた後に、分けて実行します）");
            }
            return new Password(role(ROTATE, rotate, accounts), role(DISCARD, discard, accounts));
        }

        private static DatabaseAccount.Role role(String option, String word, List<DatabaseAccount> accounts) throws MigratorException {
            if (word == null) {
                return null;
            }
            return accounts.stream().map(DatabaseAccount::role).filter(role -> role.word().equals(word)).findFirst()
                    .orElseThrow(() -> new MigratorException(MigratorExit.USAGE, "--" + option + " は "
                            + accounts.stream().map(account -> account.role().word()).collect(Collectors.joining(" か ")) + " です"));
        }

        /** 判断（{@code ok} が {@code null} は記録だけ）。 */
        record Finding(String title, Boolean ok, String observed, String fix) {
        }

        record Decision(List<Finding> findings, List<DatabaseAccount.Statement> statements) {
        }

        /** 利用者を拒む時（password での接続を試さない）。 */
        Decision skipped(DatabaseAccount account) {
            if (account.role() != rotate && account.role() != discard) {
                return new Decision(List.of(), List.of());
            }
            return new Decision(List.of(new Finding(account.role().label() + "の password", null,
                    "確かめていない（上の不合格を直してから、実行し直してください）", null)), List.of());
        }

        /** 今の状態から、password について行うことを決める（その password での接続を試すだけで、何も変えない）。 */
        Decision decide(DatabaseAccount account, DatabaseAccount.State state, JdbcTarget target) throws MigratorException {
            if (account.role() != rotate && account.role() != discard) {
                return new Decision(List.of(), List.of());
            }
            String label = account.role().label();
            if (!state.exists()) {
                return new Decision(List.of(new Finding(label + "の password を替えられる", false, "利用者がいない", "引数を外して、先に利用者を作ってください")),
                        List.of());
            }
            boolean usable = usable(account, target);
            if (account.role() == rotate) {
                if (usable) {
                    return new Decision(List.of(new Finding(label + "の password", null, "渡された password で既に接続できる（替えない）", null)), List.of());
                }
                return new Decision(List.of(new Finding(label + "の password を替えられる", !state.secondPassword(),
                        state.secondPassword() ? "前の password がまだ使える（前に替えた途中）" : "替える", "続けて替えると、今の app が接続できなくなります。"
                        + "AWSPENDING に別の値を置かず、今の値（AWSCURRENT）を読む task definition の revision で --" + DISCARD + "=" + account.role().word()
                        + " を実行してください（今の値だけが残ります。替え終えていれば新しい値、替える途中なら前の値）。その後に、初めから替え直します"
                        + "（ops/migrator/README.md 8.4）")),
                        state.secondPassword() ? List.of() : List.of(account.rotate()));
            }
            // 前の password（替える前の値）を渡しても、今の password（新しい値）を渡しても接続できる。どちらでも、渡された物だけを残す
            return new Decision(List.of(new Finding(label + "の、渡された password で接続できる（渡された password だけを残す）", usable,
                    usable ? "接続できる" : "接続できない", "今の値（AWSCURRENT）を読む task definition の revision で実行してください")),
                    usable && state.secondPassword() ? account.keepOnly() : List.of());
        }

        /** その password で接続できるか。接続できないのが password の違いでない時（通信・DNS）は、判断せずに止める。 */
        private static boolean usable(DatabaseAccount account, JdbcTarget target) throws MigratorException {
            Connection connection = null;
            try {
                connection = MigratorConnections.openReadOnly(target, account.name(), account.password());
                return true;
            } catch (MigratorException refused) {
                if (refused.getMessage().contains("code 1045")) {
                    return false;
                }
                throw refused;
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
        }

        String fix(DatabaseAccount account) {
            if (account.role() == discard) {
                return "渡した password で接続できません。secret の値と --" + CLIENT_CIDR + " を確かめ、同じ命令を同じ引数で実行し直してください（何度実行しても、"
                        + "渡した password だけが残ります）";
            }
            return "password が今の利用者の物と違う時は、正しい値を secret に入れるか、--" + ROTATE + "=" + account.role().word() + " で替えます。--" + CLIENT_CIDR
                    + " が、この task の subnet を含むことも確かめてください";
        }
    }

    private static Map<String, String> variables(Connection connection) throws SQLException {
        return MigratorConnections.rows(connection, "SHOW GLOBAL VARIABLES WHERE variable_name IN ('log_raw', 'server_audit_logging', 'server_audit_events')")
                .stream().collect(Collectors.toMap(row -> row.get(0), row -> row.get(1) == null ? "" : row.get(1)));
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // 値の中の { } を driver に読み替えさせない
            statement.setEscapeProcessing(false);
            statement.execute(sql);
        }
    }

    private static boolean on(String value) {
        return "1".equals(value) || "ON".equalsIgnoreCase(value);
    }

    private static double seconds(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException | NullPointerException unknown) {
            return 0;
        }
    }
}
