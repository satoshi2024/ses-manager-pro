package com.ses.migrator;

import com.ses.ops.cloudformation.CfnFixtures;
import com.ses.ops.cloudformation.CfnStack;
import com.ses.ops.cloudformation.CfnTemplate;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * CloudFormation の DB の設定（10-data）が、移行用の image が実行の前に確かめる条件（{@link ServerConditions}）を満たし、過不足も無い
 * こと。原本は code の側で、template の値を変えれば必ずどれかの条件が不合格になる。DB は使わない。
 */
class CloudFormationDatabaseTest {

    private static final Path README = Path.of("ops", "migrator", "README.md");

    /** parameter group の値を1つだけ違う値にした時の値。 */
    private static final Map<String, String> WRONG = Map.ofEntries(
            Map.entry("time_zone", "UTC"), Map.entry("log_bin_trust_function_creators", "0"), Map.entry("binlog_format", "MIXED"),
            Map.entry("sql_mode", "NO_ENGINE_SUBSTITUTION"), Map.entry("character_set_server", "latin1"),
            Map.entry("collation_server", "utf8mb4_bin"), Map.entry("require_secure_transport", "0"),
            Map.entry("innodb_flush_log_at_trx_commit", "2"), Map.entry("sync_binlog", "0"), Map.entry("innodb_print_all_deadlocks", "0"),
            Map.entry("wait_timeout", "60"), Map.entry("sql_require_primary_key", "1"), Map.entry("general_log", "1"),
            Map.entry("slow_query_log", "1"), Map.entry("log_queries_not_using_indexes", "1"), Map.entry("long_query_time", "0"),
            Map.entry("default_password_lifetime", "360"), Map.entry("password_history", "5"), Map.entry("password_reuse_interval", "30"));
    /** 移行用の image が合否を問う parameter（必ず不合格になる）。 */
    private static final Set<String> CHECKED = Set.of("time_zone", "log_bin_trust_function_creators", "binlog_format", "sql_mode",
            "character_set_server", "general_log", "collation_server", "require_secure_transport", "innodb_print_all_deadlocks", "wait_timeout",
            "sql_require_primary_key");
    /** 移行用の image は問わないが、業務の要件で決めた値（確定した変更を失わない・SQL の文を log に残さない）。 */
    private static final Map<String, String> NOT_CHECKED = Map.of("innodb_flush_log_at_trx_commit", "1", "sync_binlog", "1",
            "slow_query_log", "0", "log_queries_not_using_indexes", "0", "long_query_time", "10");
    /** DB の利用者を作る命令（db accounts）が、接続して確かめる値（期限が来ると app が接続できず、再利用の制限は password の替え方を止める）。 */
    private static final Map<String, String> ACCOUNTS = Map.of("default_password_lifetime", "0", "password_history", "0", "password_reuse_interval", "0");

    @Test
    void parameter_groupの値で移行用のimageの条件が全て合格する() {
        assertThat(ServerConditions.application(server(parameters())))
                .allSatisfy(finding -> assertThat(finding.ok()).as("%s: %s", finding.title(), finding.observed()).isTrue())
                .hasSizeGreaterThanOrEqualTo(10);
    }

    @Test
    void parameterを1つ違う値にすると必ず条件が不合格になるか問わない理由が決まっている() {
        assertThat(parameters().keySet()).isEqualTo(WRONG.keySet());
        Set<String> all = new TreeSet<>(CHECKED);
        all.addAll(NOT_CHECKED.keySet());
        all.addAll(ACCOUNTS.keySet());
        assertThat(parameters().keySet()).as("過不足が無い").containsExactlyInAnyOrderElementsOf(all);
        String accounts;
        try {
            accounts = Files.readString(Path.of("src", "main", "java", "com", "ses", "migrator", "AccountCommands.java"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (String name : parameters().keySet()) {
            long failed = failed(server(changed(parameters(), name, WRONG.get(name)))).size();
            if (CHECKED.contains(name)) {
                assertThat(failed).as(name).isPositive();
            } else if (NOT_CHECKED.containsKey(name)) {
                assertThat(failed).as(name).isZero();
                assertThat(parameters()).containsEntry(name, NOT_CHECKED.get(name));
            } else {
                assertThat(failed).as(name).isZero();
                assertThat(parameters()).containsEntry(name, ACCOUNTS.get(name));
                assertThat(accounts).as(name).contains("@@GLOBAL." + name);
            }
        }
    }

    /** 逆向き: 条件の1つ1つに、それを満たす template の値（か、parameter group では決められない事実）がある。 */
    @Test
    void 条件の1つ1つに対応するtemplateの値がある() {
        Set<String> covered = new TreeSet<>();
        WRONG.forEach((name, value) -> covered.addAll(failed(server(changed(parameters(), name, value)))));
        // parameter group では決められない物: 版（EngineVersion）、表の名前の大文字小文字（作る時の既定 0）、書込み可、schema（手順の SQL）、
        // 別の製品の server（pxc_strict_mode。RDS for MySQL には無い変数）
        Map<String, String> facts = Map.of("version", "8.0.36", "lower_case_table_names", "1", "read_only", "1", "super_read_only", "1",
                "schema_character_set", "utf8mb3", "init_connect", "SET sql_mode=''", "session_sql_mode", "", "pxc_strict_mode", "ENFORCING");
        facts.forEach((name, value) -> covered.addAll(failed(changed(server(parameters()), name, value))));

        assertThat(covered).containsExactlyInAnyOrderElementsOf(new TreeSet<>(ServerConditions.application(server(parameters())).stream()
                .map(ServerConditions.Finding::title).toList()));
    }

    /** 移行用の image の手順書の表の値と一致する（手順書にある parameter は template にもある）。 */
    @Test
    void parameter_groupの値は移行用のimageの手順書の表と一致する() throws IOException {
        String readme = Files.readString(README, StandardCharsets.UTF_8);
        Matcher row = Pattern.compile("(?m)^\\| `([a-z_]+)` \\| ([^|]+) \\|").matcher(readme.substring(readme.indexOf("### 2.1 "), readme.indexOf("### 2.2 ")));
        int count = 0;
        while (row.find()) {
            count++;
            Matcher value = Pattern.compile("`([^`]+)`").matcher(row.group(2));
            String expected = value.find() ? value.group(1) : "";
            if (row.group(1).equals("lower_case_table_names") || row.group(1).equals("init_connect")) {
                // 既定（0・空）のまま。前者は作る時だけ決められ、後者は空の値を書けない
                assertThat(parameters()).doesNotContainKey(row.group(1));
            } else {
                assertThat(parameters()).containsEntry(row.group(1), expected);
            }
        }
        assertThat(count).isGreaterThanOrEqualTo(7);
    }

    /**
     * 企業の手順書（infra/aws）の命令を、移行用の image の本物の検査に通す。命令を実行する task definition が渡す設定は、その task で実行する
     * 命令が受け付ける物だけ。
     */
    @Test
    void 手順書の命令とtask_definitionの設定を移行用のimageが受け付ける() throws Exception {
        String text = Files.readString(Path.of("infra", "aws", "README.md"), StandardCharsets.UTF_8);
        CfnStack stack = CfnFixtures.app(CfnFixtures.everything(CfnFixtures.steady()));
        // 命令を実行する task definition（命令の始めの語で決まる）
        Map<String, String> runners = Map.of("migrate", "MigratorTaskDefinition", "verify", "MigratorTaskDefinition", "db", "MigratorAdminTaskDefinition",
                "uploads", "MigratorOpsTaskDefinition", "net", "MigratorOpsTaskDefinition", "journal accounts", "JournalAdminTaskDefinition",
                "journal migrate", "JournalMigratorTaskDefinition");
        Map<String, Set<String>> accepted = new LinkedHashMap<>();
        int count = 0;
        Matcher written = Pattern.compile("\"command\":\\[([^\\]]+)]").matcher(text);
        while (written.find()) {
            for (String mode : List.of("fresh", "upgrade")) {
                String[] words = Pattern.compile("\"([^\"]+)\"").matcher(written.group(1)).results().map(word -> word.group(1)
                        .replace("<fresh か upgrade>", mode).replace("<今の DB の版>", "203").replace("<VPC の CIDR>", "10.80.0.0/16")
                        .replace("<業務の DB の server_uuid>", "00000000-0000-0000-0000-000000000000").replace("<OidcIssuerUri>", "https://login.example.com/t")
                        .replaceAll("<[^>]+>", "db.example.com")).toArray(String[]::new);
                MigratorArguments arguments = MigratorArguments.parse(words);
                MigratorCommand command = MigratorApplication.commands().stream().filter(each -> each.name().equals(arguments.command()))
                        .findFirst().orElseThrow();
                arguments.allowOnly(command.options());
                if (command.options().contains(MigrationMode.OPTION)) {
                    MigrationMode parsed = MigrationMode.of(arguments);
                    if (command.options().contains(MigrationMode.FROM_VERSION)) {
                        parsed.fromVersion(arguments);
                    }
                }
                if (command.options().contains(JdbcTarget.EXPECT_HOST)) {
                    assertThat(arguments.required(JdbcTarget.EXPECT_HOST)).isEqualTo("db.example.com");
                    assertThat(arguments.required(JdbcTarget.EXPECT_SCHEMA)).isEqualTo(command.name().startsWith("journal") ? "privacy_journal" : "ses_manager_db");
                }
                String[] parts = command.name().split(" ");
                String runner = runners.containsKey(parts[0]) ? runners.get(parts[0]) : runners.get(parts[0] + " " + parts[1]);
                assertThat(runner).as(command.name()).isNotNull();
                accepted.computeIfAbsent(runner, ignored -> new TreeSet<>()).addAll(command.environment());
                count++;
            }
        }
        assertThat(count).isEqualTo(22);
        // 各 task definition が渡す設定は、その task で実行する命令のどれかが受け付ける
        assertThat(accepted.keySet()).containsExactlyInAnyOrderElementsOf(new TreeSet<>(runners.values()));
        accepted.forEach((runner, names) -> {
            Map<String, Object> definition = asMap(((List<?>) stack.properties(runner).get("ContainerDefinitions")).get(0));
            Set<String> given = new TreeSet<>();
            for (String kind : List.of("Environment", "Secrets")) {
                ((List<?>) definition.get(kind)).forEach(entry -> given.add(String.valueOf(asMap(entry).get("Name"))));
            }
            assertThat(names).as(runner).containsAll(given);
        });
        Map<String, Object> migrator = asMap(((List<?>) CfnFixtures.app(CfnFixtures.bootstrap()).properties("MigratorTaskDefinition").get("ContainerDefinitions")).get(0));
        assertThat(String.valueOf(migrator.get("Secrets"))).doesNotContain(MigratorEnvironment.APP_PASSWORD);
    }

    @Test
    void DBの利用者と版とschemaは手順書と移行用のimageの決まりに合う() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        String readme = Files.readString(README, StandardCharsets.UTF_8);

        assertThat(String.valueOf(asMap(data.properties("MigratorDatabaseSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_migrator\"}");
        assertThat(String.valueOf(asMap(data.properties("AppDatabaseSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_app\"}");
        assertThat(readme).contains("CREATE USER 'ses_migrator'@'10.0.0.0/16'").contains("CREATE USER 'ses_app'@'10.0.0.0/16'")
                .contains("CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        assertThat(asMap(data.outputs().get("DbSchemaName"))).containsEntry("Value", "ses_manager_db");
        // RDS の初期 database の機能で schema を作らない。master と DB の利用者は別
        assertThat(data.properties("Db")).doesNotContainKey("DBName").containsEntry("MasterUsername", "sesadmin");
        assertThat(asMap(CfnTemplate.load("10-data").properties("DbParameterGroup").get("Family")).get("Fn::FindInMap"))
                .isEqualTo(List.of("Database", "Fixed", "ParameterGroupFamily"));
        assertThat(data.properties("DbParameterGroup")).containsEntry("Family", "mysql8.4");
    }

    /** 保全の記録の DB（15-hold-journal）の parameter group と版で、移行用の image の保全の記録の DB の条件が全て合格する。 */
    @Test
    void 保全の記録のDBのparameter_groupで移行用のimageの条件が全て合格する() {
        CfnStack journal = CfnFixtures.journal(Map.of());
        Map<String, String> values = new LinkedHashMap<>();
        asMap(journal.properties("DbParameterGroup").get("Parameters")).forEach((name, value) -> values.put(name, String.valueOf(value)));
        assertThat(journal.properties("DbParameterGroup")).containsEntry("Family", "mysql8.4");
        Map<String, Object> db = journal.properties("Db");
        values.put("version", String.valueOf(db.get("EngineVersion")));
        values.putAll(Map.of("server_uuid", "uuid", "hostname", "host", "log_bin", (Integer) db.get("BackupRetentionPeriod") > 0 ? "1" : "0",
                "session_sql_mode", values.get("sql_mode"), "init_connect", "", "lower_case_table_names", "0", "read_only", "0", "super_read_only", "0"));
        values.putAll(Map.of("default_storage_engine", "InnoDB", "gtid_mode", "OFF_PERMISSIVE", "enforce_gtid_consistency", "OFF", "mandatory_roles", "",
                "current_role", "NONE", "current_user", "ses_journal_migrator@10.0.0.0/16", "database", "privacy_journal",
                "schema_character_set", "utf8mb4", "schema_collation", "utf8mb4_0900_bin"));
        values.put("time_zone", "SYSTEM");
        values.put("offset_minutes", "0");
        assertThat(ServerConditions.journal(values)).allSatisfy(finding -> assertThat(finding.ok()).as("%s: %s", finding.title(), finding.observed()).isTrue())
                .hasSizeGreaterThanOrEqualTo(8);
        // 業務の DB と同じ、利用者を作る命令が確かめる値
        ACCOUNTS.forEach((name, value) -> assertThat(values).containsEntry(name, value));
        assertThat(asMap(journal.outputs().get("DbSchemaName"))).containsEntry("Value", "privacy_journal");
        assertThat(db).doesNotContainKey("DBName").containsEntry("MasterUsername", "sesadmin");
        // 記録を失わない設定は、業務の DB と同じ値（1 つ違えると不合格になる）
        for (String name : List.of("innodb_flush_log_at_trx_commit", "sync_binlog")) {
            Map<String, String> wrong = new LinkedHashMap<>(values);
            wrong.put(name, WRONG.get(name));
            assertThat(ServerConditions.journal(wrong).stream().filter(finding -> !finding.ok()).toList()).as(name).isNotEmpty();
        }
        // app 用・移行用の利用者は、それぞれの secret（自動で作る）
        assertThat(String.valueOf(asMap(journal.properties("JournalMigratorSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_journal_migrator\"}");
        assertThat(String.valueOf(asMap(journal.properties("JournalAppSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_journal_appender\"}");
    }

    /** 自動で作る初期管理者の password と DB の password が、移行用の image の規則を満たす（規則どおりに作った多数の値で確かめる）。 */
    @Test
    void 自動で作るpasswordは移行用のimageの規則を満たす() {
        CfnStack data = CfnFixtures.data(Map.of());
        Random random = new SecureRandom();
        for (int i = 0; i < 2000; i++) {
            assertThat(AdminInitialPassword.problem(CfnFixtures.generate(data, "InitialAdminSecret", random))).isNull();
        }
        assertThat(AdminInitialPassword.problem("short1A")).as("検査が働いている").isNotNull();
        for (String id : List.of("MigratorDatabaseSecret", "AppDatabaseSecret")) {
            assertThat(CfnFixtures.generate(data, id, random)).matches("[A-Za-z0-9]{12,72}");
        }
    }

    private static Map<String, String> parameters() {
        Map<String, String> parameters = new LinkedHashMap<>();
        asMap(CfnFixtures.data(Map.of()).properties("DbParameterGroup").get("Parameters"))
                .forEach((name, value) -> parameters.put(name, String.valueOf(value)));
        return parameters;
    }

    /** その parameter group を付けた DB から読める値（parameter group では決まらない値は、手順と RDS の既定の値）。 */
    private static Map<String, String> server(Map<String, String> parameters) {
        Map<String, Object> db = CfnFixtures.data(Map.of()).properties("Db");
        Map<String, String> values = new LinkedHashMap<>(parameters);
        values.put("version", String.valueOf(db.get("EngineVersion")));
        values.put("server_uuid", "uuid");
        values.put("hostname", "host");
        values.put("offset_minutes", String.valueOf(ZoneId.of(parameters.get("time_zone")).getRules().getOffset(Instant.now()).getTotalSeconds() / 60));
        // 自動 backup の保存期間が 1 日以上なら、RDS は binlog を取る
        values.put("log_bin", (Integer) db.get("BackupRetentionPeriod") > 0 ? "1" : "0");
        values.put("session_sql_mode", parameters.get("sql_mode"));
        values.putAll(Map.of("init_connect", "", "lower_case_table_names", "0", "read_only", "0", "super_read_only", "0",
                "default_storage_engine", "InnoDB", "gtid_mode", "OFF_PERMISSIVE", "enforce_gtid_consistency", "OFF"));
        values.putAll(Map.of("mandatory_roles", "", "current_role", "NONE", "current_user", "ses_migrator@%", "database", "ses_manager_db",
                "schema_character_set", "utf8mb4", "schema_collation", "utf8mb4_unicode_ci"));
        return values;
    }

    private static List<String> failed(Map<String, String> values) {
        return ServerConditions.application(values).stream().filter(finding -> !finding.ok()).map(ServerConditions.Finding::title).toList();
    }

    private static Map<String, String> changed(Map<String, String> values, String name, String value) {
        Map<String, String> copy = new LinkedHashMap<>(values);
        copy.put(name, value);
        return copy;
    }
}
