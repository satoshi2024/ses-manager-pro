package com.ses.ops.cloudformation;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/** 企業の IT が読む手順書（{@code infra/aws/README.md}）が template と食い違わないこと。 */
class CloudFormationReadmeTest {

    private static final Path README = Path.of("infra", "aws", "README.md");

    @Test
    void parameterの表はtemplateの全てのparameterを既定まで同じに載せる() throws IOException {
        for (String name : List.of("00-network", "10-data", "15-hold-journal", "30-app")) {
            Map<String, String> documented = new LinkedHashMap<>();
            Matcher row = Pattern.compile("(?m)^\\| `([A-Za-z0-9]+)` \\| ([^|]+) \\| [^|]+ \\|$").matcher(section(name));
            while (row.find()) {
                assertThat(documented.put(row.group(1), row.group(2).trim())).as(row.group(1)).isNull();
            }
            Map<String, String> expected = new LinkedHashMap<>();
            CfnTemplate.load(name).section("Parameters").forEach((parameter, value) -> {
                Object defaultValue = asMap(value).get("Default");
                expected.put(parameter, defaultValue == null ? "必須" : String.valueOf(defaultValue).isEmpty() ? "空" : "`" + defaultValue + "`");
            });
            assertThat(documented).as(name).isEqualTo(expected);
        }
        assertThat(CfnTemplate.load("20-registry").section("Parameters")).isEmpty();
        assertThat(section("20-registry")).contains("parameter はありません");
    }

    @Test
    void 秘密の値の表はtemplateの全てのsecretを作り方とkeyまで載せる() throws IOException {
        // 10-data（使う時だけの物を含む）と 15-hold-journal の secret。名前は stack の名前の後の部分
        Map<String, Object> names = new LinkedHashMap<>();
        Map<String, String> expected = new LinkedHashMap<>();
        for (CfnStack stack : List.of(CfnFixtures.data(Map.of()), CfnFixtures.journal(Map.of()))) {
            for (String id : stack.template().ofType("AWS::SecretsManager::Secret")) {
                Map<String, Object> properties = stack.properties(id);
                String name = String.valueOf(properties.get("Name")).replaceFirst("^ses-prod-(data|journal)/", "");
                names.put(name, properties.get("GenerateSecretString"));
                expected.put(name, properties.containsKey("GenerateSecretString") || properties.containsKey("SecretString") ? "自動" : "人が入れる");
            }
        }
        Map<String, String> documented = new LinkedHashMap<>();
        Matcher row = Pattern.compile("(?m)^\\| `([A-Za-z0-9_/-]+)` \\| (?:\\*\\*)?(自動|人が入れる)[^|]* \\| (`[^|]+`)[^|]* \\|$").matcher(chapter("## 5.", "## 6."));
        while (row.find()) {
            assertThat(documented.put(row.group(1), row.group(2))).as(row.group(1)).isNull();
            assertThat(names).as(row.group(1)).containsKey(row.group(1));
            Object generate = names.get(row.group(1));
            if (generate != null) {
                assertThat(row.group(3)).as(row.group(1)).contains("`" + asMap(generate).get("GenerateStringKey") + "`");
            }
        }
        assertThat(documented).isEqualTo(expected);
        assertThat(text()).contains("Secrets Manager（既定で 17 個と、DB の管理者の 1 個）").contains("自動の 13 個に値があり");
    }

    @Test
    void 警報の表は全ての警報の番号を1行ずつ載せる() throws IOException {
        List<String> documented = new ArrayList<>();
        Matcher row = Pattern.compile("(?m)^\\| (A[0-9]{2}) \\| [^|]+ \\| [^|]+ \\|$").matcher(text());
        while (row.find()) {
            documented.add(row.group(1));
        }
        Set<String> expected = new TreeSet<>();
        Matcher number = Pattern.compile("\\b(A[0-9]{2})\\b(?:-[a-z0-9-]+| in the alarm table)").matcher(CfnTemplate.load("30-app").text());
        while (number.find()) {
            expected.add(number.group(1));
        }
        assertThat(documented).containsExactlyElementsOf(expected).hasSize(32);
        assertThat(text()).contains("CloudWatch の警報（" + CfnTemplate.load("30-app").ofType("AWS::CloudWatch::Alarm").size() + " 個。うち 1 個は保全の記録の DB を使う時だけ）");
        // 止めている間に鳴らさない警報の範囲
        CfnStack stopped = CfnFixtures.app(CfnFixtures.steady());
        Set<String> silent = new TreeSet<>();
        stopped.template().ofType("AWS::CloudWatch::Alarm").stream().filter(stopped::created)
                .filter(id -> Boolean.FALSE.equals(stopped.properties(id).get("ActionsEnabled")))
                .forEach(id -> silent.add(String.valueOf(stopped.properties(id).get("AlarmDescription")).substring(4, 7)));
        assertThat(silent).containsExactly("A13", "A14", "A15", "A16", "A17", "A18");
    }

    @Test
    void 変えると作り直しになる物と残る物と作る順番を書いている() throws IOException {
        String text = text();
        for (String expected : List.of("Db", "FileSystem", "UploadsAccessPoint", "PrivacyTrustAccessPoint", "DataKey", "SecretsKey", "BackupVault",
                "AppLogGroup", "GenerateSecretString", "VpcCidr", "IntegrationTrustAccessPoint", "JournalKey")) {
            assertThat(chapter("## 6.", "## 7.")).as(expected).contains("`" + expected + "`");
        }
        assertThat(text).contains("stack-policy-10-data.json", "stack-policy-15-hold-journal.json", "stack-policy-20-registry.json", "確認の mail", "削除保護", "--expect-host", "--expect-schema=ses_manager_db", "DbParameterGroupName", "X-Forwarded-Ssl");
        int previous = -1;
        for (String heading : List.of("### 3.2 00-network", "### 3.3 10-data", "### 3.4 20-registry", "### 3.5 30-app", "### 3.6 DB を作る",
                "### 3.7 初回の起動", "### 3.8 初回の準備を終える", "### 3.9 入口の確認", "## 4.", "## 5.", "## 6.", "## 7.", "## 8.", "## 9.",
                "## 10.", "## 11.", "## 12. 付録A", "## 13. 付録B")) {
            assertThat(text.indexOf("\n" + heading)).as(heading).isGreaterThan(previous);
            previous = text.indexOf("\n" + heading);
        }
        // 目次の章と本文の章が一致する
        List<String> contents = new ArrayList<>();
        Matcher item = Pattern.compile("(?m)^([0-9]+)\\. (.+)$").matcher(chapter("## 目次", "## 1."));
        while (item.find()) {
            contents.add(item.group(1) + ". " + item.group(2));
        }
        List<String> chapters = new ArrayList<>();
        Matcher heading = Pattern.compile("(?m)^## ([0-9]+\\. .+)$").matcher(text);
        while (heading.find()) {
            chapters.add(heading.group(1));
        }
        assertThat(contents).isEqualTo(chapters);
    }

    /** 更新の決まり: 「保持する」は初回の作成だけ。app の task definition を変える更新は 3 段。緊急の閉鎖は先に止める。 */
    @Test
    void 更新は3段で行い保持の指定は30app以外の初回の作成だけに使う() throws IOException {
        assertThat(Pattern.compile("正常にプロビジョニングされたリソースを保持する").matcher(text()).results().count()).isEqualTo(1);
        String common = chapter("## 3. 作る順番", "### 3.2");
        assertThat(common).contains("正常にプロビジョニングされたリソースを保持する").contains("**30-app では選びません**");
        assertThat(chapter("### 3.5 30-app", "### 3.6")).contains("すべてのスタックリソースをロールバックする").contains("2 つ目の 30-app");
        // 規則は 1 つ（3 段）だけ。2 段の手順を残さない
        assertThat(text()).doesNotContain("2 段階").doesNotContain("(a) 設定").doesNotContain("(b) `DesiredCount`");
        String update = chapter("## 7.", "## 8.");
        assertThat(update).contains("すべてのスタックリソースをロールバックする").contains("更新のキャンセル").contains("緊急に止める");
        List<String> rule = numbered(update.substring(update.indexOf("### 7.1"), update.indexOf("### 7.2")));
        assertThat(rule).hasSize(3);
        assertThat(rule.get(0)).contains("`DesiredCount` だけを `0`");
        assertThat(rule.get(1)).contains("`DesiredCount` が `0` のまま");
        assertThat(rule.get(2)).contains("`DesiredCount` だけを `1`");
        assertThat(chapter("### 3.8", "### 3.9")).contains("7.1 の 3 段");
        // 緊急の閉鎖は、止める → 設定を変える → 起動する の順
        int start = update.indexOf("**追加の機能を緊急に閉じる**");
        String emergency = update.substring(start, update.indexOf("### 7.4", start));
        List<String> steps = numbered(emergency);
        assertThat(steps).hasSize(3);
        assertThat(steps.subList(1, 3)).allMatch(text -> text.contains("失敗しても、戻る先は"));
        assertThat(steps.get(0)).contains("`DesiredCount` だけを `0`").doesNotContain("`FeatureEnablementAllowed`");
        // 最初の段だけは、失敗すると旧い設定で動く。そのことと、もう一度止めることを書く（約束できない事を約束しない）
        assertThat(emergency).contains("旧い設定のまま\n   動き続けます").contains("もう一度「緊急に止める」").contains("この 1 が済んだ後は、どこで\n   失敗しても旧い設定の app は起動しません");
        assertThat(steps.get(1)).contains("`DesiredCount` が `0` のまま").contains("`FeatureEnablementAllowed` を `false`");
        assertThat(steps.get(2)).contains("`DesiredCount` だけを `1`").doesNotContain("`FeatureEnablementAllowed`");
    }

    /** 変更セットの見方: 依存で出るだけの行で止まらず、本当に app が変わる行を見逃さない。 */
    @Test
    void 変更セットの見方はtask_definitionとserviceの変更の詳細で判定する() throws IOException {
        String section = chapter("### 7.2", "### 7.3");
        assertThat(section).contains("`AppTaskDefinition` が「変更」にも「置換」にも出ない").contains("`Service` の「変更の詳細」に").contains("`TaskDefinition`・`DesiredCount`・`ForceNewDeployment`")
                .contains("「条件付き」").contains("続けてかまいません");
        assertThat(text()).doesNotContain("`AppTaskDefinition` と `Service` が出ないこと");
    }

    private static List<String> numbered(String text) {
        List<String> steps = new ArrayList<>();
        Matcher step = Pattern.compile("(?m)^[0-9]\\. (.+)$").matcher(text);
        while (step.find()) {
            steps.add(step.group(1));
        }
        return steps;
    }

    /**
     * 緊急の入口（7.8）: 2 つの parameter を、開ける・閉じるとも 7.1 の 3 段で変え、閉じる時は両方を空にする。障害の時も {@code LoginMode} は
     * 変えない。期限の値は作業の前に CloudShell で確かめ、緊急の口座の認証アプリの登録は、平時に管理者の画面の帯で確かめる（企業の IT は DB に
     * SQL を打たない）。付録A で、平時に 1 回ずつ開け閉めする。
     */
    @Test
    void 緊急の入口は2つのparameterを3段で開け両方を空にして閉じ付録Aで予行する() throws IOException {
        String section = chapter("### 7.8", "## 8.");
        Map<String, Object> parameters = CfnTemplate.load("30-app").section("Parameters");
        for (String name : List.of("EmergencyAccessTicket", "EmergencyAccessExpiresAt", "BreakGlassUsernames", "LoginMode")) {
            assertThat(section).contains("`" + name + "`");
            assertThat(parameters).containsKey(name);
        }
        assertThat(section).contains("**障害の時も `LoginMode` は変えません**");
        int open = section.indexOf("**開ける**: 7.1 の 3 段");
        int close = section.indexOf("**閉じる**: ");
        assertThat(open).isNotNegative();
        assertThat(close).isGreaterThan(open);
        assertThat(section.substring(close)).contains("7.1 の 3 段");
        List<String> opening = numbered(section.substring(open, close));
        List<String> closing = numbered(section.substring(close));
        for (List<String> steps : List.of(opening, closing)) {
            assertThat(steps).hasSize(3);
            assertThat(steps.get(0)).contains("`DesiredCount` だけを `0`").doesNotContain("Emergency");
            assertThat(steps.get(1)).contains("`DesiredCount` が `0` のまま", "`EmergencyAccessTicket`", "`EmergencyAccessExpiresAt`");
            assertThat(steps.get(2)).contains("`DesiredCount` だけを `1`").doesNotContain("Emergency");
        }
        assertThat(opening.get(1)).doesNotContain("空");
        assertThat(closing.get(1)).contains("両方とも空にして");
        // 期限の値の確かめ（日付として読めるかと残りの時間）と、緊急の口座の登録の確かめ方（画面の帯の文言）
        assertThat(section).contains("TZ=JST-9 date -d \"$V\"", "残り", "240 分以下", "**平時に**", "「緊急のアカウント 0/1 件」")
                .doesNotContain("確かめ方は製品の手順書", "SELECT ");
        java.util.Properties messages = new java.util.Properties();
        try (java.io.Reader reader = Files.newBufferedReader(Path.of("src", "main", "resources", "messages.properties"), StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        assertThat(messages.getProperty("admin.readiness.shortage")).contains("緊急のアカウント {2}/{3} 件");
        assertThat(String.valueOf(asMap(parameters.get("BreakGlassUsernames")).get("Description"))).contains("日常の管理者が login できない時")
                .doesNotContain("single sign-on");
        // 付録A: LOCAL の方式の作成、緊急の入口の開け閉め、保全の記録の DB の app 用の利用者と開放の条件
        assertThat(chapter("### A.3", "## 13.")).contains("`LoginMode` を `LOCAL`", "3.7・3.8 を通し", "開ける 3 段と閉じる 3 段を 1 回ずつ",
                "`[緊急の入口] 緊急の口座を期限 ... まで開きました`", "画面「機能の開放」で、保全の記録の DB の条件が\n    合格する", "終了 code 2",
                // 緊急の口座は、入口を開けていない間は方式に依らず login できない（LocalPasswordLoginPolicy）。予行で誤りと取らせない
                "緊急の口座は、緊急の入口を開けていない間は login できない（拒まれる）")
                .doesNotContain("日常の管理者 2 名と\n    緊急の口座が、パスワードと認証アプリで login できる");
        // 帯が出ないのは、数え直しに失敗している時もある（AdministratorReadinessMonitor）
        assertThat(section).contains("`[管理者] 管理者の人数を数え直せません`");
    }

    /** 手順に書いた移行用の image の命令は、そのまま実行できる形（必須の引数が全てあり、知らない引数が無い。照合 script と同じ決まり）。 */
    @Test
    void 移行用の命令は必須の引数を全て持つ() throws IOException {
        Set<String> target = Set.of("expect-host", "expect-schema");
        Set<String> journal = Set.of("app-db-host", "app-server-uuid");
        Map<String, Set<String>> required = new LinkedHashMap<>();
        required.put("migrate", union(target, Set.of("mode")));
        required.put("verify", union(target, Set.of("mode")));
        required.put("db accounts create", union(target, Set.of("migrator-user", "app-user", "client-cidr")));
        required.put("db accounts check", union(target, Set.of("migrator-user", "app-user", "client-cidr")));
        required.put("journal accounts create", union(union(target, journal), Set.of("migrator-user", "client-cidr")));
        required.put("journal accounts check", union(union(target, journal), Set.of("migrator-user", "client-cidr")));
        required.put("journal migrate", union(union(target, journal), Set.of("mode")));
        // 保全の記録の DB の app 用の利用者は、表を作った後に --app-user を付けて作る
        Map<String, Set<String>> optional = Map.of("journal accounts create", Set.of("app-user"), "journal accounts check", Set.of("app-user"));
        required.put("uploads init", Set.of("uploads-root"));
        required.put("net preflight", union(target, Set.of("oidc-issuer", "uploads-root")));
        List<String> commands = new ArrayList<>();
        Matcher command = Pattern.compile("\"command\":\\[([^\\]]+)]").matcher(text());
        while (command.find()) {
            List<String> words = new ArrayList<>();
            Matcher word = Pattern.compile("\"([^\"]+)\"").matcher(command.group(1));
            while (word.find()) {
                words.add(word.group(1));
            }
            List<String> name = words.stream().filter(each -> !each.startsWith("-")).toList();
            assertThat(words.subList(0, name.size())).as("命令の語は引数の前").isEqualTo(name);
            Map<String, String> options = new LinkedHashMap<>();
            words.subList(name.size(), words.size()).forEach(option -> {
                assertThat(option).matches("--[a-z-]+=.+");
                assertThat(options.put(option.substring(2, option.indexOf('=')), option.substring(option.indexOf('=') + 1))).isNull();
            });
            String joined = String.join(" ", name);
            boolean upgrade = "upgrade".equals(options.get("mode")) && joined.equals("migrate");
            Set<String> expected = upgrade ? union(required.get(joined), Set.of("from-version")) : required.get(joined);
            if (optional.containsKey(joined) && options.keySet().containsAll(optional.get(joined))) {
                expected = union(expected, optional.get(joined));
                assertThat(options).containsEntry("app-user", "ses_journal_appender");
            }
            assertThat(options.keySet()).as(words.toString()).containsExactlyInAnyOrderElementsOf(expected);
            if (options.containsKey("expect-schema")) {
                assertThat(options).containsEntry("expect-schema", joined.startsWith("journal") ? "privacy_journal" : "ses_manager_db");
            }
            if (options.containsKey("client-cidr")) {
                assertThat(options).containsEntry("client-cidr", "<VPC の CIDR>");
            }
            if (options.containsKey("uploads-root")) {
                assertThat(options).containsEntry("uploads-root", "/app/uploads");
            }
            commands.add(joined + (options.containsKey("mode") ? " " + options.get("mode") : "") + (joined.startsWith("journal accounts") && options.containsKey("app-user") ? " app" : ""));
        }
        assertThat(commands).containsExactly("net preflight", "db accounts create", "migrate fresh", "verify <fresh か upgrade>", "db accounts check",
                "uploads init", "migrate upgrade", "journal accounts create", "journal migrate fresh", "journal accounts create app",
                "journal accounts check app");
        assertThat(text()).contains("aws ecs wait tasks-stopped", "aws ecs describe-tasks");
        // client-cidr は VPC の CIDR 全体（security group は書けない）。準備と点検の task は、使い終えたら外す
        assertThat(chapter("### 3.6", "### 3.7")).contains("**VPC の CIDR 全体**", "security group は書けず", "`false` に戻して更新し",
                "`MigratorAdminTaskDefinitionArn` と `MigratorNetworkConfiguration`", "`MigratorOpsTaskDefinitionArn` と `OpsNetworkConfiguration`");
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> all = new TreeSet<>(left);
        all.addAll(right);
        return all;
    }

    /** DB の命令・終了 code・証拠・失敗した時の判断は DB の手順書だけに書き、ここからは章の番号で参照する（同じ事を 2 か所に書かない）。 */
    @Test
    void DBの手順は番号で参照し参照先が実際にある() throws IOException {
        String migrator = Files.readString(Path.of("ops", "migrator", "README.md"), StandardCharsets.UTF_8);
        assertThat(text()).contains("`ops/migrator/README.md` にあります（**以下「DB の手順書」**）");
        // 名前の定義は、最初に書く所で行う（後の参照は「DB の手順書」で足りるが、path を書き足すことも妨げない）
        assertThat(text().indexOf("ops/migrator/README.md")).isEqualTo(text().indexOf("ops/migrator/README.md` にあります（**以下「DB の手順書」**）"));
        Set<String> sections = new TreeSet<>();
        Matcher reference = Pattern.compile("DB の手順書の ([0-9](?:\\.[0-9])?)").matcher(text());
        while (reference.find()) {
            sections.add(reference.group(1));
        }
        assertThat(sections).contains("1", "2.1", "3.1", "3.2", "3.3", "4", "5", "6", "7");
        sections.forEach(section -> assertThat(migrator).as(section).containsPattern("(?m)^##+ " + Pattern.quote(section) + "\\.? "));
        // 参照した番号の手順が、参照の文のとおりの中身である
        String create = between(migrator, "### 3.1 ", "### 3.2 ");
        assertThat(create).containsPattern("(?m)^5\\. .*すぐに DB の snapshot を手で取る");
        String upgrade = between(migrator, "### 3.2 ", "### 3.3 ");
        assertThat(upgrade).containsPattern("(?m)^1\\. .*task 数を 0 に").containsPattern("(?m)^2\\. .*DB の snapshot を手で取る")
                .containsPattern("(?m)^3\\. .*--mode=upgrade").containsPattern("(?m)^4\\. 終了 code が 0");
        assertThat(between(migrator, "## 6. ", "## 7. ")).contains("**強制終了（証拠の最後の行が無い）**", "同じ image・同じ環境変数で");
        assertThat(between(migrator, "## 4. ", "## 5. ")).contains("`verify` の `--mode`");
        assertThat(between(migrator, "## 1. ", "## 2. ")).contains("- `--from-version` と");
        assertThat(between(migrator, "### 3.3 ", "## 4. ")).contains("deploy や cluster の作業と重ねないでください");
        // 警報の表が書く、app の起動を止める文の始まり
        assertThat(between(text(), "## 8.", "## 9.")).contains("`[schema guard]` で始まる時は 3 通り", "「途中で終わっている」なら DB の手順書の 6 章",
                "「artifactと一致しない」なら、log の案内のとおりに `migrate` を実行せず、まず `verify`（3.6 の 6）", "「確認できない」なら DB の状態・接続・権限");
        assertThat(Files.readString(Path.of("src", "main", "java", "com", "ses", "config", "ProductionSchemaVersionGuard.java"), StandardCharsets.UTF_8))
                .contains("\"[schema guard] DBの更新が途中で終わっているため起動を中止します", "\"[schema guard] DBのschemaがartifactと一致しないため起動を中止します",
                        "\"[schema guard] flyway_schema_historyを確認できないため起動を中止します");
        // 手順書の中身を写さない
        assertThat(text()).doesNotContain("schema.latestVersion", "recovery.", "rerunAsIs", "snapshot を手で取ります", "| 137 |");
        assertThat(between(text(), "### 7.4", "### 7.5")).doesNotContain("300 秒").contains("**終了 code が 0 になるまで、`DesiredCount` を `0` のままにします**");
        assertThat(between(text(), "### 3.6", "### 3.7")).contains("`--app-user` は使えません", "**上書きするのは `command` だけです**", "**表の外の確認**");
        assertThat(between(migrator, "### 2.1 ", "### 2.2 ")).contains("slow query log", "監査の plugin", "DB の管理者の接続で");
        assertThat(between(text(), "## 2.", "## 3.")).contains("`ecs:RunTask`", "DB の管理者と同じ重さ");
    }

    private static String between(String text, String from, String to) {
        return text.substring(text.indexOf("\n" + from), text.indexOf("\n" + to));
    }

    /** この版で行えない作業を冒頭に書く。DB と file を戻す作業と版上げは、命令を README に置かず、戻す手順書（restore.md）と版上げの手順書（upgrade.md）へ導く。 */
    @Test
    void この版で行えない作業を書き戻す作業と演習は戻す手順書へ導く() throws IOException {
        // 保全の記録の DB の app 用の利用者は、移行用の image で作れる（7.6）。backup の task は置かない（RDS と AWS Backup で取る。9 章）
        assertThat(text().substring(0, text().indexOf("## 目次"))).contains("この版ではまだ行えない作業", "保全の記録の DB の利用者の password の入替え")
                .doesNotContain("DB の schema と利用者の作成", "file の置き場所の初期化", "RDS の証明書の認証局", "app が使う利用者の作成", "開けません",
                        "backup の task", "DB を戻す作業と、その演習", "製品を新しい版にする作業", "前の版へ戻す手順が、まだありません");
        assertThat(chapter("### 7.6", "### 7.7")).contains("--app-user=ses_journal_appender").contains("**5 の後に行います**")
                .doesNotContain("この版では作れません");
        assertThat(chapter("## 9.", "## 10.")).contains("**backup の task はありません。**").contains("DB は RDS の自動 backup で、file は AWS Backup で取ります");
        assertThat(chapter("### 7.1", "### 7.2")).contains("既に `0` の時（3.7 など）は、2 から始めます", "template の値が `1` のままなので、\n1 から始めます");
        // 版上げは版上げの手順書に従う。利用者を入れた後は前の版へ戻れず、利用者を入れる前の失敗は、版上げの前の snapshot から名前を入れ替えて DB を
        // 戻し、旧い template と旧い digest の 30-app と、旧い版の移行用の image で確かめる（戻す手順書は、業務を始めた後に過去の時点へ戻すための物）
        assertThat(chapter("### 7.4", "### 7.5")).contains("**同じ場所の `upgrade.md`（以下「版上げの手順書」）に従います。**", "**本番で初めて行わないでください。**",
                        "版上げの手順書の 16 章の演習", "**利用者を入れた後は、前の版へ戻せません**", "**この記録が無いと、前の版へ戻せません。**",
                        "**名前を入れ替えて**", "10-data の `DbRestoreMark`", "旧い template と旧い digest", "**旧い版の移行用の image で DB を確かめて**",
                        "`EngineVersion`", "file の置き場所の形は、版上げでは変わりません", "DB の手順書の 7.1", "戻す手順書ではなく、版上げの")
                .doesNotContain("この版では行いません", "まだありません");
        assertThat(text().substring(0, text().indexOf("## 目次"))).doesNotContain("| 7.4 |", "失敗した時に DB を戻す手順");
        assertThat(chapter("## 9.", "## 10.")).contains("戻す手順書ではなく、版上げの手順書（7.4）の 11 章に従います");
        assertThat(chapter("## 12.", "## 13.")).contains("版上げの手順書の 16.2（演習 2。", "B51〜B60", "版上げの手順書の 16.1（演習 1。本番を止めない）");
        // 戻す時は戻す手順書に従う。名前を入れ替えて使い、file は消えた物だけを補い、保全の記録の DB は戻さない。本番で初めて行わない
        assertThat(chapter("## 9.", "## 10.")).contains("`restore.md`（以下「戻す手順書」）", "まず 7.3 で app を止め", "**本番で初めて行わないでください。**",
                        "戻す手順書の 16 章の演習", "**名前を入れ替えて**", "戻した時点より後に消えた file だけを", "**保全の記録の DB は、業務の DB と一緒に戻しません**",
                        "7 日以上残してから消します", "最大で 2 時間ほど", "**app を起動する前に、戻す手順書の 6.6 で ID の続きを進め",
                        "戻す手順書の 11 章の 6")
                .doesNotContain("この版では、DB を戻す作業も、その演習も行いません");
        assertThat(chapter("## 12.", "## 13.")).contains("戻す手順書の 16.2（演習 2）", "B32〜B50", "戻す手順書の 16.1（演習 1。本番を止めない）")
                .doesNotContain("DB を任意の時点に戻す確認は、この版では行いません");
        assertThat(chapter("### 3.6", "### 3.7")).doesNotContain("冒頭の表");
        // 命令は戻す手順書だけに書く（README に置くと、2 つの手順書が食い違う）
        assertThat(text()).doesNotContain("restore-db-instance", "毎日 02:30");
    }

    /** 秘密の値の作り直しへの備え（変更セットの見方と、前の値への戻し方）を書く。 */
    @Test
    void 秘密の値が変わった時の戻し方と変更セットの見方を書く() throws IOException {
        // 取消し（rollback）でも値が作られ、元の値の label が外れる。label の無い版も一覧に出し、元の値を日時で見つける。直した template への更新でも変わる
        assertThat(chapter("## 5.", "## 6.")).contains("AWSPREVIOUS", "update-secret-version-stage", "--move-to-version-id", "--remove-from-version-id",
                        "list-secret-version-ids --include-deprecated", "**app を止めてから** 正しい template へ更新し、**直後に**", "AWSPREVIOUS とは限りません", "どの更新も（取消しも）しないでください",
                        "template を正しい物へ戻す更新でも、もう一度値が変わります")
                .doesNotContain("describe-secret");
        String update = chapter("## 7.", "## 8.");
        assertThat(update).contains("「変更」（Modify）だけでも、秘密の値").contains("中止");
        assertThat(chapter("## 3. 作る順番", "### 3.2")).contains("40 文字まで", "hyphen を続けて書かず", "**全ての変更**", "タグ");
        assertThat(chapter("## 1.", "## 2.")).contains("2027-11-17", "1 つの 10-data に作れる 30-app は 1 つだけ");
        assertThat(chapter("## 2.", "## 3.")).contains("iam:PassRole", "logs:CreateLogDelivery", "logs:PutResourcePolicy", "flow log", "CloudTrail", "vault lock",
                "`ssm:PutParameter`", "`ssm:GetParameters`", "`ssm:DeleteParameter`", "`ssm:AddTagsToResource`");
        assertThat(chapter("### 7.5", "## 8.")).contains("get-stack-policy", "set-stack-policy", "file://stack-policy-10-data.json",
                "file://stack-policy-20-registry.json", "file://stack-policy-15-hold-journal.json", "作る時に貼り忘れたら", "template と一緒に policy も入れ替えます", "製品の提供元の指示がある時だけ",
                "--stack-policy-during-update-body");
        // 守れていない事を、守れていると書かない
        assertThat(text()).doesNotContain("管理者の権限を持っていても");
    }

    /**
     * 値が変わった後に app が起動し直すと、その間に書かれた data は誤った値で暗号化される。元の値も誤った値も消さずに残し、起動し直して
     * いたら app を起動する前に製品の提供元へ連絡する。元の値には、作った直後に label を付けておく。
     */
    @Test
    void 元の値と誤った値を消さず起動し直していたら連絡する手順を書く() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        Set<String> generated = new TreeSet<>();
        Set<String> optional = new TreeSet<>();
        data.template().ofType("AWS::SecretsManager::Secret").stream().filter(id -> data.properties(id).containsKey("GenerateSecretString"))
                .forEach(id -> (data.created(id) ? generated : optional).add(String.valueOf(data.properties(id).get("Name")).replace("ses-prod-data/", "")));
        // 使う時だけ作る値と、保全の記録の DB の値にも、作った時に同じ label を付ける（7.6）
        Matcher later = Pattern.compile("(?s)for s in (.+?); do").matcher(chapter("### 7.6", "### 7.7"));
        assertThat(later.find()).isTrue();
        assertThat(new TreeSet<>(List.of(later.group(1).replace("\\", " ").trim().split("\\s+")))).isEqualTo(optional).hasSize(4);
        assertThat(later.find()).isTrue();
        CfnStack journal = CfnFixtures.journal(Map.of());
        assertThat(new TreeSet<>(List.of(later.group(1).replace("\\", " ").trim().split("\\s+")))).isEqualTo(new TreeSet<>(journal.template()
                .ofType("AWS::SecretsManager::Secret").stream().map(id -> String.valueOf(journal.properties(id).get("Name")).replace("ses-prod-journal/", "")).toList()));
        assertThat(chapter("### 7.6", "### 7.7")).contains("--version-stage SES_ORIGINAL --move-to-version-id");
        String creation = chapter("### 3.3 10-data", "### 3.4 20-registry");
        Matcher loop = Pattern.compile("(?s)for s in (.+?); do").matcher(creation);
        assertThat(loop.find()).isTrue();
        assertThat(new TreeSet<>(List.of(loop.group(1).replace("\\", " ").trim().split("\\s+")))).isEqualTo(generated).hasSize(13);
        assertThat(creation).contains("--version-stage SES_ORIGINAL --move-to-version-id");
        String recovery = chapter("### 自動で作られた値が変わってしまった時", "## 6.");
        assertThat(recovery).contains("--version-stage SES_ORIGINAL", "--version-stage SES_WRONG_1", "`SES_WRONG_2`", "label の付いた版は消されません",
                "has started", "app を起動せずに、製品の提供元へ連絡します", "二段階認証・口座番号・資格の番号・freee の接続", "更新が成功していた時",
                "更新が取り消されていた時");
        // 名前は表の左の列のとおり（app/ の下に無い物もある）。戻す更新は policy に拒まれるので、その 1 回だけ外す。途中で止まった更新は触らない
        assertThat(recovery).doesNotContain("/app/<名前>").contains("--secret-id <10-data の名前>/<表の名前>", "`--stack-policy-during-update-body`",
                "`UPDATE_ROLLBACK_FAILED`");
        // label を付けてから、値を戻す。起動し直しを確かめてから、app を起動する
        assertThat(recovery.indexOf("--version-stage SES_WRONG_1")).isLessThan(recovery.indexOf("--version-stage AWSCURRENT"));
        assertThat(recovery.indexOf("has started")).isLessThan(recovery.indexOf("app を起動してかまいません"));
        assertThat(chapter("## 2.", "## 3.")).contains("`secretsmanager:ListSecretVersionIds`", "`secretsmanager:UpdateSecretVersionStage`");
    }

    /** 差分の確かめで見付かった、手順の言い方の誤り（矛盾・実際と違う表示・待つ時間）。 */
    @Test
    void 手順の言い方が実際の動きと合う() throws IOException {
        assertThat(chapter("### 7.1", "### 7.2")).contains("**app の task definition（`AppTaskDefinition`）を変える更新は、どれも次の 3 段で行います**",
                "app の task definition を変えない変更");
        assertThat(chapter("### 7.5", "## 8.")).contains("`None` と出たら").doesNotContain("何も出なければ");
        assertThat(chapter("### 3.5", "### 3.6")).contains("1 分ほど置いて");
        assertThat(chapter("## 10.", "## 11.")).contains("1 分ほど置いて").contains("`/<10-data の名前>/app-stack` を手で消さないでください");
        assertThat(text()).contains("| A31 | app または移行用の task の container が memory の不足で止められた");
        assertThat(chapter("### A.3", "## 13.")).contains("`ssm:ListTagsForResource`", "1 つ目の鍵", "30-app を削除した直後", "`SES_WRONG_1` の版",
                "貼る前の `get-stack-policy`", "app・移行用・ClamAV の 3 つ").doesNotContain("取り出せる");
        assertThat(text()).doesNotContain("get-secret-value");
        assertThat(chapter("### A.2", "### A.3")).contains("**必ず 1 つずつ**", "同じ AZ の 2 つの subnet", "ALB に無い AZ の app の subnet", "B28");
        assertThat(chapter("## 13.", "| B28 |")).isNotEmpty();
        assertThat(text().substring(0, text().indexOf("## 目次"))).contains("| 二段階認証の鍵の入替え（輪番） | 5 |");
    }

    /** 手順が触れる出力は、実際に template が出す。 */
    @Test
    void 手順が触れる出力はtemplateにある() throws IOException {
        Set<String> outputs = new TreeSet<>();
        CloudFormationTemplateTest.templates().forEach(template -> outputs.addAll(template.section("Outputs").keySet()));
        for (String output : List.of("AlbSubnetCidrs", "NatPublicIps", "DbHost", "DbMasterSecretArn", "AlbDnsName", "JobSecurityGroupId",
                "ClusterName", "MigratorTaskDefinitionArn", "MigratorNetworkConfiguration", "MigratorLogGroupName", "WafLogGroupName",
                "ServiceName", "MigratorExecutionRoleArn",
                "DbParameterGroupName", "DbSubnetGroupName", "DbSecurityGroupId", "AppLogGroupName", "MigratorAdminTaskDefinitionArn",
                "MigratorOpsTaskDefinitionArn", "OpsNetworkConfiguration", "JournalAdminTaskDefinitionArn", "JournalMigratorTaskDefinitionArn",
                "JournalNetworkConfiguration", "IntegrationTrustWriterAccessPointId")) {
            assertThat(text()).contains(output);
            assertThat(outputs).contains(output);
        }
        assertThat(String.valueOf(asMap(CfnFixtures.app(CfnFixtures.steady()).outputs().get("MigratorNetworkConfiguration")).get("Value")))
                .matches("awsvpcConfiguration=\\{subnets=\\[subnet-[0-9a-f]+,subnet-[0-9a-f]+],securityGroups=\\[sg-[0-9a-f]+],assignPublicIp=DISABLED}");
    }

    /** 追加の機能の表: 開く前に有効にする parameter が template にあり、使わない時は何も作らないと書く。費用の増える物に印を付ける。 */
    @Test
    void 追加の機能は開く前に有効にするparameterと費用を表に書き使わない時は何も作らない() throws IOException {
        String section = chapter("### 7.6", "### 7.7");
        assertThat(section).contains("**使わない機能の parameter は既定のままにしてください。秘密の値・role・security group・入口の規則・DB のどれも\n作られず、費用も増えません。**");
        Map<String, String> rows = new LinkedHashMap<>();
        Matcher row = Pattern.compile("(?m)^\\| ([^|`]+) \\| ([^|]+) \\| [^|]+ \\| ([^|]+) \\|$").matcher(section);
        while (row.find()) {
            if (!row.group(1).startsWith("機能") && !row.group(1).startsWith("---")) {
                rows.put(row.group(1).trim(), row.group(2) + " / " + row.group(3));
            }
        }
        // 機能の名前は、画面「機能の開放」の名前と同じ
        java.util.Properties messages = new java.util.Properties();
        try (var reader = Files.newBufferedReader(Path.of("src", "main", "resources", "messages.properties"), StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        assertThat(rows.keySet()).containsExactly(messages.getProperty("featureEnablement.unitName.NF06"),
                messages.getProperty("featureEnablement.unitName.NF05_INBOUND"), messages.getProperty("featureEnablement.unitName.NF05_OUTBOUND"),
                messages.getProperty("featureEnablement.unitName.NF07_RETENTION"));
        Set<String> parameters = new TreeSet<>();
        for (String stack : List.of("10-data", "30-app")) {
            parameters.addAll(CfnTemplate.load(stack).section("Parameters").keySet());
        }
        rows.forEach((feature, cells) -> {
            Matcher name = Pattern.compile("`([A-Za-z0-9]+)`").matcher(cells);
            while (name.find()) {
                assertThat(parameters).as(feature).contains(name.group(1));
            }
            assertThat(cells).as(feature).contains("増える");
        });
        assertThat(rows.get(messages.getProperty("featureEnablement.unitName.NF07_RETENTION"))).contains("15-hold-journal").contains("**大きく増える**");
        assertThat(section).contains("他の 9 つ").contains(messages.getProperty("featureEnablement.unitName.NF07_DSAR"));
        // 受信だけでも 10-data は送信と共用の 4 個を作る。受信なら ALB の subnet は /24〜/27。password を替える権限。stack の名前の決まり
        assertThat(rows.get(messages.getProperty("featureEnablement.unitName.NF05_INBOUND"))).contains("秘密の値 4 個");
        assertThat(chapter("## 2.", "## 3.")).contains("**/24〜/27**", "`secretsmanager:GetRandomPassword`", "`secretsmanager:PutSecretValue`");
        assertThat(section).contains("/24〜/27", "**stack の名前は、4 文字以上で、`aws`・`ssm` で始めません**");
        assertThat(chapter("## 13.", "| B31 |")).isNotEmpty();
        assertThat(chapter("### 3.6", "### 3.7")).contains("app と同じ subnet・security group");
    }

    private static String section(String stack) throws IOException {
        Matcher start = Pattern.compile("(?m)^### 4\\.[0-9] " + Pattern.quote(stack) + "$").matcher(text());
        assertThat(start.find()).as(stack).isTrue();
        Matcher end = Pattern.compile("(?m)^##").matcher(text());
        return text().substring(start.end(), end.find(start.end()) ? end.start() : text().length());
    }

    private static String chapter(String from, String to) throws IOException {
        return text().substring(text().indexOf("\n" + from), text().indexOf("\n" + to));
    }

    private static String text() throws IOException {
        return Files.readString(README, StandardCharsets.UTF_8);
    }
}
