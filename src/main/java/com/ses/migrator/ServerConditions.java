package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * DB server の設定の条件（読取りだけ）。不合格の文は、企業の IT が AWS のどの設定を直すかを書く。判定は全体の設定
 * （{@code @@GLOBAL}）で行い、{@code sql_mode} は接続の値も見る（driver や {@code init_connect} が接続ごとに変え得るため）。
 * 配備の手順書 §1.1・§1.2 が確かめる server の値は全てここにある（{@code ServerConditionsTest} が照合する）。
 */
final class ServerConditions {

    /** 1つの条件の結果。 */
    record Finding(String title, boolean ok, String observed, String fix) {
    }

    /** 合否を問わない記録。 */
    record Observation(String title, String observed) {
    }

    /** MySQL 8.4 の既定の sql_mode の全て。 */
    static final Set<String> SQL_MODE = Set.of("ONLY_FULL_GROUP_BY", "STRICT_TRANS_TABLES", "NO_ZERO_IN_DATE", "NO_ZERO_DATE",
            "ERROR_FOR_DIVISION_BY_ZERO", "NO_ENGINE_SUBSTITUTION");
    static final int TOKYO_OFFSET_MINUTES = 540;
    /**
     * 使われていない接続を server が切るまでの秒数の下限（MySQL の既定）。変更の間、DDL の lock の接続は使われず、変更の接続も lock を待つ間は
     * 使われない。どちらの接続も session では長くするが、短い server では、その前の検査の接続や app の接続も切られる。
     */
    static final long MIN_WAIT_TIMEOUT_SECONDS = 28_800;
    /** 試験に使った既定と、手順書の schema の照合順序。 */
    static final Set<String> SERVER_COLLATIONS = Set.of("utf8mb4_0900_ai_ci", "utf8mb4_unicode_ci");

    /** Percona XtraDB Cluster の strict mode。有効だと、変更の実行と適用の記録が別の接続になり、記録の行があれば完了と言えない。 */
    static final String PXC_STRICT = "pxc_strict_mode";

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
        VARIABLES.put("gtid_mode", "@@GLOBAL.gtid_mode");
        VARIABLES.put("enforce_gtid_consistency", "@@GLOBAL.enforce_gtid_consistency");
        VARIABLES.put("sql_mode", "@@GLOBAL.sql_mode");
        VARIABLES.put("session_sql_mode", "@@SESSION.sql_mode");
        VARIABLES.put("init_connect", "@@GLOBAL.init_connect");
        VARIABLES.put("sql_require_primary_key", "@@GLOBAL.sql_require_primary_key");
        VARIABLES.put("wait_timeout", "@@GLOBAL.wait_timeout");
        VARIABLES.put("general_log", "@@GLOBAL.general_log");
        VARIABLES.put("slow_query_log", "@@GLOBAL.slow_query_log");
        VARIABLES.put("long_query_time", "@@GLOBAL.long_query_time");
        VARIABLES.put("innodb_print_all_deadlocks", "@@GLOBAL.innodb_print_all_deadlocks");
        VARIABLES.put("require_secure_transport", "@@GLOBAL.require_secure_transport");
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

    /** 読む値の名前。 */
    static Set<String> variables() {
        return VARIABLES.keySet();
    }

    static Map<String, String> read(Connection connection) throws SQLException {
        // 通常の MySQL には無い変数（式で読むと失敗する）。無ければ空
        List<List<String>> strict = MigratorConnections.rows(connection, "SHOW GLOBAL VARIABLES LIKE '" + PXC_STRICT + "'");
        List<List<String>> rows = MigratorConnections.rows(connection, "SELECT " + String.join(", ", VARIABLES.values()));
        Map<String, String> values = new LinkedHashMap<>();
        int index = 0;
        for (String name : VARIABLES.keySet()) {
            String value = rows.get(0).get(index++);
            values.put(name, value == null ? "" : value);
        }
        values.put(PXC_STRICT, strict.isEmpty() || strict.get(0).get(1) == null ? "" : strict.get(0).get(1));
        return values;
    }

    static List<Finding> of(DatabaseKind kind, Map<String, String> values) {
        return kind == DatabaseKind.APPLICATION ? application(values) : journal(values);
    }

    /** server だけの条件（schema をまだ作っていなくても確かめられる物）。 */
    static List<Finding> server(DatabaseKind kind, Map<String, String> values) {
        return kind == DatabaseKind.APPLICATION ? applicationServer(values) : journalServer(values);
    }

    /** 業務の DB の条件。 */
    static List<Finding> application(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>(applicationServer(values));
        findings.add(schemaCharset(values, DatabaseKind.APPLICATION));
        return findings;
    }

    private static List<Finding> applicationServer(Map<String, String> values) {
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
        findings.add(new Finding("行の待合いの行き詰まりを error log に出す", on(values.get("innodb_print_all_deadlocks")),
                "innodb_print_all_deadlocks=" + values.get("innodb_print_all_deadlocks"),
                GROUP + "innodb_print_all_deadlocks を 1 にしてください"));
        return findings;
    }

    /** 保全の記録の DB（Journal）の条件。記録を失わない設定を求める（時刻帯は接続の側が決めるため問わない）。 */
    static List<Finding> journal(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>(journalServer(values));
        findings.add(schemaCharset(values, DatabaseKind.JOURNAL));
        return findings;
    }

    private static List<Finding> journalServer(Map<String, String> values) {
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
        return findings;
    }

    /** 合否を問わず残す値。 */
    static List<Observation> observations(Map<String, String> values) {
        return List.of(
                new Observation("変更の記録の番号付け（GTID）", "gtid_mode=" + values.get("gtid_mode") + "、enforce_gtid_consistency="
                        + values.get("enforce_gtid_consistency")),
                new Observation("遅い SQL を書き出す log（slow query log）", "slow_query_log=" + values.get("slow_query_log")
                        + "、long_query_time=" + values.get("long_query_time")));
    }

    private static List<Finding> common(Map<String, String> values) {
        List<Finding> findings = new ArrayList<>();
        String version = values.get("version");
        findings.add(new Finding("DB の版が MySQL 8.4 系列", version.matches("8\\.4\\.[0-9]+.*"), version,
                "RDS for MySQL の engine の版を 8.4 系列にしてください（手順書の版に合わせます）"));
        findings.add(new Finding("SQL の検査の設定（sql_mode）が MySQL 8.4 の既定の全て", fullMode(values.get("sql_mode")),
                "sql_mode=" + values.get("sql_mode"),
                GROUP + "sql_mode を " + String.join(",", new TreeSet<>(SQL_MODE)) + " にしてください"));
        findings.add(new Finding("接続の SQL の検査の設定も同じ", fullMode(values.get("session_sql_mode")),
                "session の sql_mode=" + values.get("session_sql_mode"),
                GROUP + "init_connect を空にしてください（接続のたびに設定を変えないようにします）"));
        findings.add(new Finding("接続のたびに実行する SQL（init_connect）が無い", values.get("init_connect").isBlank(),
                values.get("init_connect").isBlank() ? "空" : "設定されている", GROUP + "init_connect を空にしてください"));
        findings.add(new Finding("primary key の無い表を作れる", !on(values.get("sql_require_primary_key")),
                "sql_require_primary_key=" + values.get("sql_require_primary_key"),
                GROUP + "sql_require_primary_key を 0 にしてください（作業用の一時的な表に primary key がありません）"));
        findings.add(new Finding("使われていない接続を短い時間で切らない", number(values.get("wait_timeout")) >= MIN_WAIT_TIMEOUT_SECONDS,
                "wait_timeout=" + values.get("wait_timeout"), GROUP + "wait_timeout を " + MIN_WAIT_TIMEOUT_SECONDS
                + " 以上にしてください（変更の間や lock を待つ間に、使われていない接続が切られるのを防ぎます）"));
        findings.add(new Finding("全ての SQL を書き出す log（general log）が無効", !on(values.get("general_log")),
                "general_log=" + values.get("general_log"),
                GROUP + "general_log を 0 にしてください（有効だと初期管理者の password の hash が log に残ります）"));
        findings.add(new Finding("暗号化していない接続を server が受け付けない", on(values.get("require_secure_transport")),
                "require_secure_transport=" + values.get("require_secure_transport"),
                GROUP + "require_secure_transport を 1 にしてください"));
        findings.add(new Finding("表の名前の大文字と小文字を区別する", "0".equals(values.get("lower_case_table_names")),
                "lower_case_table_names=" + values.get("lower_case_table_names"),
                "lower_case_table_names は DB instance を作る時だけ決められます。0（既定）の parameter group で DB instance を作り直してください"));
        findings.add(new Finding("server の文字集合が utf8mb4", "utf8mb4".equals(values.get("character_set_server")),
                "character_set_server=" + values.get("character_set_server"),
                GROUP + "character_set_server を utf8mb4 にしてください"));
        findings.add(new Finding("server の照合順序が決めた値", SERVER_COLLATIONS.contains(values.get("collation_server")),
                "collation_server=" + values.get("collation_server"),
                GROUP + "collation_server を utf8mb4_unicode_ci にしてください"));
        String strict = values.getOrDefault(PXC_STRICT, "");
        findings.add(new Finding("変更の実行と適用の記録が同じ接続で行われる server", !Set.of("ENFORCING", "MASTER").contains(strict.toUpperCase(Locale.ROOT)),
                strict.isEmpty() ? "通常の MySQL" : PXC_STRICT + "=" + strict, "RDS for MySQL の DB instance を使ってください（Percona XtraDB Cluster の strict mode では使えません）"));
        findings.add(new Finding("書込みのできる server", !on(values.get("read_only")) && !on(values.get("super_read_only")),
                "read_only=" + values.get("read_only") + "、super_read_only=" + values.get("super_read_only"),
                "read replica ではなく、書込みのできる DB instance を指定してください"));
        return findings;
    }

    static Finding schemaCharset(Map<String, String> values, DatabaseKind kind) {
        String characterSet = DatabaseKind.CHARACTER_SET;
        String collation = kind.collation();
        String actualSet = values.get("schema_character_set");
        String actualCollation = values.get("schema_collation");
        return new Finding("schema の文字集合と照合順序が " + characterSet + " / " + collation,
                characterSet.equals(actualSet) && collation.equals(actualCollation), actualSet + " / " + actualCollation,
                "data の無い schema なら CREATE DATABASE <schema> CHARACTER SET " + characterSet + " COLLATE " + collation
                        + " で作った schema を使います（RDS の初期 database の設定では作らない）。data のある schema は削除せず、製品の提供元へ"
                        + "問い合わせてください");
    }

    private static boolean fullMode(String mode) {
        return new TreeSet<>(List.of(mode.split(","))).equals(new TreeSet<>(SQL_MODE));
    }

    private static long number(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException unknown) {
            return -1;
        }
    }

    private static boolean on(String value) {
        return "1".equals(value) || "ON".equalsIgnoreCase(value) || "true".equalsIgnoreCase(value);
    }
}
