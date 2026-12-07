package com.ses.migrator;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** {@code db accounts}・{@code journal accounts} の、DB の要らない条件。実際の変更と確認は {@code MigratorToolsMySqlTest} が実 MySQL で確かめる。 */
class AccountCommandsTest {

    private static final String UUID = "--app-server-uuid=3e11fa47-71ca-11e1-9e33-c80aa9429562";

    private final String master = MigratorApplicationTest.secret();
    private final String migrator = MigratorApplicationTest.secret();
    private final String app = MigratorApplicationTest.secret();
    private final List<String> output = new ArrayList<>();

    @Test
    void 命令は4つでcheckは変える引数を受け付けない() {
        assertThat(AccountCommands.all().stream().map(MigratorCommand::name))
                .containsExactly("db accounts create", "db accounts check", "journal accounts create", "journal accounts check");
        for (MigratorCommand command : AccountCommands.all()) {
            boolean create = command.name().endsWith("create");
            assertThat(command.options().contains(AccountCommands.ROTATE)).as(command.name()).isEqualTo(create);
            assertThat(command.options().contains(AccountCommands.DISCARD)).as(command.name()).isEqualTo(create);
            assertThat(command.environment()).as("migrate の secret を受け付けない").doesNotContain(MigratorEnvironment.USER, MigratorEnvironment.PASSWORD,
                    MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD);
            assertThat(command.usage()).contains(command.name() + " --expect-host=");
        }
    }

    /** master の secret を、他の命令へ渡していれば拒む。 */
    @Test
    void masterのsecretは他の命令に渡せない() {
        for (MigratorCommand command : List.of(new MigrateCommand(), new VerifyCommand())) {
            for (String name : List.of(MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD)) {
                Result result = run(command, Map.of(name, master));
                assertThat(result.exit).isEqualTo(MigratorExit.USAGE);
                assertThat(result.message).contains(name).doesNotContain(master);
            }
        }
        assertThat(SecretRedactor.SECRET_NAMES).contains(MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD);
    }

    @Test
    void 引数と環境変数の誤りは2で接続しない() {
        for (String missing : List.of("--expect-host", "--expect-schema", "--migrator-user", "--app-user", "--client-cidr")) {
            List<String> args = new ArrayList<>(List.of(arguments()));
            args.removeIf(argument -> argument.startsWith(missing + "="));
            assertUsage(create(environment(), args.toArray(String[]::new)), missing);
        }
        for (String missing : List.of(MigratorEnvironment.URL, MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD,
                MigratorEnvironment.MIGRATOR_PASSWORD, MigratorEnvironment.APP_PASSWORD)) {
            Map<String, String> environment = environment();
            environment.remove(missing);
            assertUsage(create(environment, arguments()), missing);
        }
        assertUsage(create(environment(), replaced("--client-cidr=%")), "client-cidr");
        assertUsage(create(environment(), replaced("--app-user=root")), "app-user");
        assertUsage(create(environment(), replaced("--app-user=ses_migrator")), "別の名前");
        assertUsage(create(environment(), replaced("--app-user=ADMIN")), "別の名前");
        assertUsage(create(with(environment(), MigratorEnvironment.APP_PASSWORD, migrator), arguments()), "別の値");
        assertUsage(create(with(environment(), MigratorEnvironment.APP_PASSWORD, master), arguments()), "別の値");
        assertUsage(create(with(environment(), MigratorEnvironment.MIGRATOR_PASSWORD, "Abcdefgh'ijkl"), arguments()), "半角の英数字と記号");
        assertUsage(create(with(environment(), MigratorEnvironment.URL, "jdbc:mysql://db.example/ses_manager_db?sslMode=REQUIRED"), arguments()),
                "sslMode に使えない値");
        assertUsage(create(environment(), and("--rotate-password=root")), "rotate-password");
        assertUsage(create(environment(), and("--rotate-password=app", "--discard-old-password=app")), "一緒に使えません");
        assertThat(create(environment(), replaced("--expect-host=other.example")).exit).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(create(environment(), replaced("--expect-schema=other")).exit).isEqualTo(MigratorExit.TARGET_MISMATCH);
    }

    @Test
    void 保全の記録のDBは業務のDBと別であることを引数で求める() {
        List<String> base = List.of("--expect-host=journal.example", "--expect-schema=privacy_journal", "--migrator-user=ses_journal_migrator",
                "--client-cidr=10.0.0.0/16");
        Map<String, String> environment = with(environment(), MigratorEnvironment.URL,
                "jdbc:mysql://journal.example/privacy_journal?sslMode=VERIFY_IDENTITY");
        environment.remove(MigratorEnvironment.APP_PASSWORD);
        MigratorCommand command = AccountCommands.all().get(2);
        assertUsage(run(command, environment, join(base)), "app-server-uuid");
        assertUsage(run(command, environment, join(base, UUID)), "app-db-host");
        Result same = run(command, environment, join(base, UUID, "--app-db-host=JOURNAL.example:3307"));
        assertThat(same.exit).isEqualTo(MigratorExit.TARGET_MISMATCH);
        assertThat(same.message).contains("業務の DB の host と同じ");
        assertUsage(run(command, environment, join(base, UUID, "--app-db-host=db.example", "--rotate-password=app")), "rotate-password は migrator");
        // app 用の利用者（表の単位の権限だけ）は任意。CloudFormation の task は、その secret の username・password を、
        // 表を作る前の create にも、check にも渡す
        Map<String, String> secret = with(with(environment, MigratorEnvironment.APP_PASSWORD, app), MigratorEnvironment.APP_USER, "ses_journal_appender");
        for (MigratorCommand journal : AccountCommands.all().subList(2, 4)) {
            Result accepted = run(journal, secret, join(base, UUID, "--app-db-host=JOURNAL.example:3307"));
            assertThat(accepted.exit).as(journal.name() + accepted.message).isEqualTo(MigratorExit.TARGET_MISMATCH);
        }
        String[] appUser = join(base, UUID, "--app-db-host=db.example", "--app-user=ses_journal_appender");
        Map<String, String> named = with(environment, MigratorEnvironment.APP_USER, "ses_journal_appender");
        assertUsage(run(command, named, appUser), MigratorEnvironment.APP_PASSWORD);
        assertUsage(run(command, with(named, MigratorEnvironment.APP_PASSWORD, migrator), appUser), "別の値");
        assertUsage(run(command, with(named, MigratorEnvironment.APP_PASSWORD, master), appUser), "別の値");
        assertUsage(run(command, with(with(named, MigratorEnvironment.APP_PASSWORD, app), MigratorEnvironment.APP_USER, "ses_journal_migrator"),
                join(base, UUID, "--app-db-host=db.example", "--app-user=ses_journal_migrator")), "別の名前");
        assertUsage(run(command, secret, join(base, UUID, "--app-db-host=db.example", "--app-user=root")), "app-user");
        // --app-user は secret の username と同じ名前だけ（違えば app は接続できず、余分な利用者が残る）。check も同じ
        for (MigratorCommand journal : AccountCommands.all().subList(2, 4)) {
            assertUsage(run(journal, with(environment, MigratorEnvironment.APP_PASSWORD, app), appUser), MigratorEnvironment.APP_USER + " が必要");
            for (String other : List.of("nf07_journal_appender", "SES_JOURNAL_APPENDER", "ses_journal_appender2")) {
                Result mismatch = run(journal, with(secret, MigratorEnvironment.APP_USER, other), appUser);
                assertUsage(mismatch, MigratorEnvironment.APP_USER + "（app が保全の記録の DB へ接続する利用者");
                assertThat(mismatch.message).as("名前の値は出さない").doesNotContain(other);
            }
            assertThat(journal.options()).as(journal.name()).contains(AccountCommands.APP_USER);
            assertThat(journal.environment()).as(journal.name()).contains(MigratorEnvironment.APP_USER, MigratorEnvironment.APP_PASSWORD);
            assertThat(journal.usage()).as(journal.name()).contains("[--app-user=", "APP_DB_USERNAME と同じ名前");
        }
        for (MigratorCommand db : AccountCommands.all().subList(0, 2)) {
            assertThat(db.environment()).as("業務の DB の管理者の task は app の username を持たない: " + db.name())
                    .doesNotContain(MigratorEnvironment.APP_USER);
        }
    }

    @Test
    void 接続できない時は8で何も変えない() throws Exception {
        int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }
        Map<String, String> environment = with(environment(), MigratorEnvironment.URL,
                "jdbc:mysql://127.0.0.1:" + closed + "/ses_manager_db?sslMode=VERIFY_IDENTITY");
        for (int index : new int[]{0, 1}) {
            MigratorShutdown shutdown = new MigratorShutdown();
            Result result = run(AccountCommands.all().get(index), environment, shutdown, replaced("--expect-host=127.0.0.1:" + closed));
            assertThat(result.exit).isEqualTo(MigratorExit.CONNECTION_FAILED);
            assertThat(shutdown.changesStarted()).isFalse();
        }
    }

    /** 正当な表の単位の書込みは、Journal の設計の GRANT と、backup の手順書の GRANT と同じ。 */
    @Test
    void 正当な表の書込みの一覧は設計と手順書のGRANTと同じである() throws Exception {
        Map<String, java.util.Set<String>> journal = new java.util.TreeMap<>();
        java.util.regex.Matcher grants = java.util.regex.Pattern.compile("GRANT ([A-Z, ]+?)\\s+ON privacy_journal\\.(\\w+)\\s+TO 'nf07_journal_appender'")
                .matcher(java.nio.file.Files.readString(java.nio.file.Path.of(".kiro/specs/privacy-retention-dsar/journal-witness-grant-design.md")));
        while (grants.find()) {
            java.util.Set<String> writes = new java.util.TreeSet<>();
            for (String name : grants.group(1).split(",")) {
                if (!name.strip().equals("SELECT")) {
                    writes.add(name.strip().charAt(0) + name.strip().substring(1).toLowerCase(java.util.Locale.ROOT));
                }
            }
            if (!writes.isEmpty()) {
                journal.put(grants.group(2), writes);
            }
        }
        assertThat(journal).hasSize(5);
        assertThat(AccountState.TABLE_WRITES.get(DatabaseKind.JOURNAL)).isEqualTo(journal);
        assertThat(java.nio.file.Files.readString(java.nio.file.Path.of(".kiro/specs/production-launch/deploy-runbook.md")))
                .contains("GRANT INSERT, UPDATE ON ses_manager_db.sys_backup_quiesce_request TO");
        assertThat(AccountState.TABLE_WRITES.get(DatabaseKind.APPLICATION)).isEqualTo(Map.of("sys_backup_quiesce_request", java.util.Set.of("Insert", "Update")));
    }

    /** 変更の後の確認は、どの失敗も 7（確認が期待と違う）にし、次にすることを先に書いておく（4 章の2つ目の表。6 章の「戻す」に向かわせない）。 */
    @Test
    void 変更の後の確認の失敗は全て7で同じ命令の実行し直しを案内する() throws Exception {
        List<AccountCommands.AfterChange> failures = List.of(
                () -> {
                    throw new java.sql.SQLException("x", "08S01");
                },
                () -> {
                    throw new IllegalStateException("x");
                },
                () -> {
                    throw new MigratorException(MigratorExit.TARGET_MISMATCH, "読めない");
                },
                () -> {
                    throw new MigratorException(MigratorExit.CONNECTION_FAILED, "接続できない");
                });
        for (AccountCommands.AfterChange failure : failures) {
            for (boolean changed : new boolean[]{true, false}) {
                MigratorEvidence evidence = evidence();
                MigratorException thrown = org.assertj.core.api.Assertions.catchThrowableOfType(
                        () -> AccountCommands.afterChange(evidence, changed, failure), MigratorException.class);
                assertThat(thrown.exit()).isEqualTo(MigratorExit.VERIFICATION_FAILED);
                com.fasterxml.jackson.databind.JsonNode recovery = new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(evidence.line(thrown.exit(), thrown.getMessage()).substring(MigratorEvidence.PREFIX.length())).path("recovery");
                assertThat(recovery.path("changedByThisRun").asBoolean(!changed)).isEqualTo(changed);
                assertThat(recovery.path("rerunAsIs").asBoolean(false)).isTrue();
                assertThat(recovery.path("recreateSchema").asBoolean(true)).isFalse();
                assertThat(recovery.path("next").asText()).contains("同じ命令を同じ引数で").contains("snapshot から戻さず");
            }
        }
        MigratorException verification = new MigratorException(MigratorExit.VERIFICATION_FAILED, "不合格");
        assertThat(org.assertj.core.api.Assertions.catchThrowableOfType(() -> AccountCommands.afterChange(evidence(), true, () -> {
            throw verification;
        }), MigratorException.class)).isSameAs(verification);
        AccountCommands.afterChange(evidence(), true, () -> {
        });
        // 変更を始めた後の、想定していない失敗は 6。始める前は 3（何も変えていない）
        assertThat(AccountCommands.unexpected(true, new IllegalStateException("x")).exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(AccountCommands.unexpected(false, new java.sql.SQLException("x")).exit()).isEqualTo(MigratorExit.TARGET_MISMATCH);
    }

    /** 前の password を捨てる2つの文の間で止まった時は、その状態（渡された password が今の物になった）と、同じ命令の実行し直しを案内する。 */
    @Test
    void 前のpasswordを捨てる2つの文の間で止まった時の案内() throws Exception {
        DatabaseAccount account = new DatabaseAccount(DatabaseAccount.Role.APP, "ses_app", "10.0.0.0/16", DatabasePrivileges.APPLICATION, app);
        for (int failAt : new int[]{1, 2}) {
            List<String> executed = new ArrayList<>();
            MigratorEvidence evidence = evidence();
            MigratorException thrown = org.assertj.core.api.Assertions.catchThrowableOfType(
                    () -> AccountCommands.apply(failingAt(failAt, executed), account.keepOnly(), evidence), MigratorException.class);
            assertThat(thrown.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
            assertThat(executed).hasSize(failAt - 1);
            com.fasterxml.jackson.databind.JsonNode recovery = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(evidence.line(thrown.exit(), thrown.getMessage()).substring(MigratorEvidence.PREFIX.length())).path("recovery");
            assertThat(recovery.path("rerunAsIs").asBoolean(false)).isTrue();
            if (failAt == 1) {
                assertThat(recovery.path("changedByThisRun").isNull()).as("失敗した文の結果だけが分からない").isTrue();
                assertThat(recovery.path("next").asText()).doesNotContain("今の password になりました");
            } else {
                assertThat(recovery.path("changedByThisRun").asBoolean(false)).isTrue();
                assertThat(recovery.path("next").asText()).contains("渡された password は今の password になりました").contains("同じ命令を同じ引数で");
            }
            MigratorApplicationTest.assertNoSecret(thrown.getMessage() + String.join("\n", output), app);
        }
    }

    /** {@code failAt} 番目の文で失敗する接続（実行した文を数える。文そのものは持たない）。 */
    private static java.sql.Connection failingAt(int failAt, List<String> executed) {
        java.sql.Statement statement = (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(AccountCommandsTest.class.getClassLoader(),
                new Class<?>[]{java.sql.Statement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("execute")) {
                        if (executed.size() + 1 == failAt) {
                            throw new java.sql.SQLException("lost", "08S01");
                        }
                        executed.add("ok");
                        return false;
                    }
                    return null;
                });
        return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(AccountCommandsTest.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class}, (proxy, method, args) -> method.getName().equals("createStatement") ? statement : null);
    }

    private MigratorEvidence evidence() {
        return new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, output::add);
    }

    @Test
    void schemaを選ばない接続のURLは検査した属性のまま() throws Exception {
        JdbcTarget target = JdbcTarget.parse("jdbc:mysql://ses_db.example:3306/ses_db?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo".replace("ses_db.", "ses-db."),
                "ses-db.example", "ses_db");
        assertThat(target.serverUrl()).isEqualTo("jdbc:mysql://ses-db.example:3306/?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo");
    }

    private record Result(MigratorExit exit, String message) {
    }

    private Result create(Map<String, String> environment, String... args) {
        return run(AccountCommands.all().get(0), environment, args);
    }

    private Result run(MigratorCommand command, Map<String, String> environment, String... args) {
        return run(command, environment, new MigratorShutdown(), args);
    }

    private Result run(MigratorCommand command, Map<String, String> environment, MigratorShutdown shutdown, String... args) {
        Result result;
        try {
            List<String> words = new ArrayList<>(List.of(command.name().split(" ")));
            words.addAll(List.of(args));
            MigratorArguments arguments = MigratorArguments.parse(words.toArray(String[]::new));
            arguments.allowOnly(command.options());
            MigratorEvidence evidence = new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, output::add);
            result = new Result(MigratorExit.SUCCESS, command.execute(new MigratorContext(arguments,
                    MigratorEnvironment.checked(environment, command.environment()), evidence, shutdown, SecretRedactor.of(environment))));
        } catch (MigratorException failure) {
            result = new Result(failure.exit(), failure.getMessage());
        }
        MigratorApplicationTest.assertNoSecret(result.message + String.join("\n", output), master, migrator, app);
        return result;
    }

    private static void assertUsage(Result result, String text) {
        assertThat(result.exit).as(result.message).isEqualTo(MigratorExit.USAGE);
        assertThat(result.message).contains(text);
    }

    private Map<String, String> environment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(MigratorEnvironment.URL, "jdbc:mysql://db.example:3306/ses_manager_db?sslMode=VERIFY_IDENTITY");
        environment.put(MigratorEnvironment.MASTER_USER, "admin");
        environment.put(MigratorEnvironment.MASTER_PASSWORD, master);
        environment.put(MigratorEnvironment.MIGRATOR_PASSWORD, migrator);
        environment.put(MigratorEnvironment.APP_PASSWORD, app);
        return environment;
    }

    private static Map<String, String> with(Map<String, String> environment, String name, String value) {
        Map<String, String> copy = new LinkedHashMap<>(environment);
        copy.put(name, value);
        return copy;
    }

    private static String[] arguments() {
        return new String[]{"--expect-host=db.example", "--expect-schema=ses_manager_db", "--migrator-user=ses_migrator", "--app-user=ses_app",
                "--client-cidr=10.0.0.0/16"};
    }

    private static String[] replaced(String argument) {
        String name = argument.substring(0, argument.indexOf('=') + 1);
        return List.of(arguments()).stream().map(value -> value.startsWith(name) ? argument : value).toArray(String[]::new);
    }

    private static String[] and(String... more) {
        return join(List.of(arguments()), more);
    }

    private static String[] join(List<String> base, String... more) {
        List<String> all = new ArrayList<>(base);
        all.addAll(List.of(more));
        return all.toArray(String[]::new);
    }
}
