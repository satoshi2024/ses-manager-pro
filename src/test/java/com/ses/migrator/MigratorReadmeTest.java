package com.ses.migrator;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** 企業の IT 向けの手順書（{@code ops/migrator/README.md}）が、実際の命令・終了 code・環境変数・条件と一致すること。 */
class MigratorReadmeTest {

    private static final Path README = Path.of("ops/migrator/README.md");

    @Test
    void 終了codeの表は実際の終了codeと同じである() throws Exception {
        Matcher rows = Pattern.compile("(?m)^\\| ([0-9]+) \\| ([^|]+) \\| [^|]+ \\|$").matcher(Files.readString(README));
        StringBuilder documented = new StringBuilder();
        while (rows.find()) {
            documented.append(rows.group(1)).append(' ').append(rows.group(2)).append('\n');
        }
        StringBuilder actual = new StringBuilder();
        for (MigratorExit exit : MigratorExit.values()) {
            actual.append(exit.code()).append(' ').append(exit.label()).append('\n');
        }
        assertThat(documented.toString()).isEqualTo(actual.toString());
    }

    @Test
    void 命令と引数と環境変数を全て書き存在しないものを書かない() throws Exception {
        String readme = Files.readString(README);
        Set<String> options = new TreeSet<>();
        for (MigratorCommand command : MigratorApplication.commands()) {
            assertThat(readme).as("命令").contains("`" + command.name() + " --mode=");
            options.addAll(command.options());
        }
        for (String option : options) {
            assertThat(readme).as("引数").contains("--" + option);
        }
        Matcher used = Pattern.compile("(?<![\\w-])--(mode|from-version|app-[a-z-]+|skip[a-z-]*)").matcher(readme);
        while (used.find()) {
            assertThat(options).as("書いた引数は実在する").contains(used.group(1));
        }
        for (String name : List.of(MigratorEnvironment.URL, MigratorEnvironment.USER, MigratorEnvironment.PASSWORD,
                MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.EXPECTED_HOST,
                MigratorEnvironment.EXPECTED_SCHEMA, MigratorEnvironment.APP_PASSWORD, MigratorEnvironment.IMAGE_DIGEST)) {
            assertThat(readme).contains("| `" + name + "` |");
        }
        assertThat(readme).contains(MigratorEvidence.PREFIX.strip());
    }

    @Test
    void 権限とserverの条件は検査する値と同じである() throws Exception {
        String readme = Files.readString(README).replaceAll("\\s+", " ");
        assertThat(grants(readme, "ses_migrator")).isEqualTo(new TreeSet<>(DatabasePrivileges.MIGRATOR));
        assertThat(grants(readme, "ses_app")).isEqualTo(new TreeSet<>(DatabasePrivileges.APPLICATION));
        assertThat(grants(readme, "ses_journal_migrator")).isEqualTo(new TreeSet<>(DatabasePrivileges.JOURNAL_MIGRATOR));
        Matcher mode = Pattern.compile("\\| `sql_mode` \\| `([A-Z_,]+)` \\|").matcher(readme);
        assertThat(mode.find()).isTrue();
        assertThat(new TreeSet<>(Arrays.asList(mode.group(1).split(",")))).isEqualTo(new TreeSet<>(ServerConditions.SQL_MODE));
        assertThat(readme).contains(AdminInitialPassword.MIN_LENGTH + " 文字以上・" + AdminInitialPassword.MAX_BYTES + " byte 以下")
                .contains(DatabaseChecks.APP_DEAD_SECONDS + " 秒を 待って");
    }

    @Test
    void 企業のITに通じる文だけで内部の番号や開発の道具を書かない() throws Exception {
        assertThat(Pattern.compile("NF-?[0-9]|RB-|DBA-|ENT-AWS|§|runbook|\\.kiro|\\bmvn\\b|Maven|Spring Boot|\\bV[0-9]{2,}")
                .matcher(Files.readString(README)).results().map(result -> result.group()).toList()).isEmpty();
    }

    private static Set<String> grants(String readme, String user) {
        Matcher grant = Pattern.compile("GRANT ([A-Z, ]+) ON \\w+\\.\\* TO '" + user + "'").matcher(readme);
        assertThat(grant.find()).as(user).isTrue();
        Set<String> names = new TreeSet<>();
        for (String name : grant.group(1).split(",")) {
            names.add(name.strip());
        }
        return names;
    }
}
