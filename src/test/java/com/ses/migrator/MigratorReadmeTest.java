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
            assertThat(readme).as("命令").contains("`" + command.name() + (command.options().contains(MigrationMode.OPTION) ? " --mode=" : "` "));
            options.addAll(command.options());
        }
        for (String option : options) {
            assertThat(readme).as("引数").contains("--" + option);
        }
        Matcher used = Pattern.compile("(?<![\\w-])--(mode|from-version|expect-[a-z-]+|app-[a-z-]+|skip[a-z-]*|migrator-[a-z-]+|"
                + "client-[a-z-]+|rotate-[a-z-]+|discard-[a-z-]+|uploads-[a-z-]+|names|"
                + "oidc-[a-z-]+|smtp[a-z-]*|clamd|https)").matcher(readme);
        while (used.find()) {
            assertThat(options).as("書いた引数は実在する").contains(used.group(1));
        }
        for (String name : List.of(MigratorEnvironment.URL, MigratorEnvironment.USER, MigratorEnvironment.PASSWORD,
                MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD,
                MigratorEnvironment.APP_USER, MigratorEnvironment.MASTER_USER, MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD,
                MigratorEnvironment.IMAGE_DIGEST)) {
            assertThat(readme).contains("| `" + name + "` |");
        }
        assertThat(readme).contains(MigratorEvidence.PREFIX.strip()).contains(MigratorEvidence.CHECK_PREFIX.strip())
                .contains("| `" + "recovery" + "` |");
        for (String name : List.of("changedByThisRun", "recreateSchema", "rerunAsIs", "next")) {
            assertThat(readme).as("recovery の項目の意味").contains("| `" + name + "` |");
        }
    }

    /** 失敗の後の案内。企業の IT が削除・再実行をしてよい時を、1つの意味で書く。 */
    @Test
    void 削除と再実行をしてよい時と空の意味と強制終了の後を書く() throws Exception {
        String readme = Files.readString(README).replaceAll("\\R> ?|\\s+", "");
        assertThat(readme).contains("schemaを削除してよいのは、証拠の`recovery.recreateSchema`が`true`の時だけです")
                .contains("`recovery.rerunAsIs`が`false`の時は、同じ命令をもう一度実行しないでください")
                .contains("空（null）=確かめられない。`true`と同じに扱う")
                .contains("**`changedByThisRun`が`true`か空（null）**:変わっています")
                .contains("`next`が案内した時だけ、案内された命令と`--from-version`の値で")
                .contains("**`verify`に従います**").contains("**保全の記録のDBを戻す時は、7.1の4も必ず確かめます**").contains("`__ses_`で始まるprocedureを`DROPPROCEDURE`で消し")
                .contains("まず、同じimageで`verify`を実行します").contains("このまま`migrate--mode=upgrade`で更新します")
                .contains("同じ版のimageの更新で、確認を飛ばすことはできません").contains("同じimage・同じ環境変数で、もう一度`migrate--mode=upgrade`を実行して続けます")
                .contains("120 秒を越えることがあります".replace(" ", ""))
                .contains("code が 0・3・7".replace(" ", "")).contains("`journalAfter`が空（読めなかった）の時も戻さず")
                .contains("transactionの中で読まないでください").contains("`environment`を上書きしないでください")
                .contains("分かった上でそうしています").contains("commandは`help`のまま登録し")
                .contains("app の全ての task を止める".replace(" ", "")).contains("増えていれば戻さず")
                .contains("利用者を削除・作り直し・改名しないでください")
                .contains("errorCode=BACKUP_DDL_FREEZE_LOST").contains("作業の間に取られたbackup・snapshotを復元に使わず")
                .contains("slowquerylog").contains("監査のplugin").contains("このpasswordは秘密として扱いません");
    }

    /** 検査する server の値は、全て手順書の表にある。 */
    @Test
    void 検査するserverの値は全て準備の表にある() throws Exception {
        String readme = Files.readString(README);
        for (String name : List.of("time_zone", "log_bin_trust_function_creators", "binlog_format", "sql_mode", "character_set_server",
                "collation_server", "require_secure_transport", "innodb_print_all_deadlocks", "wait_timeout", "sql_require_primary_key",
                "init_connect", "general_log", "lower_case_table_names")) {
            assertThat(ServerConditions.variables()).contains(name);
            assertThat(readme).contains("| `" + name + "` |");
        }
        assertThat(readme).contains("`" + ServerConditions.MIN_WAIT_TIMEOUT_SECONDS + "` 以上")
                .contains(MigratorEnvironment.MIN_PASSWORD_LENGTH + " 文字以上");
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
                .contains(DatabaseChecks.APP_DEAD_SECONDS + " 秒を待って");
    }

    @Test
    void 企業のITに通じる文だけで内部の番号や開発の道具を書かない() throws Exception {
        assertThat(Pattern.compile("NF-?[0-9]|RB-|DBA-|ENT-AWS|§|runbook|\\.kiro|\\bmvn\\b|Maven|Spring Boot|\\bV[0-9]{2,}")
                .matcher(Files.readString(README)).results().map(result -> result.group()).toList()).isEmpty();
    }

    /** DB の利用者の命令: 自動で直す物と、直さずに拒む物、password の残る場所。 */
    @Test
    void 利用者の命令が直す物と拒む物とpasswordの残る場所を書く() throws Exception {
        String readme = Files.readString(README).replaceAll("\\R> ?|\\s+", "");
        assertThat(readme).contains("**このschemaへの権限の過不足と、暗号化の必須だけ**を直します").contains("**利用者を削除・改名しません**")
                .contains("DB全体への権限・他のschemaへの権限・role・渡せる権限・別の接続元の同じ名前が在れば、何も変えずに拒みます")
                .contains("**masterのsecretを渡せるのは8章の命令だけ**").contains("**masterのsecretを読めるのは、このtaskのexecutionRoleだけ**")
                .contains("|binlog|passwordのhash").contains("|generallog・`log_raw`|").contains("|監査のplugin（`MARIADB_AUDIT_PLUGIN`）|")
                .contains("|DatabaseActivityStreams|SQLの文|**見つけられません**").contains("前のpasswordが残っている間は、もう一度は替えられません")
                .contains("`migrate`の後にも実行してください");
    }

    /** 保存先の命令: 照合の結果の項目は、証拠に出す項目と同じ。 */
    @Test
    void 保存先の照合の項目は証拠に出す項目と同じである() throws Exception {
        String readme = Files.readString(README);
        String section = readme.substring(readme.indexOf("## 9. "));
        for (UploadsVerification.Problem problem : UploadsVerification.Problem.values()) {
            assertThat(section).contains("`" + problem.name().toLowerCase(java.util.Locale.ROOT) + "`");
        }
        for (UploadsVerification.Extra extra : UploadsVerification.Extra.values()) {
            assertThat(section).contains("`" + extra.name().toLowerCase(java.util.Locale.ROOT) + "`");
        }
        assertThat(section).contains(UploadsVerification.GRACE.toHours() + " 時間").contains(UploadsVerification.MAX_LISTED + " 件まで")
                .contains("**空でなければ、何もせずに拒みます**").contains("**app を初めて起動する前に**").contains("**何も変えません**");
    }

    @Test
    void networkの確認は上限と秘密を送らないことを書く() throws Exception {
        String readme = Files.readString(README);
        String section = readme.substring(readme.indexOf("## 10. "));
        assertThat(section).contains("1つの待ちは " + NetPreflight.TIMEOUT.toSeconds() + " 秒、1つの確認は " + NetPreflight.OVERALL.toSeconds() + " 秒")
                .contains("**利用者名・password・token を1つも送りません**").contains("login の前に切る").contains("合格ではありません");
        for (String option : new NetPreflight().options()) {
            assertThat(section).contains("`--" + option + "=");
        }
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
