package com.ses.migration;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * FE-A01・ENT-FE-C1・ENT-FE-C4: 機能の開放の4表（V203 と、開放状態・設定の2表を作り直す V204 と、署名と申請の5表を消す V211 を重ねた
 * 結果）と、H2 の試験 schema の2つの定義（{@code schema-feature-enablement-h2.sql}・{@code engineer-schema-h2.sql} の V203 の節）が、
 * 列名・型・NULL 可否・生成式・主キー・一意索引・索引・CHECK・FK で一致することを Docker なしで固定する（先例
 * {@link BackupQuiesceSchemaContractTest} の構文の読取りを使う。{@code CREATE TABLE} だけを読むため、V204 の {@code CREATE TABLE} で
 * 置き換え、V211 の {@code DROP TABLE} と CHECK の追加を重ねる）。V203 の trigger の件数と単文の SIGNAL、時刻の DEFAULT を使わないこと、
 * V204・V211 の文の順、H2 の上での負例（開いた管理者の無い開放状態・接続の内容の指紋の無い NF05）も確かめる。実 MySQL 8.4 での負例と
 * trigger の拒否は {@code FeatureEnablementSchemaMySqlTest}（mysql shard 1）が確かめる。
 */
class FeatureEnablementSchemaContractTest {

    private static final Path V203 = Path.of("src/main/resources/db/migration/V203__feature_enablement_console.sql");
    private static final Path V204 =
            Path.of("src/main/resources/db/migration/V204__feature_enablement_single_administrator.sql");
    private static final Path V211 =
            Path.of("src/main/resources/db/migration/V211__feature_enablement_remove_sign_off.sql");
    private static final Path H2_VARIANT = Path.of("src/test/resources/sql/schema-feature-enablement-h2.sql");
    private static final Path ENGINEER_SCHEMA = Path.of("src/test/resources/sql/engineer-schema-h2.sql");
    private static final Path TEST_CONFIG = Path.of("src/test/resources/application-test.yml");
    /** 残る4表（作成の順。design §2.1）。 */
    private static final List<String> TABLES = List.of("t_feature_enablement_generation", "t_feature_enablement_state",
            "t_feature_enablement_setting", "t_feature_enablement_event");
    /** V211 が消す5表（FK の子から親の順）。 */
    private static final List<String> DROPPED = List.of("t_feature_sign_off_bundle_member", "t_feature_sign_off_bundle",
            "t_feature_sign_off_extension", "t_feature_sign_off", "t_feature_enablement_request");
    private static final List<String> APPEND_ONLY = List.of("t_feature_enablement_event",
            "t_feature_sign_off_bundle_member", "t_feature_sign_off_extension");
    private static final String V203_SECTION_MARKER = "-- V203（機能の開放を system 内で行う。FE-A01）";

    // ---------------------------------------------------------------- 定義の一致

    @Test
    void V203とV204とV211を重ねた結果とH2の2つの定義は列_型_NULL可否_生成式_索引_CHECK_FKが一致する() throws Exception {
        Map<String, BackupQuiesceSchemaContractTest.TableShape> mysql =
                new LinkedHashMap<>(BackupQuiesceSchemaContractTest.parse(read(V203)));
        Map<String, BackupQuiesceSchemaContractTest.TableShape> recreated =
                BackupQuiesceSchemaContractTest.parse(read(V204));
        assertThat(recreated.keySet()).as("V204 が作り直す表").containsExactly("t_feature_enablement_state",
                "t_feature_enablement_setting");
        mysql.putAll(recreated);
        addEventReason(mysql.get("t_feature_enablement_event").columns());
        removeSignOff(mysql);
        Map<String, BackupQuiesceSchemaContractTest.TableShape> h2 =
                BackupQuiesceSchemaContractTest.parse(read(H2_VARIANT));
        Map<String, BackupQuiesceSchemaContractTest.TableShape> engineer =
                BackupQuiesceSchemaContractTest.parse(engineerSchemaSection());

        assertThat(mysql.keySet()).as("残る表と作成の順").containsExactlyElementsOf(TABLES);
        assertThat(h2).as("schema-feature-enablement-h2.sql").isEqualTo(mysql);
        assertThat(engineer).as("engineer-schema-h2.sql の V203 の節").isEqualTo(mysql);
        for (String table : TABLES) {
            List<String> order = new ArrayList<>(mysql.get(table).columns().keySet());
            assertThat(new ArrayList<>(h2.get(table).columns().keySet())).as("列の順: " + table).isEqualTo(order);
            assertThat(new ArrayList<>(engineer.get(table).columns().keySet())).as("列の順: " + table).isEqualTo(order);
            assertThat(mysql.get(table).columns()).as("論理削除しない: " + table).doesNotContainKey("deleted_flag");
            for (Map.Entry<String, BackupQuiesceSchemaContractTest.Column> column
                    : mysql.get(table).columns().entrySet()) {
                if (column.getKey().endsWith("_at") || column.getKey().equals("unverifiable_since")) {
                    assertThat(column.getValue().type()).as("時刻の列は DATETIME(6): " + table + "." + column.getKey())
                            .isEqualTo("DATETIME(6)");
                }
            }
        }

        // ENT-FE-C1: 開放状態と設定は申請の行に依らず、開いた（変えた）管理者1名だけを持つ
        BackupQuiesceSchemaContractTest.TableShape state = mysql.get("t_feature_enablement_state");
        assertThat(state.foreignKeys()).isEmpty();
        assertThat(state.columns()).doesNotContainKeys("open_request_id", "approved_by")
                .containsKeys("opened_by", "opened_at", "open_reason", "open_condition_summary", "config_fingerprint",
                        "config_fingerprint_format");
        assertThat(state.checks().get("ck_fe_state_open")).isEqualTo("(STATENOTIN('OPEN','OPEN_PENDING_RESTART')"
                + "OR(OPENED_BYISNOTNULLANDOPENED_ATISNOTNULL))");
        assertThat(state.checks().keySet()).containsExactlyInAnyOrder("ck_fe_state_key", "ck_fe_state_value",
                "ck_fe_state_open", "ck_fe_state_restart", "ck_fe_state_closed", "ck_fe_state_manual",
                "ck_fe_state_fingerprint");
        // ENT-FE-C4: 開いている NF05 は、開いた時の接続の内容の指紋（値と版の両方）を持つ
        assertThat(state.checks().get("ck_fe_state_fingerprint")).isEqualTo("(FEATURE_KEYNOTIN('NF05_INBOUND','NF05_OUTBOUND')"
                + "ORSTATENOTIN('OPEN','OPEN_PENDING_RESTART')OR(CONFIG_FINGERPRINTISNOTNULLANDCONFIG_FINGERPRINT_FORMAT"
                + "ISNOTNULL))");
        // ENT-FE-C1b: 開いた・閉じた・設定を変えた理由は履歴の行に残る（最後の1回で上書きしない）
        assertThat(mysql.get("t_feature_enablement_event").columns().get("reason").type()).isEqualTo("VARCHAR(500)");
        BackupQuiesceSchemaContractTest.TableShape setting = mysql.get("t_feature_enablement_setting");
        assertThat(setting.foreignKeys()).isEmpty();
        assertThat(setting.checks().keySet()).containsExactly("ck_fe_setting_key");
        assertThat(setting.columns().get("setting_value").type()).isEqualTo("VARCHAR(4000)");
        assertThat(setting.columns().keySet()).containsExactly("id", "tenant_id", "setting_key", "setting_value", "version",
                "changed_by", "changed_at");
        for (BackupQuiesceSchemaContractTest.TableShape table : mysql.values()) {
            assertThat(table.foreignKeys()).as("残る4表は FK を持たない").isEmpty();
            assertThat(table.columns().values()).as("残る4表は生成列を持たない").allMatch(column -> column.generated() == null);
        }
    }

    @Test
    void V203は時刻をDEFAULTで書かずSTOREDの生成列と追記専用の3表のtrigger6件を持つ() throws Exception {
        String sql = withoutComments(read(V203));
        String upper = sql.toUpperCase(Locale.ROOT);

        assertThat(upper).doesNotContain("CURRENT_TIMESTAMP").doesNotContain("NOW(").doesNotContain("LOCALTIMESTAMP")
                .doesNotContain("SYSDATE").doesNotContain("PROCEDURE").doesNotContain("FUNCTION")
                .doesNotContain("DEFINER").doesNotContain("DELIMITER").doesNotContain("BEGIN");
        assertThat(countMatches(upper, "THEN 1 ELSE NULL END\\) STORED")).isEqualTo(3);
        Matcher trigger = Pattern.compile("CREATE\\s+TRIGGER\\s+(\\w+)\\s+BEFORE\\s+(UPDATE|DELETE)\\s+ON\\s+(\\w+)\\s+"
                + "FOR\\s+EACH\\s+ROW\\s+SIGNAL\\s+SQLSTATE\\s+'45000'\\s+SET\\s+MESSAGE_TEXT\\s*=\\s*'(\\w+) is append-only';",
                Pattern.CASE_INSENSITIVE).matcher(sql);
        Map<String, List<String>> byTable = new LinkedHashMap<>();
        while (trigger.find()) {
            assertThat(trigger.group(4)).as("理由の表名").isEqualTo(trigger.group(3));
            byTable.computeIfAbsent(trigger.group(3), key -> new ArrayList<>()).add(trigger.group(2).toUpperCase(Locale.ROOT));
        }
        assertThat(countMatches(upper, "CREATE\\s+TRIGGER")).as("trigger は単文の6件だけ").isEqualTo(6);
        assertThat(byTable.keySet()).containsExactlyInAnyOrderElementsOf(APPEND_ONLY);
        byTable.values().forEach(events -> assertThat(events).containsExactly("UPDATE", "DELETE"));
        for (Path h2 : List.of(H2_VARIANT, ENGINEER_SCHEMA)) {
            String text = h2.equals(ENGINEER_SCHEMA) ? engineerSchemaSection() : read(h2);
            assertThat(withoutComments(text).toUpperCase(Locale.ROOT)).as(h2 + " は trigger を作らない")
                    .doesNotContain("TRIGGER").doesNotContain(") STORED");
        }
        assertThat(read(V203)).contains("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT=");
    }

    /**
     * ENT-FE-C1: V204 は、世代の行を上げ、開いている行だけを履歴へ {@code AUTO_CLOSED}（{@code SCHEMA_V204}）で残してから（最初の DDL の
     * 前）開放状態を作り直し、設定の値を新しい表へ移す。申請・署名の表と trigger には触れず、時刻の DEFAULT と FK を持たない。
     */
    @Test
    void V204は世代を上げて開いている行を履歴へ残してから作り直し設定の値を移し申請と署名とtriggerに触れない() throws Exception {
        String sql = withoutComments(read(V204));
        String upper = sql.toUpperCase(Locale.ROOT);
        List<String> order = List.of("INSERT INTO t_feature_enablement_generation", "INSERT INTO t_feature_enablement_event",
                "ALTER TABLE t_feature_enablement_event",
                "DROP TABLE t_feature_enablement_state;", "CREATE TABLE t_feature_enablement_state",
                "ALTER TABLE t_feature_enablement_setting",
                "RENAME TABLE t_feature_enablement_setting TO t_feature_enablement_setting_v203;",
                "CREATE TABLE t_feature_enablement_setting", "INSERT INTO t_feature_enablement_setting (",
                "DROP TABLE t_feature_enablement_setting_v203;");
        int previous = -1;
        for (String statement : order) {
            int position = sql.indexOf(statement, previous + 1);
            assertThat(position).as("V204 の文の順: " + statement).isGreaterThan(previous);
            previous = position;
        }
        assertThat(countMatches(sql, ";")).as("文は10件だけ").isEqualTo(order.size());
        assertThat(sql).contains("'AUTO_CLOSED', s.state, 'AUTO_CLOSED',").contains("'SCHEMA_V204'")
                .contains("WHERE s.state IN ('OPEN', 'OPEN_PENDING_RESTART')")
                .contains("generation = t_feature_enablement_generation.generation + 1");
        assertThat(upper).doesNotContain("CURRENT_TIMESTAMP").doesNotContain("TRIGGER").doesNotContain("REFERENCES")
                .doesNotContain("T_FEATURE_SIGN_OFF").doesNotContain("T_FEATURE_ENABLEMENT_REQUEST")
                .doesNotContain("TEMPORARY").doesNotContain("PROCEDURE");
    }

    /**
     * ENT-FE-C4: V211 は、指紋の無いまま開いている NF05 を世代・履歴・開放状態の順に閉じ（最初の DDL の前）、catalog の2行を保全中でない
     * tenant だけで消し、trigger 4件を名前で消してから、5表を子から親の順に消す。履歴・世代の表と履歴の trigger・ほかの catalog の行には
     * 触れない。
     */
    @Test
    void V211は指紋の無いNF05を閉じて履歴に残してから署名と申請の5表とtrigger4件だけを消す() throws Exception {
        String sql = withoutComments(read(V211));
        List<String> order = new ArrayList<>(List.of("INSERT INTO t_feature_enablement_generation",
                "INSERT INTO t_feature_enablement_event", "UPDATE t_feature_enablement_state",
                "DELETE FROM m_pii_data_element", "DROP TRIGGER trg_fe_bundle_member_no_update;",
                "DROP TRIGGER trg_fe_bundle_member_no_delete;", "DROP TRIGGER trg_fe_extension_no_update;",
                "DROP TRIGGER trg_fe_extension_no_delete;"));
        DROPPED.forEach(table -> order.add("DROP TABLE " + table + ";"));
        order.add("ALTER TABLE t_feature_enablement_state");
        int previous = -1;
        for (String statement : order) {
            int position = sql.indexOf(statement, previous + 1);
            assertThat(position).as("V211 の文の順: " + statement).isGreaterThan(previous);
            previous = position;
        }
        assertThat(countMatches(sql, ";")).as("文は14件だけ").isEqualTo(order.size()).isEqualTo(14);
        String unfingerprinted = "feature_key IN ('NF05_INBOUND', 'NF05_OUTBOUND') AND ";
        assertThat(countMatches(sql, Pattern.quote(unfingerprinted))).as("閉じる対象の条件は3文とも同じ").isEqualTo(3);
        assertThat(countMatches(sql, "state IN \\('OPEN', 'OPEN_PENDING_RESTART'\\)\\s+AND \\((?:s\\.)?config_fingerprint IS "
                + "NULL OR (?:s\\.)?config_fingerprint_format IS NULL\\)")).isEqualTo(3);
        assertThat(sql).contains("generation = t_feature_enablement_generation.generation + 1")
                .contains("'AUTO_CLOSED', s.state, 'AUTO_CLOSED',").contains("'SYSTEM', NULL, NULL, g.generation, NOW(6)")
                .contains("h.status = 'ACTIVE'").contains("p.pending_command_id IS NOT NULL")
                .contains("data_element_id IN ('FEATURE_SIGN_OFF_SIGNER_NAME', 'FEATURE_SIGN_OFF_DOCUMENT')");
        for (String reason : List.of("nf05.inbound.configFingerprint.missing", "nf05.outbound.configFingerprint.missing")) {
            assertThat(countMatches(sql, Pattern.quote("'" + reason + "'"))).as("理由の code は条件の code: " + reason).isEqualTo(2);
        }
        assertThat(sql.toUpperCase(Locale.ROOT)).doesNotContain("TRG_FE_EVENT").doesNotContain("IF EXISTS")
                .doesNotContain("CASCADE").doesNotContain("T_FILE_SECURITY_METADATA").doesNotContain("CREATE ")
                .doesNotContain("T_FEATURE_ENABLEMENT_SETTING").doesNotContain("CURRENT_TIMESTAMP");
        // 消す5表と trigger は、V203 が作ったものと過不足なく一致する
        String created = withoutComments(read(V203));
        for (String table : DROPPED) {
            assertThat(created).contains("CREATE TABLE " + table + " (");
        }
    }

    @Test
    void V203はmenuを管理者だけに付け権限groupのactionを足さずH2はmenuとdata_elementを入れない() throws Exception {
        String sql = withoutComments(read(V203));
        String h2 = withoutComments(read(H2_VARIANT));
        assertThat(sql).contains("SELECT 'feature-enablement', '機能の開放', '/feature-enablement', "
                + "'/api/feature-enablement', 263");
        assertThat(sql).contains("SELECT '管理者', m.id").doesNotContain("t_permission_group_action");
        // V223 で画面「機能の開放」を撤去し menu と付与の行を消すため、H2 の変種は menu の seed を置かない（表だけ）
        assertThat(h2).doesNotContain("m_menu").doesNotContain("t_role_menu").doesNotContain("t_permission_group_action");
        assertThat(sql).contains("'FEATURE_SIGN_OFF_SIGNER_NAME'").contains("'FEATURE_SIGN_OFF_DOCUMENT'");
        assertThat(h2).as("V211 が catalog の2行を消した後の形").doesNotContain("m_pii_data_element")
                .doesNotContain("FEATURE_SIGN_OFF");
    }

    @Test
    void H2のreplayはV202の変種の後にV203の変種を流しengineer_schemaは子から順に消す() throws Exception {
        String replay = read(TEST_CONFIG);
        int v202 = replay.indexOf("- classpath:sql/schema-backup-quiesce-h2.sql");
        int v203 = replay.indexOf("- classpath:sql/schema-feature-enablement-h2.sql");

        assertThat(v202).isPositive();
        assertThat(v203).as("V202 の変種の後").isGreaterThan(v202);
        assertThat(replay).doesNotContain("classpath:db/migration/V203__");
        String engineer = engineerSchemaSection();
        List<String> dropOrder = List.of("t_feature_enablement_event", "t_feature_enablement_setting",
                "t_feature_enablement_state", "t_feature_enablement_generation");
        int previous = -1;
        for (String table : dropOrder) {
            int position = engineer.indexOf("DROP TABLE IF EXISTS " + table + " CASCADE;");
            assertThat(position).as("DROP の順: " + table).isGreaterThan(previous);
            previous = position;
        }
    }

    // ---------------------------------------------------------------- H2 の上での負例

    /** ENT-FE-C1・C4: 開いている行は開いた管理者と時刻を必ず持ち、NF05 は接続の内容の指紋も持つ。設定の key は CHECK の値だけ。 */
    @Test
    void H2では開いている行に開いた管理者と時刻が要りNF05は指紋も要り設定のkeyはCHECKの値だけ() throws Exception {
        try (Connection connection = h2(); Statement st = connection.createStatement()) {
            String openedAt = "TIMESTAMP '2026-11-29 10:00:00'";
            assertRejected(st, state("NF01", "OPEN", "NULL", openedAt), "23513", "ck_fe_state_open");
            assertRejected(st, state("NF01", "OPEN", "10", "NULL"), "23513", "ck_fe_state_open");
            assertRejected(st, state("NF02", "OPEN_PENDING_RESTART", "10", openedAt), "23513", "ck_fe_state_restart");
            assertRejected(st, "INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, updated_at) VALUES "
                    + "('default', 'NF03', 'AUTO_CLOSED', " + openedAt + ")", "23513", "ck_fe_state_closed");
            assertRejected(st, "INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, closed_reason, "
                    + "closed_at, updated_at) VALUES ('default', 'NF03', 'MANUALLY_CLOSED', 'MANUAL_OTHER', " + openedAt
                    + ", " + openedAt + ")", "23513", "ck_fe_state_manual");
            assertThat(st.executeUpdate(state("NF01", "OPEN", "10", openedAt))).isEqualTo(1);
            for (String feature : List.of("NF05_INBOUND", "NF05_OUTBOUND")) {
                for (String opened : List.of("OPEN", "OPEN_PENDING_RESTART")) {
                    for (String[] missing : new String[][]{{null, null}, {"a".repeat(64), null},
                            {null, "nf05-integration-hub-inbound-v2"}}) {
                        assertRejected(st, fingerprintedState(feature, opened, missing[0], missing[1]), "23513",
                                "ck_fe_state_fingerprint");
                    }
                }
                assertThat(st.executeUpdate(fingerprintedState(feature, "OPEN_PENDING_RESTART", "a".repeat(64),
                        "nf05-integration-hub-inbound-v2"))).isEqualTo(1);
                // 閉じた行は指紋が無くてもよい（閉じる操作は指紋に触れない）
                assertThat(st.executeUpdate("UPDATE t_feature_enablement_state SET state = 'AUTO_CLOSED', closed_reason = 'X', "
                        + "closed_at = " + openedAt + ", config_fingerprint = NULL WHERE feature_key = '" + feature + "'"))
                        .isEqualTo(1);
            }
            assertRejected(st, state("NF01", "OPEN", "20", openedAt), "23505", "uk_fe_state");

            for (String key : List.of("nf02-customer-portal.visible-since", "nf06.import-admission.source-codes",
                    "nf07.dsar.due-days", "nf07.dsar.package-max-age", "nf07.dsar.identity-rule-ref")) {
                assertThat(st.executeUpdate(setting(key, "10"))).as(key).isEqualTo(1);
            }
            assertRejected(st, setting("nf02.other", "10"), "23513", "ck_fe_setting_key");
            assertRejected(st, setting("nf07.dsar.due-days", "10"), "23505", "uk_fe_setting");
            SQLException noActor = catchThrowableOfType(() -> st.executeUpdate(setting("nf07.dsar.due-days", "NULL")),
                    SQLException.class);
            assertThat((Throwable) noActor).as("変えた管理者は必須").isNotNull();
        }
    }

    // ---------------------------------------------------------------- helper

    private static String engineerSchemaSection() throws Exception {
        String engineer = read(ENGINEER_SCHEMA);
        int start = engineer.indexOf(V203_SECTION_MARKER);
        assertThat(start).as("engineer-schema-h2.sql に V203 の節がある").isNotNegative();
        // 次の版の節の見出しの前で区切る（file の末尾までを取ると、後の版の表まで V203 の表として数える。
        // V202 の契約試験が V203 を足した時に同じ形で落ちた）。
        java.util.regex.Matcher next = java.util.regex.Pattern.compile("\\n-- V(\\d+)（").matcher(engineer);
        int end = engineer.length();
        int from = start + V203_SECTION_MARKER.length();
        while (next.find(from)) {
            if (Integer.parseInt(next.group(1)) > 203) {
                end = next.start();
                break;
            }
            from = next.end();
        }
        return engineer.substring(start, end);
    }

    private static String read(Path path) throws Exception {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static String withoutComments(String sql) {
        return Pattern.compile("--[^\\n]*").matcher(sql).replaceAll("");
    }

    /** V204 の履歴の列の追加を、V203 の定義に重ねる（表の末尾。{@code parse} は CREATE TABLE だけを読む）。 */
    private static void addEventReason(Map<String, BackupQuiesceSchemaContractTest.Column> columns) throws Exception {
        Matcher added = Pattern.compile("ALTER TABLE t_feature_enablement_event\\s+ADD COLUMN (\\w+) (VARCHAR\\(\\d+\\)) NULL "
                + "COMMENT '[^']+';").matcher(withoutComments(read(V204)));
        assertThat(added.find()).as("V204 は履歴に理由の列だけを足す").isTrue();
        assertThat(columns.put(added.group(1), new BackupQuiesceSchemaContractTest.Column(added.group(2), true, null, false)))
                .as("V203 に無い列").isNull();
        assertThat(added.find()).isFalse();
    }

    /** V211 の表の削除と CHECK の追加を重ねる（{@code parse} は CREATE TABLE だけを読む）。 */
    private static void removeSignOff(Map<String, BackupQuiesceSchemaContractTest.TableShape> tables) throws Exception {
        String sql = withoutComments(read(V211));
        Matcher dropped = Pattern.compile("DROP TABLE (\\w+);").matcher(sql);
        List<String> names = new ArrayList<>();
        while (dropped.find()) {
            names.add(dropped.group(1));
        }
        assertThat(names).containsExactlyElementsOf(DROPPED);
        assertThat(tables.keySet()).containsAll(names);
        names.forEach(tables::remove);
        // 足した CHECK は、CREATE TABLE と同じ読み方で読む
        Matcher check = Pattern.compile("ALTER TABLE t_feature_enablement_state\\s+ADD (CONSTRAINT \\w+ CHECK \\(.*\\));",
                Pattern.DOTALL).matcher(sql);
        assertThat(check.find()).as("V211 は開放状態に CHECK だけを足す").isTrue();
        tables.get("t_feature_enablement_state").checks().putAll(BackupQuiesceSchemaContractTest.parse(
                "CREATE TABLE x (\n" + check.group(1) + "\n);").get("x").checks());
    }

    private static int countMatches(String text, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    /** H2 変種の表の部分だけ（seed の m_menu は素の H2 に無い）を作る。 */
    private static Connection h2() throws Exception {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:fe_contract_"
                + UUID.randomUUID().toString().replace("-", "") + ";MODE=MySQL", "sa", "");
        String script = read(H2_VARIANT);
        ScriptUtils.executeSqlScript(connection, new ByteArrayResource(script.getBytes(StandardCharsets.UTF_8)));
        return connection;
    }

    private static void assertRejected(Statement st, String sql, String sqlState, String constraint) {
        SQLException rejected = catchThrowableOfType(() -> st.executeUpdate(sql), SQLException.class);
        assertThat((Throwable) rejected).as(constraint + ": " + sql).isNotNull();
        assertThat(rejected.getSQLState()).as(rejected.getMessage()).isEqualTo(sqlState);
        assertThat(rejected.getMessage()).containsIgnoringCase(constraint);
    }

    private static String state(String feature, String value, String openedBy, String openedAt) {
        return "INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, opened_by, opened_at, updated_at) "
                + "VALUES ('default', '" + feature + "', '" + value + "', " + openedBy + ", " + openedAt
                + ", TIMESTAMP '2026-11-29 10:00:00')";
    }

    private static String fingerprintedState(String feature, String value, String fingerprint, String format) {
        return "INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, opened_by, opened_at, config_fingerprint, "
                + "config_fingerprint_format, updated_at) VALUES ('default', '" + feature + "', '" + value + "', 10, "
                + "TIMESTAMP '2026-11-29 10:00:00', " + (fingerprint == null ? "NULL" : "'" + fingerprint + "'") + ", "
                + (format == null ? "NULL" : "'" + format + "'") + ", TIMESTAMP '2026-11-29 10:00:00')";
    }

    private static String setting(String key, String changedBy) {
        return "INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, changed_by, changed_at) "
                + "VALUES ('default', '" + key + "', NULL, " + changedBy + ", TIMESTAMP '2026-11-29 10:00:00')";
    }
}
