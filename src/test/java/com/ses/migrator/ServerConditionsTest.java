package com.ses.migrator;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** DB server の設定の条件（DB 不要）。1つずつ値を変えて、その条件だけが不合格になることを確かめる。 */
class ServerConditionsTest {

    @Test
    void 期待の値は全て合格する() {
        assertThat(ServerConditions.application(application())).allSatisfy(finding -> assertThat(finding.ok()).as(finding.title()).isTrue())
                .hasSizeGreaterThanOrEqualTo(10);
        assertThat(ServerConditions.journal(journal())).allSatisfy(finding -> assertThat(finding.ok()).as(finding.title()).isTrue())
                .hasSizeGreaterThanOrEqualTo(12);
        Map<String, String> utc = journal();
        utc.put("offset_minutes", "0");
        assertThat(ServerConditions.journal(utc)).as("Journal は時刻帯を問わない").allMatch(ServerConditions.Finding::ok);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "version|8.0.36", "version|8.40.1", "version|9.4.0", "version|5.7.44", "version|18.4.1",
            "offset_minutes|0", "offset_minutes|539", "offset_minutes|-540",
            "sql_mode|NO_ENGINE_SUBSTITUTION", "sql_mode|''",
            "sql_mode|ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION,ANSI_QUOTES",
            "general_log|1", "general_log|ON", "lower_case_table_names|1", "lower_case_table_names|2",
            "character_set_server|latin1", "read_only|1", "super_read_only|1",
            "log_bin_trust_function_creators|0", "binlog_format|STATEMENT", "binlog_format|MIXED",
            "session_sql_mode|NO_ENGINE_SUBSTITUTION", "init_connect|SET sql_mode = ''", "sql_require_primary_key|1",
            "wait_timeout|28799", "wait_timeout|60", "wait_timeout|x", "innodb_print_all_deadlocks|0", "require_secure_transport|0",
            "collation_server|latin1_swedish_ci", "collation_server|utf8mb4_bin", "schema_character_set|utf8mb3", "schema_collation|utf8mb4_0900_ai_ci", "schema_collation|utf8mb4_bin"})
    void 業務のDBの条件は1つでも違えばその項目だけが不合格になり直し方を出す(String name, String value) {
        Map<String, String> values = application();
        values.put(name, value);

        List<ServerConditions.Finding> failed = ServerConditions.application(values).stream().filter(finding -> !finding.ok()).toList();

        assertThat(failed).as(name + "=" + value).hasSize(1);
        assertThat(failed.get(0).fix()).isNotBlank();
        if (!name.equals("init_connect")) {
            assertThat(failed.get(0).observed()).contains(value);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"log_bin|0", "innodb_flush_log_at_trx_commit|2", "sync_binlog|0", "read_only|1",
            "super_read_only|1", "default_storage_engine|MyISAM", "binlog_format|STATEMENT", "schema_collation|utf8mb4_unicode_ci",
            "version|8.0.36", "general_log|1", "wait_timeout|60", "require_secure_transport|0", "init_connect|SET x"})
    void Journalの条件は1つでも違えばその項目だけが不合格になる(String name, String value) {
        Map<String, String> values = journal();
        values.put(name, value);

        assertThat(ServerConditions.journal(values).stream().filter(finding -> !finding.ok()).toList())
                .as(name + "=" + value).hasSize(1);
    }

    /** 配備の手順書 §1.1・§1.2 の SQL が読む server の値を、1つも落とさない。 */
    @Test
    void 手順書が確かめるserverの値を全て読む() throws Exception {
        String runbook = Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md"));
        String section = runbook.substring(runbook.indexOf("### 1.1 "), runbook.indexOf("### 1.3 "));
        Matcher block = Pattern.compile("(?s)```sql(.*?)```").matcher(section);
        Set<String> documented = new TreeSet<>();
        while (block.find()) {
            Matcher variable = Pattern.compile("@@(?:global|session)\\.(\\w+)").matcher(block.group(1).replaceAll("--[^\\n]*", ""));
            while (variable.find()) {
                documented.add(variable.group(1));
            }
        }
        assertThat(documented).contains("innodb_print_all_deadlocks", "collation_server", "time_zone", "mandatory_roles", "log_bin",
                "enforce_gtid_consistency");
        assertThat(ServerConditions.variables()).containsAll(documented);
        assertThat(ServerConditions.observations(application())).extracting(ServerConditions.Observation::observed)
                .anyMatch(text -> text.contains("gtid_mode=OFF_PERMISSIVE")).anyMatch(text -> text.contains("slow_query_log=0"));
    }

    /** 記録の行があれば変更は完了している、という前提（変更の実行と記録が同じ接続）が成り立たない server を拒む。 */
    @Test
    void 変更の実行と記録が別の接続になるserverを拒む() {
        for (Map<String, String> values : List.of(application(), journal())) {
            for (String strict : new String[]{null, "", "DISABLED", "PERMISSIVE", "ENFORCING", "MASTER", "master"}) {
                values.put(ServerConditions.PXC_STRICT, strict == null ? "" : strict);
                boolean refused = strict != null && Set.of("ENFORCING", "MASTER").contains(strict.toUpperCase(java.util.Locale.ROOT));
                List<ServerConditions.Finding> findings = values.get("schema_collation").equals("utf8mb4_unicode_ci")
                        ? ServerConditions.application(values) : ServerConditions.journal(values);
                assertThat(findings.stream().filter(finding -> !finding.ok()).toList()).as(strict).hasSize(refused ? 1 : 0);
            }
        }
    }

    @Test
    void binlogを取らないserverではbinlogの条件を問わない() {
        Map<String, String> values = application();
        values.put("log_bin", "0");
        values.put("log_bin_trust_function_creators", "0");
        values.put("binlog_format", "STATEMENT");

        assertThat(ServerConditions.application(values)).allSatisfy(finding -> assertThat(finding.ok()).as(finding.title()).isTrue());
    }

    @Test
    void 直し方は企業のITに通じる文で内部の文書名や番号を出さない() {
        Map<String, String> broken = application();
        broken.replaceAll((name, value) -> "x");
        for (ServerConditions.Finding finding : ServerConditions.application(broken)) {
            assertThat(finding.title() + finding.fix()).doesNotContain("runbook", ".kiro", "§", "DBA-", "NF0", "mvn");
        }
        assertThat(ServerConditions.application(broken)).extracting(ServerConditions.Finding::fix)
                .anyMatch(fix -> fix.contains("parameter group の time_zone を Asia/Tokyo"))
                .anyMatch(fix -> fix.contains("parameter group の log_bin_trust_function_creators を 1"));
    }

    private static Map<String, String> application() {
        Map<String, String> values = new HashMap<>();
        values.put("version", "8.4.13");
        values.put("server_uuid", "uuid");
        values.put("time_zone", "Asia/Tokyo");
        values.put("offset_minutes", "540");
        values.put("log_bin", "1");
        values.put("binlog_format", "ROW");
        values.put("log_bin_trust_function_creators", "1");
        values.put("sql_mode", "ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,"
                + "NO_ENGINE_SUBSTITUTION");
        values.put("general_log", "0");
        values.put("lower_case_table_names", "0");
        values.put("character_set_server", "utf8mb4");
        values.put("collation_server", "utf8mb4_0900_ai_ci");
        values.put("session_sql_mode", values.get("sql_mode"));
        values.put("init_connect", "");
        values.put("sql_require_primary_key", "0");
        values.put("wait_timeout", "28800");
        values.put("innodb_print_all_deadlocks", "1");
        values.put("require_secure_transport", "1");
        values.put("gtid_mode", "OFF_PERMISSIVE");
        values.put("enforce_gtid_consistency", "OFF");
        values.put("slow_query_log", "0");
        values.put("long_query_time", "10");
        values.put("read_only", "0");
        values.put("super_read_only", "0");
        values.put("schema_character_set", "utf8mb4");
        values.put("schema_collation", "utf8mb4_unicode_ci");
        return values;
    }

    private static Map<String, String> journal() {
        Map<String, String> values = application();
        values.put("innodb_flush_log_at_trx_commit", "1");
        values.put("sync_binlog", "1");
        values.put("default_storage_engine", "InnoDB");
        values.put("schema_collation", "utf8mb4_0900_bin");
        return values;
    }
}
