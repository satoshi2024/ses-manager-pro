package com.ses.migrator;

import com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** DB の利用者の権限の照合（DB 不要）。期待の一覧は code が原本で、配備手順書・Journal の設計の記述と一致する。 */
class DatabasePrivilegesTest {

    private static final String USAGE = "GRANT USAGE ON *.* TO `ses_migrator`@`%`";
    private static final String FULL = "GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, "
            + "CREATE TEMPORARY TABLES, EXECUTE, CREATE ROUTINE, ALTER ROUTINE, TRIGGER ON `ses_manager_db`.* TO `ses_migrator`@`%`";

    @Test
    void 期待の一覧は配備手順書とJournalの設計の記述と一致する() throws Exception {
        String runbook = Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md"));
        assertThat(DatabasePrivileges.MIGRATOR).hasSize(14)
                .isEqualTo(listed(runbook, "\\*\\*migrator account\\*\\*[^\\n]*\\n\\s*- 対象schemaへの `([A-Z, ]+)`"));
        assertThat(runbook).contains("への上の14権限だけ");
        assertThat(DatabasePrivileges.APPLICATION).hasSize(4)
                .isEqualTo(listed(runbook, "\\*\\*アプリ account\\*\\*: 対象schemaへの `([A-Z, ]+)`"));
        String journal = Files.readString(Path.of(".kiro/specs/privacy-retention-dsar/journal-witness-grant-design.md"));
        assertThat(DatabasePrivileges.JOURNAL_MIGRATOR).hasSize(9)
                .isEqualTo(listed(journal, "GRANT ([A-Z, ]+)\\s+ON privacy_journal\\.\\* TO 'nf07_journal_migrator'"));
    }

    @Test
    void ちょうど14の権限なら通り下線の書き方の違いも受け付ける() {
        assertThat(problems(USAGE, FULL)).isEmpty();
        assertThat(problems(USAGE, FULL.replace("`ses_manager_db`", "`ses\\_manager\\_db`"))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "DROP", "REFERENCES", "INDEX", "ALTER",
            "CREATE TEMPORARY TABLES", "EXECUTE", "CREATE ROUTINE", "ALTER ROUTINE", "TRIGGER"})
    void 権限が1つでも足りなければ拒む(String missing) {
        String list = Arrays.stream(FULL.substring("GRANT ".length(), FULL.indexOf(" ON ")).split(", "))
                .filter(name -> !name.equals(missing)).reduce((left, right) -> left + ", " + right).orElseThrow();

        assertThat(problems(USAGE, "GRANT " + list + FULL.substring(FULL.indexOf(" ON "))))
                .singleElement().asString().isEqualTo("足りない権限: " + missing);
    }

    @Test
    void 余分な権限と全ての権限と全局の権限とrole等を拒む() {
        assertThat(problems(USAGE, FULL.replace("TRIGGER ON", "TRIGGER, EVENT ON"))).containsExactly("余分な権限: EVENT");
        assertThat(problems(USAGE, "GRANT ALL PRIVILEGES ON `ses_manager_db`.* TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems("GRANT PROCESS ON *.* TO `ses_migrator`@`%`", FULL)).isNotEmpty();
        assertThat(problems("GRANT ALL PRIVILEGES ON *.* TO `ses_migrator`@`%`", FULL)).isNotEmpty();
        assertThat(problems(USAGE, "GRANT SET_ANY_DEFINER ON *.* TO `ses_migrator`@`%`", FULL)).isNotEmpty();
        assertThat(problems(USAGE, FULL + " WITH GRANT OPTION")).anyMatch(text -> text.contains("GRANT OPTION"));
        assertThat(problems(USAGE + " WITH GRANT OPTION", FULL)).anyMatch(text -> text.contains("GRANT OPTION"));
        assertThat(problems(USAGE, FULL, "GRANT `rds_superuser_role`@`%` TO `ses_migrator`@`%`"))
                .anyMatch(text -> text.contains("role"));
        assertThat(problems(USAGE, FULL, "GRANT SELECT ON `other`.* TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems(USAGE, FULL, "GRANT SELECT ON `mysql`.`user` TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems(USAGE, FULL, "GRANT SELECT (`password`) ON `ses_manager_db`.`sys_user` TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems(USAGE, FULL, "GRANT PROXY ON ``@`` TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems(USAGE, FULL, "REVOKE SELECT ON `ses_manager_db`.* FROM `ses_migrator`@`%`"))
                .anyMatch(text -> text.contains("取消し"));
        assertThat(problems(USAGE, "GRANT SELECT ON `ses%`.* TO `ses_migrator`@`%`")).isNotEmpty();
        assertThat(problems(FULL)).as("USAGE の行が無い").isNotEmpty();
        assertThat(problems()).isNotEmpty();
    }

    @Test
    void app用の利用者と管理用の利用者とroleを拒む() {
        String application = "GRANT SELECT, INSERT, UPDATE, DELETE ON `ses_manager_db`.* TO `ses_app`@`%`";
        assertThat(problems(USAGE, application)).singleElement().asString().startsWith("足りない権限: ");
        assertThat(DatabasePrivileges.problems(DatabasePrivileges.APPLICATION, "ses_manager_db", List.of(USAGE, application),
                "ses_app@%", "NONE", "")).isEmpty();
        assertThat(DatabasePrivileges.problems(DatabasePrivileges.APPLICATION, "ses_manager_db", List.of(USAGE, FULL),
                "ses_app@%", "NONE", "")).singleElement().asString().startsWith("余分な権限: ");
        for (String user : List.of("root@localhost", "rdsadmin@localhost", "RDSADMIN@%", "@%")) {
            assertThat(DatabasePrivileges.problems(DatabasePrivileges.MIGRATOR, "ses_manager_db", List.of(USAGE, FULL), user,
                    "NONE", "")).as(user).singleElement().asString().contains("管理用の利用者");
        }
        assertThat(DatabasePrivileges.problems(DatabasePrivileges.MIGRATOR, "ses_manager_db", List.of(USAGE, FULL),
                "ses_migrator@%", "`r`@`%`", "")).singleElement().asString().contains("role");
        assertThat(DatabasePrivileges.problems(DatabasePrivileges.MIGRATOR, "ses_manager_db", List.of(USAGE, FULL),
                "ses_migrator@%", "NONE", "`r`@`%`")).singleElement().asString().contains("mandatory_roles");
    }

    /**
     * 保全の記録の DB の app 用の利用者の表ごとの権限は、app の起動時の検査（{@code PrivacyJournalStartupVerifier} の appender の許可集合）と、
     * Journal の設計の GRANT と同じ。どの表にも DELETE は無く、UPDATE は先頭の表（pj_head）だけ。
     */
    @Test
    void 保全の記録のapp用の利用者の表の権限はappの起動時の検査とJournalの設計と同じ() throws Exception {
        assertThat(ReflectionTestUtils.getField(PrivacyJournalStartupVerifier.class, "APPENDER_TABLE_PRIVILEGES"))
                .isEqualTo(DatabasePrivileges.JOURNAL_APPENDER);
        Map<String, Set<String>> design = new TreeMap<>();
        Matcher grants = Pattern.compile("GRANT ([A-Z, ]+?)\\s+ON privacy_journal\\.(\\w+)\\s+TO 'nf07_journal_appender'")
                .matcher(Files.readString(Path.of(".kiro/specs/privacy-retention-dsar/journal-witness-grant-design.md")));
        while (grants.find()) {
            Set<String> names = new TreeSet<>();
            for (String name : grants.group(1).split(",")) {
                names.add(name.strip());
            }
            design.put(grants.group(2), names);
        }
        assertThat(design).hasSize(6).isEqualTo(DatabasePrivileges.JOURNAL_APPENDER);
        DatabasePrivileges.JOURNAL_APPENDER.forEach((table, names) -> {
            assertThat(names).as(table).doesNotContain("DELETE", "DROP", "ALTER", "CREATE", "TRIGGER");
            assertThat(names.contains("UPDATE")).as(table).isEqualTo(table.equals("pj_head"));
        });
    }

    @Test
    void 表の単位の利用者は決めた表の権限とちょうど同じ時だけ通る() {
        assertThat(tableProblems(APPENDER_USAGE)).isEmpty();
        assertThat(tableProblems(APPENDER_USAGE.replace("`pj_head`", "`PJ_HEAD`"))).as("表の名前の大小は区別しない").isEmpty();
        assertThat(tableProblems(APPENDER_USAGE.replace("SELECT, INSERT, UPDATE ON", "SELECT, INSERT ON")))
                .containsExactly("足りない権限: pj_head の UPDATE");
        assertThat(tableProblems(APPENDER_USAGE.subList(0, 6))).containsExactly("足りない権限: pj_lease の INSERT, SELECT");
        assertThat(tableProblems(APPENDER_USAGE.replace("GRANT SELECT, INSERT ON `privacy_journal`.`pj_event`", "GRANT SELECT, INSERT, DELETE ON `privacy_journal`.`pj_event`")))
                .containsExactly("余分な権限: pj_event の DELETE");
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT SELECT ON `privacy_journal`.`pj_extra` TO `ses_journal_appender`@`%`")))
                .containsExactly("余分な権限: pj_extra の SELECT");
    }

    @Test
    void 表の単位の利用者のschemaの単位と全局と列とroleと渡せる権限を拒む() {
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT SELECT ON `privacy_journal`.* TO `ses_journal_appender`@`%`")))
                .singleElement().asString().contains("schema の単位の権限").contains("REVOKE SELECT ON `privacy_journal`.* FROM");
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT SELECT ON `privacy\\_journal`.* TO `ses_journal_appender`@`%`")))
                .singleElement().asString().contains("schema の単位の権限");
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT PROCESS ON *.* TO `ses_journal_appender`@`%`"))).singleElement().asString().contains("ON *.*");
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT UPDATE (`seq`) ON `privacy_journal`.`pj_event` TO `ses_journal_appender`@`%`"))).isNotEmpty();
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT SELECT ON `ses_manager_db`.`sys_user` TO `ses_journal_appender`@`%`"))).isNotEmpty();
        assertThat(tableProblems(APPENDER_USAGE.and("GRANT `rds_superuser_role`@`%` TO `ses_journal_appender`@`%`")))
                .anyMatch(text -> text.contains("role"));
        assertThat(tableProblems(APPENDER_USAGE.replace("ON `privacy_journal`.`pj_lease` TO `ses_journal_appender`@`%`",
                "ON `privacy_journal`.`pj_lease` TO `ses_journal_appender`@`%` WITH GRANT OPTION"))).anyMatch(text -> text.contains("GRANT OPTION"));
        assertThat(tableProblems(APPENDER_USAGE.subList(1, 7).and())).as("USAGE の行が無い").singleElement().asString().contains("GRANT USAGE");
        assertThat(DatabasePrivileges.tableProblems(DatabasePrivileges.JOURNAL_APPENDER, "privacy_journal", APPENDER_USAGE.lines(), "root@localhost", "NONE", ""))
                .singleElement().asString().contains("管理用の利用者");
        assertThat(DatabasePrivileges.tableProblems(DatabasePrivileges.JOURNAL_APPENDER, "privacy_journal", APPENDER_USAGE.lines(),
                "ses_journal_appender@%", "`r`@`%`", "")).singleElement().asString().contains("role");
    }

    /** {@code SHOW GRANTS} の、保全の記録の DB の app 用の利用者のちょうどの形（MySQL 8.4 の書き方）。 */
    private static final Grants APPENDER_USAGE = new Grants(List.of(
            "GRANT USAGE ON *.* TO `ses_journal_appender`@`%`",
            "GRANT SELECT ON `privacy_journal`.`flyway_schema_history_privacy_journal` TO `ses_journal_appender`@`%`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_action` TO `ses_journal_appender`@`%`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_command` TO `ses_journal_appender`@`%`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_event` TO `ses_journal_appender`@`%`",
            "GRANT SELECT, INSERT, UPDATE ON `privacy_journal`.`pj_head` TO `ses_journal_appender`@`%`",
            "GRANT SELECT, INSERT ON `privacy_journal`.`pj_lease` TO `ses_journal_appender`@`%`"));

    /** 試験の中で行を差し替える、{@code SHOW GRANTS} の行の一覧。 */
    private record Grants(List<String> lines) {

        Grants replace(String from, String to) {
            List<String> replaced = lines.stream().map(line -> line.replace(from, to)).toList();
            assertThat(replaced).as("差し替える文字列が無い: " + from).isNotEqualTo(lines);
            return new Grants(replaced);
        }

        Grants and(String... more) {
            List<String> all = new java.util.ArrayList<>(lines);
            all.addAll(List.of(more));
            return new Grants(all);
        }

        Grants subList(int from, int to) {
            return new Grants(lines.subList(from, to));
        }
    }

    private static List<String> tableProblems(Grants grants) {
        return DatabasePrivileges.tableProblems(DatabasePrivileges.JOURNAL_APPENDER, "privacy_journal", grants.lines(), "ses_journal_appender@%",
                "NONE", "");
    }

    private static List<String> problems(String... grants) {
        return DatabasePrivileges.problems(DatabasePrivileges.MIGRATOR, "ses_manager_db", List.of(grants), "ses_migrator@%",
                "NONE", "");
    }

    private static Set<String> listed(String text, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        assertThat(matcher.find()).as("文書の権限の一覧が見つからない: " + regex).isTrue();
        Set<String> names = new TreeSet<>();
        for (String name : matcher.group(1).split(",")) {
            names.add(name.strip());
        }
        return names;
    }
}
