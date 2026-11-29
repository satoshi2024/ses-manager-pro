package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * DB server の設定の条件（読取りだけ）。不合格の文は、企業の IT が AWS のどの設定を直すかを書く。判定は全体の設定
 * （{@code @@GLOBAL}）で行う（driver は session の {@code sql_mode} を足すことがあるため、session の値では判定しない）。
 */
final class ServerConditions {

    /** 1つの条件の結果。 */
    record Finding(String title, boolean ok, String observed, String fix) {
    }

    /** MySQL 8.4 の既定の sql_mode の全て。 */
    static final Set<String> SQL_MODE = Set.of("ONLY_FULL_GROUP_BY", "STRICT_TRANS_TABLES", "NO_ZERO_IN_DATE", "NO_ZERO_DATE",
            "ERROR_FOR_DIVISION_BY_ZERO", "NO_ENGINE_SUBSTITUTION");
    static final int TOKYO_OFFSET_MINUTES = 540;

    private static final String GROUP = "RDS の DB parameter group の ";

    /** 読む値の名前と SQL の式。 */
    private static final Map<String, String> VARIABLES = new LinkedHashMap<>();

    static {
        VARIABLES.put("version", "VERSION()");
        VARIABLES.put("server_uuid", "@@GLOBAL.server_uuid");
        VARIABLES.put("hostname", "@@GLOBAL.hostname");
        VARIABLES.put("time_zone", "@@GLOBAL.time_zone");
        VARIABLES.put("offset_minutes", "TIMESTAMPDIFF(MINUTE, UTC_TIMESTAMP(), NOW())");
        VARIABLES.put("log_bin", "@@GLOBAL.log_bin");
        VARIABLES.put("binlog_format", "@@GLOBAL.binlog_format");
        VARIABLES.put("log_bin_trust_function_creators", "@@GLOBAL.log_bin_trust_function_creators");
        VARIABLES.put("sql_mode", "@@GLOBAL.sql_mode");
        VARIABLES.put("general_log", "@@GLOBAL.general_log");
        VARIABLES.put("lower_case_table_names", "@@GLOBAL.lower_case_table_names");
        VARIABLES.put("character_set_server", "@@GLOBAL.character_set_server");
        VARIABLES.put("collation_server", "@@GLOBAL.collation_server");
        VARIABLES.put("innodb_flush_log_at_trx_commit", "@@GLOBAL.innodb_flush_log_at_trx_commit");
        VARIABLES.put("sync_binlog", "@@GLOBAL.sync_binlog");
        VARIABLES.put("read_only", "@@GLOBAL.read_only");
        VARIABLES.put("super_read_only", "@@GLOBAL.super_read_only");
        VARIABLES.put("default_storage_engine", "@@GLOBAL.default_storage_engine");
        VARIABLES.put("mandatory_roles", "@@GLOBAL.mandatory_roles");
        VARIABLES.put("current_role", "CURRENT_ROLE()");
        VARIABLES.put("current_user", "CURRENT_USER()");
        VARIABLES.put("database", "DATABASE()");
        VARIABLES.put("schema_character_set", "(SELECT default_character_set_name FROM information_schema.schemata "
                + "WHERE schema_name = DATABASE())");
        VARIABLES.put("schema_collation", "(SELECT default_collation_name FROM information_schema.schemata "
                + "WHERE schema_name = DATABASE())");
    }

    private ServerConditions() {
    }

    static Map<String, String> read(Connection connection) throws SQLException {
        List<List<String>> rows = MigratorConnections.rows(connection, "SELECT " + String.join(", ", VARIABLES.values()));
        Map<String, String> values = new LinkedHashMap<>();
        int index = 0;
        for (String name : VARIABLES.keySet()) {
            String value = rows.get(0).get(index++);
            values.put(name, value == null ? "" : value);
        }
        return values;
    }

    /** 業務の DB の条件。 */
    static List<Finding> application(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>(common(values));
        findings.add(new Finding("時刻が日本時間（UTC との差が9時間）",
                String.valueOf(TOKYO_OFFSET_MINUTES).equals(values.get("offset_minutes")),
                "差 " + values.get("offset_minutes") + " 分、time_zone=" + values.get("time_zone"),
                GROUP + "time_zone を Asia/Tokyo にしてください（snapshot から戻した直後は UTC に戻ることがあります）"));
        boolean binlog = on(values.get("log_bin"));
        findings.add(new Finding("変更の記録（binlog）を取る server で trigger を作れる", !binlog
                || on(values.get("log_bin_trust_function_creators")),
                binlog ? "log_bin_trust_function_creators=" + values.get("log_bin_trust_function_creators") : "binlog は無効",
                GROUP + "log_bin_trust_function_creators を 1 にし、DB instance を再起動してください"));
        findings.add(new Finding("変更の記録の形式が行の単位", !binlog || "ROW".equals(values.get("binlog_format")),
                binlog ? "binlog_format=" + values.get("binlog_format") : "binlog は無効",
                GROUP + "binlog_format を ROW にしてください"));
        findings.add(schemaCharset(values, "utf8mb4", "utf8mb4_unicode_ci"));
        return findings;
    }

    /** 保全の記録の DB（Journal）の条件。記録を失わない設定を求める（時刻帯は接続の側が決めるため問わない）。 */
    static List<Finding> journal(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>(common(values));
        findings.add(new Finding("変更の記録（binlog）を取る", on(values.get("log_bin")), "log_bin=" + values.get("log_bin"),
                "RDS の自動 backup の保存期間を 1 日以上にしてください（binlog が有効になります）"));
        findings.add(new Finding("変更の記録の形式が行の単位", "ROW".equals(values.get("binlog_format")),
                "binlog_format=" + values.get("binlog_format"), GROUP + "binlog_format を ROW にしてください"));
        findings.add(new Finding("確定のたびに log を disk へ書く", "1".equals(values.get("innodb_flush_log_at_trx_commit")),
                "innodb_flush_log_at_trx_commit=" + values.get("innodb_flush_log_at_trx_commit"),
                GROUP + "innodb_flush_log_at_trx_commit を 1 にしてください"));
        findings.add(new Finding("確定のたびに変更の記録を disk へ書く", "1".equals(values.get("sync_binlog")),
                "sync_binlog=" + values.get("sync_binlog"), GROUP + "sync_binlog を 1 にしてください"));
        findings.add(new Finding("表の保存の方式の既定が InnoDB", "InnoDB".equals(values.get("default_storage_engine")),
                "default_storage_engine=" + values.get("default_storage_engine"),
                GROUP + "default_storage_engine を InnoDB にしてください"));
        findings.add(schemaCharset(values, "utf8mb4", "utf8mb4_0900_bin"));
        return findings;
    }

    private static List<Finding> common(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>();
        String version = values.get("version");
        findings.add(new Finding("DB の版が MySQL 8.4 系列", version.matches("8\\.4\\.[0-9]+.*"), version,
                "RDS for MySQL の engine の版を 8.4 系列にしてください（手順書の版に合わせます）"));
        Set<String> mode = new TreeSet<>(List.of(values.get("sql_mode").split(",")));
        findings.add(new Finding("SQL の検査の設定（sql_mode）が MySQL 8.4 の既定の全て", mode.equals(new TreeSet<>(SQL_MODE)),
                "sql_mode=" + values.get("sql_mode"),
                GROUP + "sql_mode を " + String.join(",", new TreeSet<>(SQL_MODE)) + " にしてください"));
        findings.add(new Finding("全ての SQL を書き出す log（general log）が無効", !on(values.get("general_log")),
                "general_log=" + values.get("general_log"),
                GROUP + "general_log を 0 にしてください（有効だと初期管理者の password の hash が log に残ります）"));
        findings.add(new Finding("表の名前の大文字と小文字を区別する", "0".equals(values.get("lower_case_table_names")),
                "lower_case_table_names=" + values.get("lower_case_table_names"),
                "lower_case_table_names は DB instance を作る時だけ決められます。0（既定）の parameter group で DB instance を作り直してください"));
        findings.add(new Finding("server の文字集合が utf8mb4", "utf8mb4".equals(values.get("character_set_server")),
                "character_set_server=" + values.get("character_set_server") + "、collation_server=" + values.get("collation_server"),
                GROUP + "character_set_server を utf8mb4 にしてください"));
        findings.add(new Finding("書込みのできる server", !on(values.get("read_only")) && !on(values.get("super_read_only")),
                "read_only=" + values.get("read_only") + "、super_read_only=" + values.get("super_read_only"),
                "read replica ではなく、書込みのできる DB instance を指定してください"));
        return findings;
    }

    private static Finding schemaCharset(Map<String, String> values, String characterSet, String collation) {
        String actualSet = values.get("schema_character_set");
        String actualCollation = values.get("schema_collation");
        return new Finding("schema の文字集合と照合順序が " + characterSet + " / " + collation,
                characterSet.equals(actualSet) && collation.equals(actualCollation), actualSet + " / " + actualCollation,
                "schema を CREATE DATABASE <schema> CHARACTER SET " + characterSet + " COLLATE " + collation
                        + " で作ってください（RDS の初期 database の設定では作らない）");
    }

    private static boolean on(String value) {
        return "1".equals(value) || "ON".equalsIgnoreCase(value) || "true".equalsIgnoreCase(value);
    }
}
