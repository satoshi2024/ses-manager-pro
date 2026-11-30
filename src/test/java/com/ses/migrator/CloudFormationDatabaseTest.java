package com.ses.migrator;

import com.ses.ops.cloudformation.CfnFixtures;
import com.ses.ops.cloudformation.CfnStack;
import com.ses.ops.cloudformation.CfnTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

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
            Map.entry("slow_query_log", "1"), Map.entry("log_queries_not_using_indexes", "1"), Map.entry("long_query_time", "0"));
    /** 移行用の image が合否を問う parameter（必ず不合格になる）。 */
    private static final Set<String> CHECKED = Set.of("time_zone", "log_bin_trust_function_creators", "binlog_format", "sql_mode",
            "character_set_server", "general_log");
    /**
     * 移行用の image の検査に足している途中の parameter。{@link ServerConditions} が {@code require_secure_transport} を読むように
     * なったら（5 つは一緒に足される）、{@link #CHECKED} と同じく必ず不合格になることを求める。どちらでも通る形にはしない。
     */
    private static final Set<String> CHECKED_LATER = Set.of("collation_server", "require_secure_transport", "innodb_print_all_deadlocks",
            "wait_timeout", "sql_require_primary_key");
    /** 移行用の image は問わないが、業務の要件で決めた値（確定した変更を失わない・SQL の文を log に残さない）。 */
    private static final Map<String, String> NOT_CHECKED = Map.of("innodb_flush_log_at_trx_commit", "1", "sync_binlog", "1",
            "slow_query_log", "0", "log_queries_not_using_indexes", "0", "long_query_time", "10");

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
        all.addAll(CHECKED_LATER);
        all.addAll(NOT_CHECKED.keySet());
        assertThat(parameters().keySet()).as("過不足が無い").containsExactlyInAnyOrderElementsOf(all);
        for (String name : parameters().keySet()) {
            long failed = failed(server(changed(parameters(), name, WRONG.get(name)))).size();
            if (CHECKED.contains(name) || CHECKED_LATER.contains(name) && checksLater()) {
                assertThat(failed).as(name).isPositive();
            } else if (CHECKED_LATER.contains(name)) {
                assertThat(failed).as("%s: 検査に足されたら CHECKED へ移す", name).isZero();
            } else if (NOT_CHECKED.containsKey(name)) {
                assertThat(failed).as(name).isZero();
                assertThat(parameters()).containsEntry(name, NOT_CHECKED.get(name));
            }
        }
    }

    /** 逆向き: 条件の1つ1つに、それを満たす template の値（か、parameter group では決められない事実）がある。 */
    @Test
    void 条件の1つ1つに対応するtemplateの値がある() {
        Set<String> covered = new TreeSet<>();
        WRONG.forEach((name, value) -> covered.addAll(failed(server(changed(parameters(), name, value)))));
        // parameter group では決められない物: 版（EngineVersion）、表の名前の大文字小文字（作る時の既定 0）、書込み可、schema（手順の SQL）、
        // 別の製品の server（pxc_strict_mode。RDS for MySQL には無い変数。移行用の image が問うようになる前は、入れても何も変わらない）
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

    @Test
    void DBの利用者と版とschemaは手順書と移行用のimageの決まりに合う() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        String readme = Files.readString(README, StandardCharsets.UTF_8);

        assertThat(String.valueOf(asMap(data.properties("MigratorDatabaseSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_migrator\"}");
        assertThat(String.valueOf(asMap(data.properties("AppDatabaseSecret").get("GenerateSecretString")).get("SecretStringTemplate")))
                .isEqualTo("{\"username\":\"ses_app\"}");
        assertThat(readme).contains("CREATE USER 'ses_migrator'@'%'").contains("CREATE USER 'ses_app'@'%'")
                .contains("CREATE DATABASE ses_manager_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        assertThat(asMap(data.outputs().get("DbSchemaName"))).containsEntry("Value", "ses_manager_db");
        // RDS の初期 database の機能で schema を作らない。master と DB の利用者は別
        assertThat(data.properties("Db")).doesNotContainKey("DBName").containsEntry("MasterUsername", "sesadmin");
        assertThat(asMap(CfnTemplate.load("10-data").properties("DbParameterGroup").get("Family")).get("Fn::FindInMap"))
                .isEqualTo(List.of("Database", "Fixed", "ParameterGroupFamily"));
        assertThat(data.properties("DbParameterGroup")).containsEntry("Family", "mysql8.4");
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

    /** 移行用の image が、足している途中の検査をもう持つか。 */
    @SuppressWarnings("unchecked")
    private static boolean checksLater() {
        Map<String, String> read = (Map<String, String>) ReflectionTestUtils.getField(ServerConditions.class, "VARIABLES");
        return read.containsKey("require_secure_transport");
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
