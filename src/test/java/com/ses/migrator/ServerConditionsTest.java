package com.ses.migrator;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
            "schema_character_set|utf8mb3", "schema_collation|utf8mb4_0900_ai_ci", "schema_collation|utf8mb4_bin"})
    void 業務のDBの条件は1つでも違えばその項目だけが不合格になり直し方を出す(String name, String value) {
        Map<String, String> values = application();
        values.put(name, value);

        List<ServerConditions.Finding> failed = ServerConditions.application(values).stream().filter(finding -> !finding.ok()).toList();

        assertThat(failed).as(name + "=" + value).hasSize(1);
        assertThat(failed.get(0).fix()).isNotBlank();
        assertThat(failed.get(0).observed()).contains(value);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"log_bin|0", "innodb_flush_log_at_trx_commit|2", "sync_binlog|0", "read_only|1",
            "super_read_only|1", "default_storage_engine|MyISAM", "binlog_format|STATEMENT", "schema_collation|utf8mb4_unicode_ci",
            "version|8.0.36", "general_log|1"})
    void Journalの条件は1つでも違えばその項目だけが不合格になる(String name, String value) {
        Map<String, String> values = journal();
        values.put(name, value);

        assertThat(ServerConditions.journal(values).stream().filter(finding -> !finding.ok()).toList())
                .as(name + "=" + value).hasSize(1);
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
