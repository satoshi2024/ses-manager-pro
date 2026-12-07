package com.ses.migrator;

import com.ses.migrator.DatabaseAccount.Plan;
import com.ses.migrator.DatabaseAccount.Role;
import com.ses.migrator.DatabaseAccount.State;
import com.ses.migrator.DatabaseAccount.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 利用者の今の状態から決める文（DB 不要）。自動で直す物と、直さずに拒む物の境。 */
class DatabaseAccountTest {

    private static final String PASSWORD = "Zq9-secret_value~1";
    private static final String HOST = "10.0.0.0/16";
    private static final DatabaseAccount APP = new DatabaseAccount(Role.APP, "ses_app", HOST, DatabasePrivileges.APPLICATION, PASSWORD);
    private static final DatabaseAccount MIGRATOR =
            new DatabaseAccount(Role.MIGRATOR, "ses_migrator", HOST, DatabasePrivileges.MIGRATOR, PASSWORD);
    private static final DatabaseAccount APPENDER =
            new DatabaseAccount(Role.APP, "ses_journal_appender", HOST, Set.of(), DatabasePrivileges.JOURNAL_APPENDER, PASSWORD);
    private static final List<String> APPENDER_GRANTS = List.of(
            "GRANT USAGE ON *.* TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT ON `privacy_journal`.`flyway_schema_history_privacy_journal` TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_action` TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_command` TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_event` TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT, INSERT, UPDATE ON `privacy_journal`.`pj_head` TO `ses_journal_appender`@`10.0.0.0/16`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_lease` TO `ses_journal_appender`@`10.0.0.0/16`");
    private static final String USAGE = "GRANT USAGE ON *.* TO `ses_app`@`10.0.0.0/16`";
    private static final String FULL = "GRANT SELECT, INSERT, UPDATE, DELETE ON `ses\\_manager\\_db`.* TO `ses_app`@`10.0.0.0/16`";

    @Test
    void いない利用者は暗号化を必須にして作り決めた権限だけを付ける() {
        Plan plan = APP.plan(State.absent(0), "ses_manager_db", true);
        assertThat(plan.refusals()).isEmpty();
        assertThat(sql(plan)).containsExactly(
                "CREATE USER 'ses_app'@'10.0.0.0/16' IDENTIFIED WITH caching_sha2_password BY '" + PASSWORD + "' REQUIRE SSL",
                "GRANT DELETE, INSERT, SELECT, UPDATE ON `ses\\_manager\\_db`.* TO 'ses_app'@'10.0.0.0/16'");
        assertThat(MIGRATOR.plan(State.absent(0), "ses_manager_db", true).statements().get(1).sql()).isEqualTo("GRANT "
                + DatabasePrivileges.describe(DatabasePrivileges.MIGRATOR) + " ON `ses\\_manager\\_db`.* TO 'ses_migrator'@'10.0.0.0/16'");
        // partial_revokes が有効な server は、名前を文字どおりに読む
        assertThat(sql(APP.plan(State.absent(0), "ses_manager_db", false)).get(1)).contains("ON `ses_manager_db`.* TO");
    }

    /** 何度実行しても同じ: 期待どおりなら、文は1つも無い。 */
    @Test
    void 期待どおりなら何もしない() {
        for (String grant : List.of(FULL, FULL.replace("\\_", "_"))) {
            Plan plan = APP.plan(existing(USAGE, grant), "ses_manager_db", true);
            assertThat(plan.refusals()).isEmpty();
            assertThat(plan.statements()).isEmpty();
        }
    }

    @Test
    void 対象のschemaへの権限の過不足だけを直す() {
        assertThat(sql(APP.plan(existing(USAGE, FULL.replace("INSERT, ", "")), "ses_manager_db", true)))
                .containsExactly("GRANT INSERT ON `ses\\_manager\\_db`.* TO 'ses_app'@'10.0.0.0/16'");
        assertThat(sql(APP.plan(existing(USAGE, FULL.replace("SELECT", "SELECT, DROP, TRIGGER")), "ses_manager_db", true)))
                .containsExactly("REVOKE DROP, TRIGGER ON `ses\\_manager\\_db`.* FROM 'ses_app'@'10.0.0.0/16'");
        assertThat(sql(APP.plan(existing(USAGE), "ses_manager_db", true)))
                .containsExactly("GRANT DELETE, INSERT, SELECT, UPDATE ON `ses\\_manager\\_db`.* TO 'ses_app'@'10.0.0.0/16'");
        // 今ある書き方のまま直す（別の書き方の行を増やさない）
        assertThat(sql(APP.plan(existing(USAGE, FULL.replace("\\_", "_").replace("DELETE ON", "DELETE, ALTER ON")), "ses_manager_db", true)))
                .containsExactly("REVOKE ALTER ON `ses_manager_db`.* FROM 'ses_app'@'10.0.0.0/16'");
    }

    @Test
    void 暗号化が必須でなければ必須にする() {
        State state = new State(true, 0, "caching_sha2_password", "", false, false, false, "", grants(USAGE, FULL));
        assertThat(sql(APP.plan(state, "ses_manager_db", true))).containsExactly("ALTER USER 'ses_app'@'10.0.0.0/16' REQUIRE SSL");
    }

    /** 名前を間違えて、管理用や他の product の利用者の権限を剥がさない。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "GRANT SELECT, INSERT, CREATE USER ON *.* TO `ses_app`@`10.0.0.0/16`",
            "GRANT SYSTEM_USER ON *.* TO `ses_app`@`10.0.0.0/16`",
            "GRANT ALL PRIVILEGES ON `other`.* TO `ses_app`@`10.0.0.0/16`",
            "GRANT SELECT ON `ses_manager_db`.`sys_user` TO `ses_app`@`10.0.0.0/16`",
            "GRANT EXECUTE ON PROCEDURE `ses_manager_db`.`p` TO `ses_app`@`10.0.0.0/16`",
            "GRANT `rds_superuser_role`@`%` TO `ses_app`@`10.0.0.0/16`",
            "GRANT PROXY ON ``@`` TO `ses_app`@`10.0.0.0/16` WITH GRANT OPTION",
            "GRANT SELECT ON `ses_manager_db`.* TO `ses_app`@`10.0.0.0/16` WITH GRANT OPTION",
            "REVOKE INSERT ON `mysql`.* FROM `ses_app`@`10.0.0.0/16`"})
    void 対象のschemaの外の権限があれば直さずに拒む(String extra) {
        Plan plan = APP.plan(existing(USAGE, FULL, extra), "ses_manager_db", true);
        assertThat(plan.refusals()).isNotEmpty();
        assertThat(sql(plan)).noneMatch(sql -> sql.startsWith("REVOKE ALL") || sql.contains("ON *.*") || sql.contains("DROP USER"));
    }

    /** {@code ALL PRIVILEGES} を REVOKE すると、要る権限まで外れて動いている app が止まる。何を外せばよいかを案内して拒む。 */
    @Test
    void 全ての権限が付いていれば直さずに外す物を案内する() {
        for (DatabaseAccount account : List.of(APP, MIGRATOR)) {
            for (String form : List.of("ses\\_manager\\_db", "ses_manager_db")) {
                Plan plan = account.plan(existing(USAGE, "GRANT ALL PRIVILEGES ON `" + form + "`.* TO `ses_app`@`10.0.0.0/16`"), "ses_manager_db", true);
                assertThat(plan.refusals()).singleElement().satisfies(refusal -> {
                    assertThat(refusal).contains("ALL PRIVILEGES").contains(" ON `" + form + "`.* FROM").contains("REVOKE ALL PRIVILEGES は使わないで");
                    String revoke = refusal.substring(refusal.indexOf("REVOKE ") + 7, refusal.indexOf(" ON `"));
                    Set<String> left = new java.util.TreeSet<>(DatabasePrivileges.SCHEMA_ALL);
                    Set.of(revoke.split(", ")).forEach(name -> assertThat(left.remove(name)).as("付いている権限だけを外す: %s", name).isTrue());
                    assertThat(left).as("案内のとおりに外すと、決めた権限がちょうど残る").isEqualTo(new java.util.TreeSet<>(account.privileges()));
                });
                assertThat(plan.statements()).as("拒む時は、直す文（create で直せる違い）を並べない").isEmpty();
            }
        }
    }

    @Test
    void 利用者の形が期待と違えば直さずに拒む() {
        DatabasePrivileges.Reading grants = grants(USAGE, FULL);
        for (State state : List.of(new State(true, 0, "mysql_native_password", "ANY", false, false, false, "", grants),
                new State(true, 0, "caching_sha2_password", "X509", false, false, false, "", grants),
                new State(true, 0, "caching_sha2_password", "ANY", true, false, false, "", grants),
                new State(true, 0, "caching_sha2_password", "ANY", false, true, false, "", grants),
                new State(true, 1, "caching_sha2_password", "ANY", false, false, false, "", grants),
                new State(true, 0, "caching_sha2_password", "ANY", false, false, false, "password の期限 90 日", grants),
                new State(true, 0, "caching_sha2_password", "ANY", false, false, false, "", grants(FULL)),
                new State(true, 0, "caching_sha2_password", "ANY", false, false, false, "", grants(USAGE, FULL, FULL.replace("\\_", "_"))),
                State.absent(1))) {
            assertThat(APP.plan(state, "ses_manager_db", true).refusals()).as(state.toString()).isNotEmpty();
        }
    }

    /** どの状態でも、利用者を削除・改名せず、password を替えない。 */
    @Test
    void 利用者を削除せずpasswordを替えない() {
        for (State state : List.of(existing(USAGE, FULL), existing(USAGE), existing(USAGE, FULL.replace("SELECT", "SELECT, DROP")),
                new State(true, 0, "caching_sha2_password", "", false, false, true, "", grants(USAGE)))) {
            for (String sql : sql(APP.plan(state, "ses_manager_db", true))) {
                assertThat(sql).doesNotContain("DROP USER").doesNotContain("RENAME").doesNotContain("IDENTIFIED").doesNotContain(PASSWORD)
                        .doesNotContain("PASSWORD").doesNotContain("REVOKE ALL");
            }
        }
        assertThat(APP.rotate().sql()).isEqualTo("ALTER USER 'ses_app'@'10.0.0.0/16' IDENTIFIED BY '" + PASSWORD + "' RETAIN CURRENT PASSWORD");
        assertThat(APP.keepOnly()).extracting(Statement::sql).containsExactly("ALTER USER 'ses_app'@'10.0.0.0/16' IDENTIFIED BY '" + PASSWORD + "'",
                "ALTER USER 'ses_app'@'10.0.0.0/16' DISCARD OLD PASSWORD");
    }

    /**
     * 前の password を使えなくする時は、渡された password を今の password にしてから捨てる。RETAIN を付けないので、1つ目の文では前の password が
     * 変わらず、前の password と今の password のどちらを渡しても、残るのは渡した物だけになる（動いている app が使う物を捨てない）。
     */
    @Test
    void 前のpasswordを捨てる時は渡されたpasswordだけを残す() {
        List<Statement> statements = APP.keepOnly();
        assertThat(statements).hasSize(2);
        assertThat(statements.get(0).sql()).doesNotContain("RETAIN").doesNotContain("WITH").endsWith(" IDENTIFIED BY '" + PASSWORD + "'");
        assertThat(statements.get(0).interrupted()).as("1つ目の失敗は、何も変わっていない").isNull();
        assertThat(statements.get(1).interrupted()).as("2つの文の間で止まった時の案内").contains("渡された password").contains("同じ命令を同じ引数で")
                .contains("snapshot から戻さず");
    }

    /** 保全の記録の DB の app 用の利用者: 表ごとの権限だけで作り、何度実行しても同じ。足りない権限だけを付け、余分な権限は外さずに拒む。 */
    @Test
    void 表の単位の利用者はいなければ表ごとの権限で作り期待どおりなら何もしない() {
        Plan plan = APPENDER.plan(State.absent(0), "privacy_journal", true);
        assertThat(plan.refusals()).isEmpty();
        assertThat(sql(plan)).containsExactly(
                "CREATE USER 'ses_journal_appender'@'10.0.0.0/16' IDENTIFIED WITH caching_sha2_password BY '" + PASSWORD + "' REQUIRE SSL",
                "GRANT SELECT ON `privacy_journal`.`flyway_schema_history_privacy_journal` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT ON `privacy_journal`.`pj_action` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT ON `privacy_journal`.`pj_command` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT ON `privacy_journal`.`pj_event` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT, UPDATE ON `privacy_journal`.`pj_head` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT ON `privacy_journal`.`pj_lease` TO 'ses_journal_appender'@'10.0.0.0/16'");
        assertThat(sql(plan)).noneMatch(sql -> sql.contains("DELETE") || sql.contains("`privacy_journal`.*") || sql.contains("ON *.*"));
        // partial_revokes の有無で表の単位の GRANT の書き方は変わらない（表の単位では下線は文字どおり）
        assertThat(sql(APPENDER.plan(State.absent(0), "privacy_journal", false))).isEqualTo(sql(plan));

        Plan same = APPENDER.plan(appender(APPENDER_GRANTS), "privacy_journal", true);
        assertThat(same.refusals()).isEmpty();
        assertThat(same.statements()).isEmpty();
    }

    @Test
    void 表の単位の利用者は足りない権限だけを付け余分な権限は外さずに拒む() {
        List<String> missing = APPENDER_GRANTS.stream().filter(line -> !line.contains("`pj_lease`"))
                .map(line -> line.replace("SELECT, INSERT, UPDATE ON", "SELECT, INSERT ON")).toList();
        assertThat(sql(APPENDER.plan(appender(missing), "privacy_journal", true))).containsExactly(
                "GRANT UPDATE ON `privacy_journal`.`pj_head` TO 'ses_journal_appender'@'10.0.0.0/16'",
                "GRANT INSERT, SELECT ON `privacy_journal`.`pj_lease` TO 'ses_journal_appender'@'10.0.0.0/16'");

        List<String> extra = APPENDER_GRANTS.stream().map(line -> line.replace("SELECT, INSERT ON `privacy_journal`.`pj_event`",
                "SELECT, INSERT, DELETE ON `privacy_journal`.`pj_event`")).toList();
        Plan refused = APPENDER.plan(appender(extra), "privacy_journal", true);
        assertThat(refused.refusals()).singleElement().asString().contains("pj_event の DELETE").contains("自動では外しません")
                .contains("REVOKE <権限> ON `privacy_journal`.`<表>` FROM");
        assertThat(sql(refused)).noneMatch(sql -> sql.startsWith("REVOKE"));

        for (String irregular : List.of("GRANT SELECT ON `privacy_journal`.* TO `ses_journal_appender`@`10.0.0.0/16`",
                "GRANT SELECT ON `privacy\\_journal`.* TO `ses_journal_appender`@`10.0.0.0/16`",
                "GRANT INSERT ON *.* TO `ses_journal_appender`@`10.0.0.0/16`",
                "GRANT UPDATE (`seq`) ON `privacy_journal`.`pj_event` TO `ses_journal_appender`@`10.0.0.0/16`",
                "GRANT SELECT ON `ses_manager_db`.`sys_user` TO `ses_journal_appender`@`10.0.0.0/16`",
                "GRANT `rds_superuser_role`@`%` TO `ses_journal_appender`@`10.0.0.0/16`")) {
            List<String> lines = new java.util.ArrayList<>(APPENDER_GRANTS);
            lines.add(irregular);
            Plan plan = APPENDER.plan(appender(lines), "privacy_journal", true);
            assertThat(plan.refusals()).as(irregular).isNotEmpty();
            assertThat(sql(plan)).as(irregular).noneMatch(sql -> sql.startsWith("REVOKE") || sql.contains("DROP USER"));
        }
        // 利用者の形（lock・方式・別の接続元）は、schema の単位の利用者と同じく直さずに拒む
        DatabasePrivileges.Reading grants = DatabasePrivileges.readTables("privacy_journal", APPENDER_GRANTS);
        for (State state : List.of(new State(true, 0, "mysql_native_password", "ANY", false, false, false, "", grants),
                new State(true, 0, "caching_sha2_password", "ANY", true, false, false, "", grants),
                new State(true, 1, "caching_sha2_password", "ANY", false, false, false, "", grants), State.absent(1))) {
            assertThat(APPENDER.plan(state, "privacy_journal", true).refusals()).as(state.toString()).isNotEmpty();
        }
        assertThat(sql(APPENDER.plan(new State(true, 0, "caching_sha2_password", "", false, false, false, "", grants), "privacy_journal", true)))
                .containsExactly("ALTER USER 'ses_journal_appender'@'10.0.0.0/16' REQUIRE SSL");
    }

    @Test
    void passwordは文の題名にも文字列にも出ない() {
        for (Statement statement : List.of(APP.plan(State.absent(0), "x", true).statements().get(0), APP.rotate(), APP.keepOnly().get(0),
                APP.keepOnly().get(1))) {
            assertThat(statement.title() + statement).doesNotContain(PASSWORD);
        }
        assertThat(APP.toString()).doesNotContain(PASSWORD).doesNotContain("ses_app");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.0/16", "10.20.30.0/24", "172.16.0.0/16", "172.31.255.0/24", "192.168.0.0/16", "100.64.0.0/16", "10.0.0.5/32"})
    void privateな範囲は通す(String host) throws Exception {
        assertThat(DatabaseAccount.host("client-cidr", host)).isEqualTo(host);
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "", "10.0.0.0", "10.0.0.0/8", "10.0.0.0/15", "10.0.0.1/16", "10.0.0.0/33", "0.0.0.0/0", "0.0.0.0/16", "8.8.0.0/16",
            "172.32.0.0/16", "172.15.0.0/16", "192.169.0.0/16", "100.128.0.0/16", "10.0.0.256/32", "10.00.0.0/16", "10.0.0.0/016",
            "10.0.0.0/255.255.0.0", "10.0.0.0/16' OR '1", "localhost", "fd00::/48", "10.0.0.0/16 "})
    void どこからでも接続できる書き方と誤りは拒む(String host) {
        assertThatThrownBy(() -> DatabaseAccount.host("client-cidr", host)).isInstanceOfSatisfying(MigratorException.class,
                failure -> assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE)).hasMessageNotContaining("OR '1");
    }

    @Test
    void 接続元が範囲に入るかを確かめる() {
        assertThat(DatabaseAccount.contains("10.0.0.0/16", "10.0.255.255")).isTrue();
        assertThat(DatabaseAccount.contains("10.0.0.0/16", "10.1.0.0")).isFalse();
        assertThat(DatabaseAccount.contains("10.0.5.0/24", "10.0.4.255")).isFalse();
        assertThat(DatabaseAccount.contains("10.0.0.5/32", "10.0.0.5")).isTrue();
        assertThat(DatabaseAccount.contains("10.0.0.5/32", "10.0.0.4")).isFalse();
        assertThat(DatabaseAccount.contains("192.168.128.0/17", "192.168.200.1")).isTrue();
        for (String name : List.of("ip-10-0-1-2.ap-northeast-1.compute.internal", "localhost", "", "fd00::1")) {
            assertThat(DatabaseAccount.contains("10.0.0.0/16", name)).as("名前では確かめられない").isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "ROOT", "rdsadmin", "rds_superuser_role'", "mysql.sys", "", "1user", "a b", "a'b", "a@b", "a`b", "a-b",
            "abcdefghijklmnopqrstuvwxyz1234567"})
    void 管理用の名前と使えない名前は拒む(String name) {
        assertThatThrownBy(() -> DatabaseAccount.name("app-user", name)).isInstanceOf(MigratorException.class);
    }

    @Test
    void passwordは文の中で意味を持つ文字を含まない() throws Exception {
        String all = "!#$%&()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[]^_abcdefghijklmnopqrstuvwxyz{|}~";
        assertThat(DatabaseAccount.password(environment(all), MigratorEnvironment.APP_PASSWORD)).isEqualTo(all);
        for (String bad : List.of("'", "\"", "\\", "`", " ", "\t", "\n", "\u0000", "あ", "é", "\u007f")) {
            assertThatThrownBy(() -> DatabaseAccount.password(environment("Abcdefgh" + bad + "ijklmnop"), MigratorEnvironment.APP_PASSWORD))
                    .as("文字 %s", (int) bad.charAt(0)).isInstanceOfSatisfying(MigratorException.class,
                            failure -> assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE)).hasMessageNotContaining("Abcdefgh");
        }
        for (String length : List.of("Abcdefghij1", "A".repeat(129))) {
            assertThatThrownBy(() -> DatabaseAccount.password(environment(length), MigratorEnvironment.APP_PASSWORD)).isInstanceOf(MigratorException.class);
        }
    }

    private static MigratorEnvironment environment(String password) throws MigratorException {
        return MigratorEnvironment.checked(Map.of(MigratorEnvironment.APP_PASSWORD, password), Set.of(MigratorEnvironment.APP_PASSWORD));
    }

    private static List<String> sql(Plan plan) {
        return plan.statements().stream().map(Statement::sql).toList();
    }

    private static State appender(List<String> grants) {
        return new State(true, 0, "caching_sha2_password", "ANY", false, false, false, "", DatabasePrivileges.readTables("privacy_journal", grants));
    }

    private static State existing(String... grants) {
        return new State(true, 0, "caching_sha2_password", "ANY", false, false, false, "", grants(grants));
    }

    private static DatabasePrivileges.Reading grants(String... lines) {
        return DatabasePrivileges.read("ses_manager_db", List.of(lines));
    }
}
