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
        Matcher rows = Pattern.compile("(?m)^\\| ([0-9]+) \\| ([^|]+) \\| [^|]+ \\|$").matcher(
                Files.readString(README).split("\\*\\*8〜11 章の命令", 2)[0]);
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
                + "client-[a-z-]+|rotate-[a-z-]+|discard-[a-z-]+|uploads-[a-z-]+|names|compare-[a-z-]+|margin|"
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
        // 保全の記録の DB の app 用の利用者（8.6 の表ごとの権限の表）
        String appender = readme.substring(readme.indexOf("### 8.6"), readme.indexOf("## 9."));
        java.util.Map<String, Set<String>> tables = new java.util.TreeMap<>();
        Matcher table = Pattern.compile("\\| `(\\w+)` \\| (`[A-Z]+`(?:・`[A-Z]+`)*) \\|").matcher(appender);
        while (table.find()) {
            tables.put(table.group(1), new TreeSet<>(Arrays.asList(table.group(2).replace("`", "").split("・"))));
        }
        assertThat(tables).isEqualTo(DatabasePrivileges.JOURNAL_APPENDER);
        assertThat(appender).contains("journal accounts create").contains("--app-user=ses_journal_appender").contains("journal migrate --mode=fresh");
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
                .contains("`migrate`の後にも実行してください")
                .contains("**要らない権限だけを外すREVOKEの文が、検査の行に出ます**").contains("**`--client-cidr`は、後から変えられません。**")
                .contains("**DB全体・schema・表・列・routineの単位の権限を全て見ます**").contains("`sys_backup_quiesce_request`）への`INSERT`・`UPDATE`")
                .contains("**roleとして受け取った利用者**がいないこと").contains("**名前と接続元の組**で見ます").contains("`mysql`のschemaを書き換える権限")
                .contains("実行する時は`\\\\`を`\\`1つに直してください")
                .contains("拒む利用者には、渡されたpasswordでの接続も試しません");
    }

    /** 8〜11 章の命令の失敗を、snapshot からの復元や作り直しへ導かない。 */
    @Test
    void 利用者と保存先の命令の失敗を復元へ導かない() throws Exception {
        String readme = Files.readString(README).replaceAll("\\R> ?|\\s+", "");
        assertThat(readme).contains("**この章は`migrate`・`verify`・`journalmigrate`・`journalverify`だけのものです。**")
                .contains("**snapshotから戻さず、schemaを作り直さず**、4章の2つ目の表と`recovery.next`に従います")
                .contains("**動いているappを止めず、DBをsnapshotから戻さず、schemaと利用者を削除せず**")
                .contains("**同じ命令を同じ引数でもう一度実行する**")
                .contains("|1・137・143など、または証拠の最後の行が無い|taskが起動できなかったか、強制終了した|");
    }

    /** password を替える手順: 新しい値を先に AWSCURRENT にしない（app の task が、まだ DB に無い password で接続する）。 */
    @Test
    void passwordは新しい値をAWSPENDINGの版で先にDBへ入れてから今の値にする() throws Exception {
        String readme = Files.readString(README);
        String section = readme.substring(readme.indexOf("### 8.4 "), readme.indexOf("### 8.5 "));
        assertThat(section).containsSubsequence("--version-stages AWSPENDING", ":password:AWSPENDING:", "--rotate-password=app",
                "--version-stage AWSCURRENT", "--force-new-deployment", "全ての task が入れ替わったことを確かめる", "--discard-old-password=app");
        assertThat(section).contains("新しい値を\nいきなり今の値（AWSCURRENT）にしないでください").contains("file://").doesNotContain("--secret-string '{");
        // 前の password を捨てる時は、渡された password だけが残る。替えるのをやめる時も、今の値を読む revision で同じ命令を使う
        String flat = section.replaceAll("\\s+", "");
        assertThat(flat).contains("**渡したpasswordだけが残る**").contains("**3の後は、6か、下の「やめる時」を終えるまで、`AWSPENDING`に別の値を置かないでください**")
                .containsSubsequence("**途中でやめる時**", "元の（今の値`AWSCURRENT`を読む。替える前の値）revisionで", "--discard-old-password=app",
                        "替える前のpasswordだけが残り");
        assertThat(Files.readString(Path.of("infra/ecs/task-definition.migrator-admin.json"))).contains("…:password:AWSPENDING:")
                .contains("ops/migrator/README.md 8.4");
    }

    /** app の起動が止まる時の文は、実物の log と同じ。 */
    @Test
    void appの起動が止まる時の文は実物と同じである() throws Exception {
        String guard = Files.readString(Path.of("src/main/java/com/ses/config/ProductionSchemaVersionGuard.java"));
        for (String text : List.of("[schema guard] DBのschemaがartifactと一致しないため起動を中止します", "[schema guard] DBの更新が途中で終わっているため起動を中止します")) {
            assertThat(guard).contains(text);
            assertThat(Files.readString(README)).contains(text);
        }
    }

    /** 手順書の SQL の接続元は、8 章の命令が拒まない形（CIDR）。 */
    @Test
    void 手順書のSQLは命令が拒まない接続元で作る() throws Exception {
        Matcher users = Pattern.compile("CREATE USER '(\\w+)'@'([^']+)' IDENTIFIED WITH (\\w+)").matcher(Files.readString(README));
        int found = 0;
        while (users.find()) {
            found++;
            assertThat(DatabaseAccount.host("client-cidr", users.group(2))).isEqualTo(users.group(2));
            assertThat(DatabaseAccount.name("app-user", users.group(1))).isEqualTo(users.group(1));
            assertThat(users.group(3)).isEqualTo(DatabaseAccount.PLUGIN);
        }
        assertThat(found).isEqualTo(3);
        assertThat(Files.readString(README)).doesNotContain("'@'%'");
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
