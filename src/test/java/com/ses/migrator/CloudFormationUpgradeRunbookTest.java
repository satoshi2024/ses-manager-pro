package com.ses.migrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.ops.cloudformation.CfnFixtures;
import com.ses.ops.cloudformation.CfnStack;
import com.ses.ops.cloudformation.CfnTemplate;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企業の IT が読む、製品を新しい版にする手順書（{@code infra/aws/upgrade.md}）が、template・移行用の image・app の log・README・戻す手順書と
 * 食い違わないこと。前の版へ戻す作業は、版上げが失敗した時にだけ行うので、手順書の命令の誤りは、本番で戻す時に初めて見つかる。ここで template と
 * code に照らしておく。
 */
class CloudFormationUpgradeRunbookTest {

    private static final Path RUNBOOK = Path.of("infra", "aws", "upgrade.md");
    private static final Path RESTORE = Path.of("infra", "aws", "restore.md");
    private static final Path README = Path.of("infra", "aws", "README.md");
    private static final Path MIGRATOR_README = Path.of("ops", "migrator", "README.md");
    private static final Path DELIVERY_README = Path.of("scripts", "release", "delivery", "README.template.md");

    /** 手順書に書く、template の外の名前（RDS が返す項目・ECS が返す止まった理由）。 */
    private static final Set<String> AWS_NAMES = Set.of("DbiResourceId", "KmsKeyId", "CannotPullContainerError", "NotFound");

    /** 3.2 の表に無くてよい差し込み（使う場所で、何を書くかを決めている物）。 */
    private static final Set<String> LOCAL_PLACEHOLDERS = Set.of("名前", "値", "その行の名前", "変更セットの名前", "控えた ARN", "控えた ID", "日付");

    /** 命令の始めの語と、その命令を実行する task（手順書の同じ節に書く名前）。 */
    private static final Map<String, String> RUNNERS = Map.of("verify", "移行用の task", "migrate", "移行用の task", "restore", "移行用の task",
            "uploads", "点検の task", "journal", "保全の記録の DB の移行用の task");

    /**
     * snapshot から DB を作る命令（{@code aws rds restore-db-instance-from-db-snapshot}）に書く指定。AWS CLI v2 の命令の定義
     * （RestoreDBInstanceFromDBSnapshot）が受け付ける物で、10-data の DB の項目に対応する。
     */
    private static final Set<String> SNAPSHOT_RESTORE_FLAGS = Set.of("--db-instance-identifier", "--db-snapshot-identifier", "--db-instance-class",
            "--db-subnet-group-name", "--vpc-security-group-ids", "--db-parameter-group-name", "--multi-az", "--no-publicly-accessible", "--port",
            "--storage-type", "--ca-certificate-identifier", "--copy-tags-to-snapshot", "--deletion-protection", "--enable-cloudwatch-logs-exports",
            "--no-auto-minor-version-upgrade");

    /**
     * snapshot から DB を作る命令が受け付けない指定（AWS CLI v2 の RestoreDBInstanceFromDBSnapshot に、MaxAllocatedStorage・
     * PreferredMaintenanceWindow・EnablePerformanceInsights が無い）。作った後の DB の変更（ModifyDBInstance）で合わせる。
     */
    private static final Set<String> MODIFY_ONLY_FLAGS = Set.of("--max-allocated-storage", "--preferred-maintenance-window", "--no-enable-performance-insights");

    private static final String SERVER_UUID = "3f2504e0-4f89-11d3-9a0c-0305e82c3301";

    /** 7.1 の、stack policy が拒む変更を、変更の種類と resource の組で 1 行ずつ出す命令。 */
    private static final String DENY_PAIRS = "deny() { jq -r '.Statement[] | select(.Effect == \"Deny\") | ([.Action] | flatten[]) as $a"
            + " | ([.Resource] | flatten[]) as $r | \"\\($a) \\($r)\"' \"$1\" | sort -u; }";

    /** 7.1 の、template の出力の名前を出す命令。 */
    private static final String OUTPUT_NAMES = "outputs() { awk '/^Outputs:/{f=1;next} /^[^ #]/{f=0} f && /^  [A-Za-z0-9]+:/{print $1}' \"$1\" | sort; }";

    /**
     * 手順書の移行用の image の命令を、本物の引数の検査に通す。命令ごとに、それを実行する task を同じ節に書く。版上げの前の記録と、前の版へ
     * 戻した後の確かめは旧い版の image で、DB の更新は新しい版の image で行う。
     */
    @Test
    void 手順書の命令を移行用のimageが受け付け旧い版と新しい版のtaskを節に書く() throws Exception {
        String text = text();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map.Entry<String, String> section : sections(text).entrySet()) {
            Matcher written = Pattern.compile("\"command\":\\[([^\\]]+)]").matcher(section.getValue());
            while (written.find()) {
                String[] words = Pattern.compile("\"([^\"]+)\"").matcher(written.group(1)).results().map(word -> word.group(1)
                        .replace("<今の DB の版>", "203").replace("<保全の記録の DB の今の版>", "7").replace("<業務の DB の server_uuid>", SERVER_UUID)
                        .replaceAll("<[^>]+>", "db.example.com")).toArray(String[]::new);
                MigratorArguments arguments = MigratorArguments.parse(words);
                MigratorCommand command = MigratorApplication.commands().stream().filter(each -> each.name().equals(arguments.command()))
                        .findFirst().orElseThrow();
                arguments.allowOnly(command.options());
                if (command.options().contains(MigrationMode.OPTION)) {
                    MigrationMode mode = MigrationMode.of(arguments);
                    assertThat(mode).as(section.getKey()).isEqualTo(MigrationMode.UPGRADE);
                    if (command.options().contains(MigrationMode.FROM_VERSION)) {
                        assertThat(mode.fromVersion(arguments)).isIn("203", "7");
                    }
                }
                assertThat(arguments.required(JdbcTarget.EXPECT_HOST)).isEqualTo("db.example.com");
                boolean journal = command.name().startsWith("journal ");
                assertThat(arguments.required(JdbcTarget.EXPECT_SCHEMA)).isEqualTo(journal ? "privacy_journal" : "ses_manager_db");
                if (journal) {
                    assertThat(arguments.required(JournalCommands.APP_SERVER_UUID)).isEqualTo(SERVER_UUID);
                    assertThat(arguments.required(JournalCommands.APP_DB_HOST)).isEqualTo("db.example.com");
                }
                String first = command.name().split(" ")[0];
                assertThat(section.getValue()).as("%s の %s", section.getKey(), command.name()).contains(RUNNERS.get(first));
                counts.merge(command.name(), 1, Integer::sum);
            }
        }
        // 版上げの前と、前の版へ戻した後の verify（業務の DB と保全の記録の DB）、DB の更新、file の照合、ID の続き
        assertThat(counts).isEqualTo(Map.of("verify", 2, "journal verify", 2, "migrate", 1, "journal migrate", 1, "uploads verify", 1,
                "restore advance-ids", 1));
        // DB の更新は新しい版の image で、前の版へ戻した後の確かめは旧い版の image で行う
        assertThat(section(text, "### 6.2")).contains("旧い版の移行用の task", "`server.serverUuid`", "`server.hostname`", "`product.version`");
        assertThat(section(text, "### 7.3")).contains("新しい版の移行用の task", "**終了 code が 0 になるまで、`DesiredCount` を `0` のままにします**");
        assertThat(section(text, "### 11.10")).contains("旧い版の移行用の task", "`server.timeZone` が `Asia/Tokyo`", "B60");
        // 名前を変えた instance にまだ繋がっていると、旧い image は終了 code 0 にならない。終了 code より先に、繋がった先を見る
        assertThat(flat(section(text, "### 11.10"))).containsSubsequence("**終了 code に関わらず、先に** 証拠の `server.serverUuid` と `server.hostname` を見ます",
                "旧い版の image は「DB の版が新しい」として終了 code 0 になりません（B35）", "10 分ほど置いて", "**どちらかが** 6.2 の値と違えば",
                "（B60）", "作った instance に繋がった時: 終了 code が 0", "作った instance に繋がって失敗した時と", "DB の手順書の 4 章に従います");
        // 保全の記録の DB は、表を変える前に止まった失敗では戻さない
        assertThat(section(text, "### 13.1")).containsSubsequence("| 失敗して、証拠の `recovery.changedByThisRun` が `false` | 戻さない",
                "| 失敗して、`recovery.changedByThisRun` が `true` か空 | DB の手順書の 7.1 の 4 の条件");
        assertThat(Files.readString(MIGRATOR_README, StandardCharsets.UTF_8)).contains("| `changedByThisRun` | この実行で DB を変えたか。`false` = 変えていない");
        assertThat(section(text, "### 13.3")).contains("旧い版の保全の記録の DB の移行用の task", "11.10 の 1 の新しい値");
        assertThat(section(text, "### 14.2")).contains("旧い版の移行用の task");
        // 名前を変えた instance は新しい版の表を持つので、比べずに余裕だけで進める（比べる命令は、同じ DB の版の DB としか比べない）
        assertThat(section(text, "### 14.2")).contains("`--compare-host` は付けません");
        assertThat(text).doesNotContain("\"--compare-host", "\"lost-records\"", "FLYWAY_URL");
        // 証拠の行の印と、log を読む場所
        assertThat(text).contains("'" + MigratorEvidence.PREFIX.trim() + "'", "sed 's/^.*" + MigratorEvidence.PREFIX + "//'",
                "\"migrator/ses-migrator/${TASK##*/}\"", "`environment` は上書きしません");
    }

    /** snapshot から作る業務の DB の指定は、10-data の DB と全て同じ。snapshot から作る命令で指定できない物は、名前を入れ替える前に変更で合わせる。 */
    @Test
    void snapshotから作る業務のDBの指定は10_dataのDBと同じで作れない指定は変更で合わせる() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, Object> db = data.properties("Db");
        String section = section(text(), "### 11.3");
        Map<String, String> flags = flags(codeBlockContaining(section, "aws rds restore-db-instance-from-db-snapshot"));
        assertThat(db.get("DBInstanceIdentifier")).isEqualTo(CfnFixtures.DATA + "-db");
        assertThat(flags).containsEntry("--db-instance-identifier", "<10-data の名前>-db-r<印>")
                .containsEntry("--db-snapshot-identifier", "<10-data の名前>-pre-<印>")
                .containsEntry("--db-instance-class", "<DbInstanceClass の値>")
                .containsEntry("--db-parameter-group-name", "<DbParameterGroupName>")
                .containsEntry("--db-subnet-group-name", "<DbSubnetGroupName>")
                .containsEntry("--vpc-security-group-ids", "<DbSecurityGroupId>");
        assertSameAsTemplate(flags, db);
        assertOutputsPointToDb(data, db, "SecretsKeyArn");
        assertThat(section).contains("**`--db-parameter-group-name` を忘れると、", "B51");
        // 作った後に合わせる物
        Map<String, String> modify = flags(codeBlockContaining(section(text(), "### 11.5"), "--backup-retention-period"));
        assertThat(modify).containsEntry("--db-instance-identifier", "<10-data の名前>-db-r<印>")
                .containsEntry("--max-allocated-storage", "<DbMaxAllocatedStorageGiB の値>");
        assertModifyAsTemplate(modify, db);
        Map<String, String> secret = flags(codeBlockContaining(section(text(), "### 11.5"), "--manage-master-user-password"));
        assertThat(secret).containsEntry("--db-instance-identifier", "<10-data の名前>-db-r<印>").containsEntry("--master-user-secret-kms-key-id", "<SecretsKeyArn>");
        assertThat(section(text(), "### 11.5")).contains("戻す手順書の 5.3 の 1 の命令", "**別の鍵なら、ここで止めます**", "B52");
        // 10-data の template が知らない値（snapshot から作った DB を表す parameter）は無い。名前を入れ替えた DB を、そのまま Db として管理する
        assertThat(CfnTemplate.load("10-data").text()).doesNotContain("DBSnapshotIdentifier", "SourceDBInstanceIdentifier");
    }

    /** snapshot から作る保全の記録の DB の指定は、15-hold-journal の DB と全て同じ。時間帯と鍵は、保全の記録の DB の物。 */
    @Test
    void snapshotから作る保全の記録のDBの指定は15_hold_journalのDBと同じ() throws IOException {
        CfnStack journal = CfnFixtures.journal(Map.of());
        Map<String, Object> db = journal.properties("Db");
        String section = section(text(), "### 13.2");
        Map<String, String> flags = flags(codeBlockContaining(section, "aws rds restore-db-instance-from-db-snapshot"));
        assertThat(db.get("DBInstanceIdentifier")).isEqualTo(CfnFixtures.JOURNAL + "-db");
        assertThat(flags).containsEntry("--db-instance-identifier", "<15-hold-journal の名前>-db-r<印>")
                .containsEntry("--db-snapshot-identifier", "<15-hold-journal の名前>-pre-<印>")
                .containsEntry("--db-instance-class", "<15-hold-journal の DbInstanceClass の値>")
                .containsEntry("--db-parameter-group-name", "<保全の記録の DB の parameter group>")
                .containsEntry("--db-subnet-group-name", "<保全の記録の DB の subnet group>")
                .containsEntry("--vpc-security-group-ids", "<保全の記録の DB の security group>");
        assertSameAsTemplate(flags, db);
        assertOutputsPointToDb(journal, db, "JournalKeyArn");
        // 差し込みは、15-hold-journal の出力から控える
        assertThat(section(text(), "### 3.2")).contains("`<保全の記録の DB の parameter group>`・`<保全の記録の DB の subnet group>`・`<保全の記録の DB の security group>`",
                "15-hold-journal の出力の `DbParameterGroupName`・`DbSubnetGroupName`・`DbSecurityGroupId`", "`JournalKeyArn`");
        Map<String, String> modify = flags(codeBlockContaining(section, "--backup-retention-period"));
        assertThat(modify).containsEntry("--db-instance-identifier", "<15-hold-journal の名前>-db-r<印>")
                .containsEntry("--max-allocated-storage", "<15-hold-journal の DbMaxAllocatedStorageGiB の値>");
        assertModifyAsTemplate(modify, db);
        Map<String, String> secret = flags(codeBlockContaining(section, "--manage-master-user-password"));
        assertThat(secret).containsEntry("--master-user-secret-kms-key-id", "<JournalKeyArn>");
        // 業務の DB と時間帯が重ならない（同じ値を書き写す誤りを見つける）
        assertThat(db.get("PreferredBackupWindow")).isNotEqualTo(CfnFixtures.data(Map.of()).properties("Db").get("PreferredBackupWindow"));
    }

    /** 名前の入替えは、更新した DB を先に退かしてから、snapshot から作った DB を元の名前にする。名前は RDS の上限（63 文字）に収まる。 */
    @Test
    void 名前の入替えは更新したDBを先に退かしてから作ったDBを元の名前にする() throws IOException {
        String text = text();
        for (Map.Entry<String, String> swap : Map.of("### 11.6", "<10-data の名前>", "### 13.2", "<15-hold-journal の名前>").entrySet()) {
            String stack = swap.getValue();
            assertThat(section(text, swap.getKey())).containsSubsequence(
                    "--db-instance-identifier " + stack + "-db --new-db-instance-identifier " + stack + "-db-ng-<印> --apply-immediately",
                    "until s=$(aws rds describe-db-instances --db-instance-identifier " + stack + "-db-ng-<印> ",
                    "do sleep 30; done; echo \"$s\"",
                    "1 つ目の最後に `available` が出てから、2 つ目を行います。",
                    "--db-instance-identifier " + stack + "-db-r<印> --new-db-instance-identifier " + stack + "-db --apply-immediately",
                    "until s=$(aws rds describe-db-instances --db-instance-identifier " + stack + "-db ",
                    "do sleep 30; done; echo \"$s\"");
        }
        assertThat(text).doesNotContain("wait db-instance-available");
        // DB と snapshot の待ちは、待っても変わらない状態でも止まり、その状態を表示する（永久に待たない）
        assertThat(text).doesNotContain("= available ]");
        Matcher wait = Pattern.compile("until s=\\$\\(aws rds (describe-db-instances|describe-db-snapshots) ([^\\n]+)\\)\\n\\s*case \"\\$s\" in ([^)]+)\\) true ;; "
                + "\\*\\) false ;; esac\\n\\s*do sleep [0-9]+; done; echo \"\\$s\"").matcher(text);
        Map<String, Integer> kinds = new LinkedHashMap<>();
        while (wait.find()) {
            List<String> states = List.of(wait.group(3).split("\\|"));
            String call = wait.group(2);
            assertThat(states).as(wait.group()).contains("available", "failed");
            String kind;
            if (wait.group(1).equals("describe-db-snapshots")) {
                // snapshot は、消されている時と、無い時（error の文に NotFound）も止まる
                kind = "snapshot";
                assertThat(states).as(wait.group()).contains("deleting", "*NotFound*");
                assertThat(call).as(wait.group()).endsWith(" 2>&1");
            } else if (call.contains("-db-r<印> ")) {
                // snapshot から作る DB は、消されている・止まっている・無い時も止まる
                kind = "作る";
                assertThat(states).as(wait.group()).contains("deleting", "stopped", "*NotFound*", "incompatible-*", "inaccessible-*", "restore-error", "storage-full");
                assertThat(call).as(wait.group()).endsWith(" 2>&1");
            } else {
                // 名前の入替えは、新しい名前がまだ無い間は待ち続ける
                kind = "名前の入替え";
                assertThat(states).as(wait.group()).contains("incompatible-*", "inaccessible-*", "restore-error", "storage-full").doesNotContain("*NotFound*");
                assertThat(call).as(wait.group()).endsWith(" 2>/dev/null");
            }
            kinds.merge(kind, 1, Integer::sum);
        }
        // 6.3 の snapshot、11.3・13.2 の作る待ち、11.6・13.2 の名前の入替えの待ち（2 つずつ）
        assertThat(kinds).isEqualTo(Map.of("snapshot", 1, "作る", 2, "名前の入替え", 4));
        assertThat(Pattern.compile("until s=\\$\\(aws rds ").matcher(text).results().count()).isEqualTo(7L);
        assertThat(flat(section(text, "## 1."))).contains("作る DB と snapshot の待ちは、相手が無い時も、`NotFound` を含む error の文を表示して止まります",
                "名前の入替えの待ちは、新しい名前がまだ無い間は待ち続けます");
        assertThat(section(text, "## 1.")).contains("`available` 以外が出た時は、その段で止め");
        assertThat(section(text, "### 11.6")).contains("`DbiResourceId` が 6.3 の 1 の値と **違う**", "B35");
        // stack の名前は 40 文字まで（README の 3.1）。最も長い名前でも RDS の 63 文字に収まる
        assertThat(Files.readString(README, StandardCharsets.UTF_8)).contains("40 文字まで");
        for (String suffix : List.of("-db-ng-20261208z", "-db-r20261208z", "-drill-20261208")) {
            assertThat(40 + suffix.length()).as(suffix).isLessThanOrEqualTo(63);
        }
        // DB の event の通知は、元の名前を指すように付け替える
        assertThat(section(text, "### 11.8")).contains("--source-identifier <10-data の名前>-db-ng-<印>", "--source-identifier <10-data の名前>-db", "B38");
        assertThat(section(text, "### 13.2")).contains("11.8 の命令で", "`<15-hold-journal の名前>-db`");
        CfnTemplate app = CfnTemplate.load("30-app");
        assertThat(app.text()).contains("${HoldJournalStackName}-DbInstanceIdentifier", "${DataStackName}-DbInstanceIdentifier");
    }

    /**
     * 名前を入れ替えた後は、`DbRestoreMark` を変えた更新で CloudFormation に読み直させる。15-hold-journal にも同じ parameter があり、DB にタグが
     * 付くだけで置換されず、出力も変わらない。stack policy は DB の変更を拒まない。更新の前に、DB の管理者の task を外す。
     */
    @Test
    void 保全の記録のDBも作業の印で読み直させDBは置換されない() throws Exception {
        CfnStack plainStack = CfnFixtures.journal(Map.of());
        for (String mark : List.of("20261208", "20261208b")) {
            CfnStack marked = CfnFixtures.journal(Map.of("DbRestoreMark", mark));
            assertThat(marked.parameterProblems()).as(mark).isEmpty();
            assertThat(marked.properties("Db").get("Tags")).isEqualTo(List.of(Map.of("Key", "ses-db-restore-mark", "Value", mark)));
            assertThat(marked.exports()).isEqualTo(plainStack.exports());
        }
        for (String wrong : List.of("Mark", "-20261208", "2026_12_08")) {
            assertThat(CfnFixtures.journal(Map.of("DbRestoreMark", wrong)).parameterProblems()).as(wrong).isNotEmpty();
        }
        Map<String, Object> plain = new LinkedHashMap<>(plainStack.properties("Db"));
        assertThat(plain).doesNotContainKey("Tags");
        Map<String, Object> marked = new LinkedHashMap<>(CfnFixtures.journal(Map.of("DbRestoreMark", "20261208")).properties("Db"));
        marked.remove("Tags");
        assertThat(marked).isEqualTo(plain);
        // 10-data と同じ形・同じタグ
        Map<String, Object> data = asMap(CfnTemplate.load("10-data").section("Parameters").get("DbRestoreMark"));
        Map<String, Object> journal = asMap(CfnTemplate.load("15-hold-journal").section("Parameters").get("DbRestoreMark"));
        assertThat(journal.get("AllowedPattern")).isEqualTo(data.get("AllowedPattern"));
        assertThat(journal.get("Default")).isEqualTo("");
        assertThat(CfnFixtures.data(Map.of("DbRestoreMark", "20261208")).properties("Db").get("Tags"))
                .isEqualTo(CfnFixtures.journal(Map.of("DbRestoreMark", "20261208")).properties("Db").get("Tags"));
        // stack policy は、DB の置換と削除だけを拒み、変更（タグの付け替え）は拒まない
        for (String name : List.of("stack-policy-10-data.json", "stack-policy-15-hold-journal.json")) {
            Map<String, Object> policy = asMap(new ObjectMapper().readValue(Files.readString(CfnTemplate.DIRECTORY.resolve(name), StandardCharsets.UTF_8), Map.class));
            boolean replaceDenied = false;
            for (Object each : (List<?>) policy.get("Statement")) {
                Map<String, Object> statement = asMap(each);
                if (!"Deny".equals(statement.get("Effect")) || !((List<?>) statement.get("Resource")).contains("LogicalResourceId/Db")) {
                    continue;
                }
                assertThat(statement.get("Action")).as(name).isEqualTo(List.of("Update:Replace", "Update:Delete"));
                replaceDenied = true;
            }
            assertThat(replaceDenied).as(name).isTrue();
        }
        // 更新の前提: 保全の記録の DB の管理者の secret の出力は、DB の管理者の task を作る間だけ 30-app に読まれる
        Map<String, String> withJournal = CfnFixtures.with(CfnFixtures.steady(), CfnFixtures.HOLD_JOURNAL);
        CfnStack app = CfnFixtures.app(withJournal);
        CfnStack admin = CfnFixtures.app(CfnFixtures.with(withJournal, CfnFixtures.ADMIN_TASK));
        List<String> readers = app.template().resources().entrySet().stream()
                .filter(entry -> String.valueOf(entry.getValue()).contains("{HoldJournalStackName}-DbMasterSecretArn")).map(Map.Entry::getKey).toList();
        assertThat(readers).isNotEmpty().allSatisfy(id -> {
            assertThat(app.created(id)).as(id).isFalse();
            assertThat(admin.created(id)).as(id).isTrue();
        });
        String text = text();
        assertThat(section(text, "### 11.7")).containsSubsequence("`EnableDatabaseAdminTask` が `false`", "MasterUserSecret.[SecretArn,SecretStatus,KmsKeyId]",
                "`DbRestoreMark` を `<印>`", "`EnableOperationsTask` を `true`", "戻す手順書の 5.6 の 3", "`DbMasterSecretArn`", "B37",
                "detect-stack-resource-drift --stack-name <10-data の名前> --logical-resource-id Db");
        assertThat(section(text, "### 13.2")).containsSubsequence("`EnableDatabaseAdminTask` が `false`", "`DbRestoreMark` を `<印>`", "`DbMasterSecretArn`", "B55",
                "detect-stack-resource-drift --stack-name <15-hold-journal の名前> --logical-resource-id Db", "B56");
        // 印は今の値と違う物にする（同じ値では読み直さない）
        assertThat(section(text, "## 1.")).contains("**10-data（使う時は 15-hold-journal も）の\n  今の `DbRestoreMark` と同じ値にはしません**");
    }

    /** 手順の順番（記録 → 止める → 記録と snapshot → stack と DB の更新 → 作業の端末だけで起動して確かめる → 利用者を入れる）と、戻す順番。 */
    @Test
    void 手順は止めて記録してから更新し確かめてから利用者を入れる順() throws IOException {
        String text = text();
        List<String> toc = new ArrayList<>();
        Matcher item = Pattern.compile("(?m)^([0-9]+)\\. (.+)$").matcher(text.substring(text.indexOf("## 目次"), text.indexOf("## 1.")));
        while (item.find()) {
            toc.add(item.group(1) + ". " + item.group(2));
        }
        List<String> headings = Pattern.compile("(?m)^## ([0-9]+\\. .+)$").matcher(text).results().map(each -> each.group(1)).toList();
        assertThat(toc).isEqualTo(headings).hasSize(16);
        assertThat(text).containsSubsequence(
                "--check-only",
                "aws ecr describe-images",
                "## 5. 止める",
                "`DesiredCount` だけを `0` にして更新します",
                "`SchedulerEnabled` を `false`",
                "## 6. 版上げの前の記録",
                "get-template --stack-name \"$s\" --template-stage Original",
                "\"command\":[\"verify\"",
                "aws rds create-db-snapshot",
                "aws backup start-backup-job",
                "## 7. stack と DB を新しい版にする",
                "**stack policy を新しい file に入れ替えてから**",
                "### 7.2 30-app を新しい template と digest にする",
                "\"command\":[\"migrate\"",
                "\"command\":[\"journal\",\"migrate\"",
                "`DesiredCount` だけを `1` にして更新します",
                "## 9. 業務の確かめ",
                "## 10. 利用者を入れる",
                "## 11. 失敗から前の版へ戻す",
                "aws rds restore-db-instance-from-db-snapshot",
                "### 11.4 30-app を旧い版に戻す",
                "--max-allocated-storage <DbMaxAllocatedStorageGiB の値>",
                "--new-db-instance-identifier <10-data の名前>-db-ng-<印>",
                "`DbRestoreMark` を `<印>`",
                "remove-source-identifier-from-subscription",
                "\"command\":[\"verify\"",
                "\"command\":[\"uploads\",\"verify\"",
                "`DesiredCount` だけを `1` にして更新します",
                "### 11.12 利用者を入れる");
        // 止める時は、定期の処理を止め、利用者を入れない。開いている機能は閉じない（閉じると開き直しが要る）
        String stop = section(text, "## 5.");
        assertThat(stop).contains("`ClientCidr` を作業する端末の address（/32）", "`ClientCidr2`・`ClientCidr3` を空", "`FeatureEnablementAllowed` と",
                "は変えない", "`EnableDatabaseAdminTask` が `false`");
        // 記録を終えるまで更新しない（file の backup は job を始めれば足り、終わるのは 8 章の前）。DB の更新と file の backup が済むまで app を
        // 起動しない。2 つの決まりが食い違わない
        String record = flat(section(text, "## 6."));
        assertThat(record).doesNotContain("**6 章を終えるまで、7 章へ進みません。**").contains(
                "**6.1〜6.3 と、6.4 の job の開始（job の ID を 3.2 の表に控える）と、6.5 の記録（後で書き足す欄を除く）を終えるまで、7 章へ進みません。**",
                "6.5 に書いた file の backup の復旧ポイント（6.4 の 2 の代わりの物を含む）の `COMPLETED`は、8 章の前に確かめます");
        // 6.5 を飛ばして 7 章へ進まない。8 章の前に待つのは、6.5 に書いた復旧ポイント（1 時間ごとの backup の代わりの物を含む）
        assertThat(flat(section(text, "### 6.4"))).containsSubsequence("--logical-resource-id BackupRole", "aws backup start-backup-job", "--lifecycle DeleteAfterDays=35",
                "echo \"$JOB\"", "job の ID を控え、6.5 の記録を書いて残したら", "7 章へ進んでかまいません", "6.5 を飛ばして 7 章へ進みません",
                "8 章の前に、job が終わったことを確かめます", "aws backup describe-backup-job", "`COMPLETED`", "6.5 の記録に書き足します", "B58",
                "**6.5 に書いた復旧ポイント（下の代わりの物を含む）が `COMPLETED` になるまで、8 章（app の起動）へ進みません。**",
                "その復旧ポイントの ARN を、代わりの物として6.5 に書きます（6.5 の書式の「代わりの物か」に、そう書きます）");
        // 後で書き足す欄（6.4 の復旧ポイント、7.3・7.4 の証拠）も、書式に欄がある
        String format = flat(section(text, "### 6.5"));
        assertThat(format).contains("7 章の前に、分かっている所まで書いて残します", "6.4 の復旧ポイントの ARN は 6.4 の 2 の後（8 章の前）に",
                "DB の更新を始めた時刻と業務の DB の更新の証拠は 7.3 で、保全の記録の DB の更新の証拠は 7.4 で書き足します",
                "- file のオンデマンドの backup: job の ID / 復旧ポイントの ARN（6.4 の 2 の後に書き足す） / 代わりの物か（6.4 の 2）",
                "DB の更新を始めた時刻は 7.3 で書き足す",
                "- 業務の DB の更新（7.3 で書き足す）: 終了 code / product.version / schema.latestVersion / schema.appliedVersioned / snapshot <10-data の名前>-post-<印>",
                "- 保全の記録の DB の更新（使う時。7.4 で書き足す）: 終了 code / schema.appliedVersioned / schema.appliedRepeatable / schema.journalBefore /"
                        + "（失敗した時）schema.journalAfter と recovery.changedByThisRun");
        assertThat(flat(section(text, "### 7.3"))).contains("「DB の更新を始めた時刻」として書き、6.5 の記録にも書き足します", "`schema.appliedVersioned` を、6.5 の記録に書きます",
                "その名前も 6.5 の記録に書きます");
        assertThat(flat(section(text, "### 7.4"))).contains("`schema.journalBefore` を、6.5 の記録に書きます",
                "証拠の `schema.journalAfter` と `recovery.changedByThisRun` も 6.5 の記録に書き");
        assertThat(flat(section(text, "## 8."))).contains(
                "**7.3（使う時は 7.4 も）が終了 code 0 で終わり、6.5 に書いた file の backup の復旧ポイント（6.4 の 2 の代わりの物を含む）が `COMPLETED` になってから行います。**",
                "6.5 の記録に、その復旧ポイントの ARN を書き足してあること", "7.5 の段がある時は、それも終えた", "`SchedulerEnabled` は `false`、送信元は作業する端末だけの");
        // 11.10 の 2 で補う元も、6.5 に書いた復旧ポイント（代わりの物を含む）
        assertThat(flat(section(text, "### 11.10"))).contains("6.5 に書いた復旧ポイント（6.4 の物か、6.4 の 2 の代わりの物。");
        // その版だけに要る段は 7.4 の後・8 章の前。DB の管理者の task は 11 章の更新の前提なので、外してから進む
        assertThat(text).containsSubsequence("### 7.4 保全の記録の DB を更新する", "### 7.5 その版だけに要る段", "## 8. app を起動する");
        assertThat(flat(section(text, "### 7.5"))).contains("`journal accounts create`", "`EnableDatabaseAdminTask` を `true` にして行った時は、終わったら `false` に戻してから 8 章へ進みます",
                "11.7 と 13.2 の 5 の更新が失敗します");
        // 6 章で取りやめた時（app を止めた後・stack と DB を変える前）の行き先
        String decide = section(text, "### 11.1");
        assertThat(decide).containsSubsequence("| 4 章で、", "| 6 章で取りやめた（5 章で app を止めた後。6.2 の `verify` が直せない、snapshot か file の backup を取れない） | 30-app も DB も変わっていない。DB は戻さない。",
                "それ以外は 11.11・11.12 を行う（5 章の 2 で閉じた機能も、11.12 の 2 で開き直す） |", "| 7.1・7.2 の更新を中止した");
        for (String abort : List.of("## 6.", "### 6.2", "### 6.3")) {
            assertThat(section(text, abort)).as(abort).contains("11.1 の表の「6 章で取りやめた」の行に従います");
        }
        assertThat(flat(section(text, "### 6.4"))).containsSubsequence("7.3 の前なら版上げを取りやめ、11.1 の表に従います（7.1・7.2 で",
                "stack を更新する前なら「6 章で取りやめた」の行", "更新した後なら「7.1・7.2」の行");
        assertThat(flat(section(text, "### 11.12"))).contains("11.7・11.10 を行っていない時（6 章や 7.1・7.2 で取りやめた時）は、`EnableOperationsTask` を変えていないので、この 2 つは飛ばします");
        // 利用者を入れた後は戻れない。戻すのは利用者を入れる前だけ
        assertThat(section(text, "## 10.")).contains("**この章の 2 を終えると、11 章（前の版へ戻す）はできなくなります**", "14.3");
        assertThat(section(text, "## 11.")).contains("**利用者を入れる前（10 章の 2 の前）までだけ**");
        // 30-app は 10-data より先に戻し、点検の task は 30-app の後に 10-data で外す
        assertThat(section(text, "### 11.12")).containsSubsequence("`EnableOperationsTask` を `false` に戻します", "10-data の `EnableOperationsTask` を `false`",
                "逆の順では");
        // 30-app の旧い template と parameter は、版上げの前に保存した物と比べてから戻す
        assertThat(section(text, "### 11.4")).contains("aws cloudformation describe-change-set --stack-name <30-app の名前> --change-set-name <変更セットの名前> --query Parameters",
                "<30-app の名前>.parameters.json", "B54", "`CannotPullContainerError`");
        // 利用者を入れた後に戻す時（14.3）は、戻す手順書の 4 章の 3 で変えた値を、11.4 で 6.1 の値に戻さない
        List<String> restoreStop = List.of("`SchedulerEnabled`", "`FeatureEnablementAllowed`", "`ClientCidr`", "`ClientCidr2`", "`ClientCidr3`");
        assertThat(flat(section(text, "### 14.3"))).contains("11.4 の 2・3 の「6.1 で保存した値」は、次のとおりに読み替えます。" + String.join("・", restoreStop)
                        + " は、戻す手順書の 4 章の 3 で変えた今の値のままにします",
                "11.4 の 3 の `diff` には、これらの行だけが出ます", "旧い template に無い parameter（新しい版で増えた物）は、30-app に無いので戻しません");
        String restoreStopSection = section(Files.readString(RESTORE, StandardCharsets.UTF_8), "## 4.");
        assertThat(restoreStopSection).contains("`SchedulerEnabled` を `false`", "`FeatureEnablementAllowed` を `false`", "`ClientCidr` を作業する端末の address（/32）",
                "`ClientCidr2`・`ClientCidr3` を空");
        assertThat(section(Files.readString(RESTORE, StandardCharsets.UTF_8), "### 3.2")).contains("30-app の " + String.join("・", restoreStop.subList(2, 5)) + "・"
                + String.join("・", restoreStop.subList(0, 2)) + " の今の値");
        assertThat(section(text, "### 6.1")).contains("get-stack-policy --stack-name \"$s\"", "describe-stacks --stack-name \"$s\" --query 'Stacks[0].Parameters'",
                "endswith(\"ImageDigest\")");
    }

    /** 戻せる変更と戻せない変更。DB の版は下げられないので別の版にし、秘密の値と鍵は消さない。file の置き場所の形は版上げで変えない。 */
    @Test
    void 戻せない変更の決まりを書く() throws IOException {
        String text = section(text(), "## 2.");
        assertThat(text).contains("| 秘密の値・鍵 | 増やせても消せない |", "`EngineVersion`", "**下げられない**", "**別の版**", "B57",
                "| file の置き場所の形", "`current` が指す版の directory を切り替えることを含む", "版上げでは変えない", "**足すだけ**", "「削除」");
        // DB の版を上げる版も、前の版へ戻すのはこの手順書の 11 章（その時だけ、10-data と 15-hold-journal を旧い template に戻す）
        assertThat(flat(text)).contains("DB の版を上げる版が失敗した時に前の版へ戻すのは、この手順書の 11 章です", "11.5 の 1 で確かめる。B57",
                "10-data（と 15-hold-journal）も旧い template で更新し直す（11.7 の 2・13.2 の 5）");
        assertThat(flat(section(text(), "### 11.7"))).contains("**DB の版を上げる版（2 章）を戻す時だけ**", "6.1 で保存した `<10-data の名前>.yaml`");
        assertThat(flat(section(text(), "### 13.2"))).contains("**DB の版を上げる版（2 章）を戻す時だけ**", "6.1 で保存した `<15-hold-journal の名前>.yaml`",
                "`apply` が `pending-reboot` の時だけ、11.5 の 3 と同じに再起動し");
        assertThat(flat(section(text(), "### 11.5"))).contains("`version` が違う時と、`og` が既定と違う時は、自分では合わせず、ここで止めて");
        String b57 = Files.readString(README, StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("| B57 |")).findFirst().orElseThrow();
        assertThat(b57).contains("版上げの手順書の 11.5 の 1 で（名前を入れ替える前に）止め", "版上げの手順書の 11.7 の 3 のとおり中止して名前を逆に入れ替え");
        // 変更セットに「削除」として出ない変更（拒む文・出力・DB と parameter group の変更）も、7.1 で見つけて問い合わせる
        assertThat(flat(text)).contains("後の 3 つは、変更セットに「削除」として出ません。2 つ目と 3 つ目は 7.1 の 1 で template と stack policy を比べて、"
                        + "4 つ目は 7.1 の 2 で変更セットの「変更」を見て見つけます",
                "- 新しい stack policy で、拒む文（Deny）が減った", "- 新しい template で、出力が減った", "- `Db` か DB の parameter group の「変更」が出て");
        String update = section(text(), "### 7.1");
        assertThat(update).contains(DENY_PAIRS, OUTPUT_NAMES, "comm -23 <(deny <10-data の名前>.policy.json) <(deny <新しい一式の directory>/cloudformation/stack-policy-10-data.json)",
                "comm -23 <(outputs <10-data の名前>.yaml) <(outputs <新しい一式の directory>/cloudformation/10-data.yaml)");
        assertThat(flat(update)).containsSubsequence("2. 違う stack は", "`Db` か DB の parameter group の「変更」が出た時は、新しい一式の `CHANGELOG.md` に、その変更と、前の版の",
                "でも使えることが書かれていることを確かめます。書かれていない時は中止します");
        // 4 章の 3 は、比べる命令の定義を、使う前に自分で持つ（7.1 は後の章なので、まだ定義されていない）
        String receive = section(text(), "## 4.");
        assertThat(flat(receive)).contains("同じ directory で、7.1 の 1 と同じ 2 つの確かめ（拒む文と出力が減っていないこと）を次の命令で行います",
                "> <20-registry の名前>.yaml", "> <20-registry の名前>.policy.json", "cp -r cloudformation CHANGELOG.md ~/delivery-<新しい版>/",
                "以後、「新しい一式の `CHANGELOG.md`」は、写した `<新しい一式の directory>/CHANGELOG.md` を読みます");
        assertThat(receive).containsSubsequence(DENY_PAIRS, OUTPUT_NAMES, "comm -23 <(deny <20-registry の名前>.policy.json) <(deny cloudformation/stack-policy-20-registry.json)",
                "comm -23 <(outputs <20-registry の名前>.yaml) <(outputs cloudformation/20-registry.yaml)");
        assertThat(Pattern.compile(Pattern.quote(DENY_PAIRS)).matcher(text()).results().count()).isEqualTo(2L);
        assertThat(Pattern.compile(Pattern.quote(OUTPUT_NAMES)).matcher(text()).results().count()).isEqualTo(2L);
        // 7.1 の awk は、template の出力の名前を全て拾う（出力の名前は、Outputs の下に 2 文字下げて書く）。jq は、拒む文の変更の種類と resource
        // を全て拾う（文字か一覧の Action と Resource だけを使い、条件や除外を付けない）
        for (String name : List.of("10-data", "15-hold-journal", "20-registry")) {
            CfnTemplate template = CfnTemplate.load(name);
            String body = template.text().substring(template.text().indexOf("\nOutputs:\n") + "\nOutputs:\n".length());
            Matcher next = Pattern.compile("(?m)^[^ #\\n]").matcher(body);
            String outputs = next.find() ? body.substring(0, next.start()) : body;
            Set<String> found = Pattern.compile("(?m)^  ([A-Za-z0-9]+):").matcher(outputs).results().map(each -> each.group(1))
                    .collect(Collectors.toCollection(TreeSet::new));
            assertThat(found).as(name).isEqualTo(new TreeSet<>(template.section("Outputs").keySet())).isNotEmpty();
            Map<String, Object> policy = asMap(new ObjectMapper().readValue(Files.readString(CfnTemplate.DIRECTORY.resolve("stack-policy-" + name + ".json"),
                    StandardCharsets.UTF_8), Map.class));
            for (Object each : (List<?>) policy.get("Statement")) {
                Map<String, Object> statement = asMap(each);
                assertThat(statement.keySet()).as(name).isSubsetOf("Effect", "Action", "Principal", "Resource");
                for (String key : List.of("Action", "Resource")) {
                    Object value = statement.get(key);
                    assertThat(value instanceof String || (value instanceof List<?> list && list.stream().allMatch(String.class::isInstance))).as(name + " " + key).isTrue();
                }
            }
        }
        // 20-registry は上書きできない設定で、消す規則が無いので、旧い digest の image が残る。30-app は digest で image を指す
        CfnTemplate registry = CfnTemplate.load("20-registry");
        List<String> repositories = registry.ofType("AWS::ECR::Repository");
        assertThat(repositories).hasSize(3);
        for (String repository : repositories) {
            assertThat(registry.properties(repository)).containsEntry("ImageTagMutability", "IMMUTABLE").doesNotContainKey("LifecyclePolicy");
            assertThat(registry.resource(repository)).containsEntry("DeletionPolicy", "RetainExceptOnCreate");
        }
        assertThat(CfnTemplate.load("30-app").text()).contains("${Repository}@${AppImageDigest}", "${Repository}@${MigratorImageDigest}",
                "${Repository}@${ClamavImageDigest}");
        // DB の版は自動で上げない（上げる版は製品の提供元が template ごと替える）
        for (String name : List.of("10-data", "15-hold-journal")) {
            Map<String, Object> db = CfnTemplate.load(name).properties("Db");
            assertThat(db).as(name).containsEntry("AutoMinorVersionUpgrade", false).containsKey("EngineVersion");
        }
        assertThat(Files.readString(README, StandardCharsets.UTF_8)).contains("DB の版は下げられない");
    }

    /**
     * 版上げの間は、外へ出る物を作らない。定期の処理を止め、外部システムからの受信は閉じる。外部システムへの送信は閉じない（閉じると、送る前の
     * event が、開き直した後の特別な送り直しを待つ物に移される）。
     */
    @Test
    void 版上げの間は定期の処理を止め外部システムへの送信は閉じない() throws IOException {
        Properties messages = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("src", "main", "resources", "messages.properties"), StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        String inbound = messages.getProperty("featureEnablement.unitName.NF05_INBOUND");
        String outbound = messages.getProperty("featureEnablement.unitName.NF05_OUTBOUND");
        String stop = section(text(), "## 5.");
        assertThat(stop).contains("「" + inbound + "」を\n   閉じます", "**「" + outbound + "」は閉じません。**");
        String sources = mainSources();
        assertThat(sources).contains("public int drainUnsentAfterDefinitiveClosure()", "last_error_code='STARTUP_REVALIDATION_REQUIRED'",
                "class IntegrationHubWebhookDeliveryScheduler", "class ManagementReportScheduler", "class AccountingIntegrationWorker");
        String sends = section(text(), "### 14.1");
        assertThat(sends).contains("| 通知の外への転送（社内の chat。", "| mail（請求書の送付・提案の mail など） |", "| 定期の管理の報告（使う時） |",
                "| " + outbound + "（使う時） |", "| " + inbound + "（使う時） |", "| freee（使う時） |");
        assertThat(section(text(), "### 11.12")).contains("「" + inbound + "」を閉じた時は", "README の 7.6 の");
        assertThat(section(text(), "## 10.")).contains("「" + inbound + "」を閉じた時は", "README の 7.6 の");
        // 画面の操作で作られた通知は、定期の処理を待たずに、その操作の直後に送られる（9 章で書き込みの操作をした時だけ関係する）
        assertThat(sources).contains("Runnable dispatch = () -> notificationOutboxService.dispatchOne(dispatchOutboxId);", "public void afterCommit() {");
        assertThat(sends).contains("ただし、画面の操作で作られた通知は、その操作の直後に送られる（9 章で登録などの操作をした時だけ）",
                "9 章の操作で送られた通知は、社内の chat の読み手に、無い物として扱うよう知らせる");
    }

    /** 確かめる log の語は、app が実際に出す物と同じ（語が違えば、起動の失敗や確かめの間の操作を見落とす）。 */
    @Test
    void 確かめるlogの語はappが実際に出す物() throws IOException {
        String sources = mainSources();
        String text = text();
        for (String marker : List.of("API操作監査", "FEATURE_ENABLEMENT_EVENT", "errorCode=FEATURE_AUTO_CLOSE_PENDING", "[schema guard]",
                "[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）", "[privacy-hold] 判断を保留します（gateはUNAVAILABLEのまま）")) {
            assertThat(text).as(marker).contains(marker);
            assertThat(sources.contains(marker.replaceFirst("^errorCode=", ""))).as(marker).isTrue();
        }
        assertThat(sources.contains("API操作監査: user={} method={} uri={} status={} ")).isTrue();
        assertThat(sources.contains("FEATURE_ENABLEMENT_EVENT tenant={} subjectType={} subjectKey={} subjectId={} eventType={} from={} to={} ")).isTrue();
        assertThat(sources.contains("\"AUTO_CLOSED\"")).isTrue();
        assertThat(text).contains("`eventType=AUTO_CLOSED`", "`subjectKey=`", "@message like /status=2\\d\\d /",
                "@message like /uri=\\/api\\/privacy\\/\\S+ status=2\\d\\d /");
    }

    /** 手順書の parameter・出力・resource の名前は、template にある物だけ。 */
    @Test
    void 手順書の名前はtemplateのparameterと出力とresourceにある() throws IOException {
        Set<String> known = new TreeSet<>(AWS_NAMES);
        for (String name : List.of("10-data", "15-hold-journal", "20-registry", "30-app")) {
            CfnTemplate template = CfnTemplate.load(name);
            known.addAll(template.section("Parameters").keySet());
            known.addAll(template.section("Outputs").keySet());
            known.addAll(template.resources().keySet());
        }
        known.addAll(asMap(asMap(CfnTemplate.load("10-data").resources().get("Db")).get("Properties")).keySet());
        Set<String> written = new TreeSet<>();
        Matcher name = Pattern.compile("`<?([A-Z][a-z]+[A-Za-z0-9]*)>?`|<([A-Z][a-z]+[A-Za-z0-9]*)>").matcher(text());
        while (name.find()) {
            written.add(name.group(1) != null ? name.group(1) : name.group(2));
        }
        assertThat(written).contains("DbRestoreMark", "MigratorImageDigest", "JournalMigratorTaskDefinitionArn");
        assertThat(new TreeSet<>(written.stream().filter(each -> !known.contains(each)).toList())).isEmpty();
        // 使う間だけの parameter は、終わったら戻す
        assertThat(section(text(), "### 16.4")).contains("10-data の `EnableOperationsTask` が `false`", "`EnableDatabaseAdminTask`・`EnableOperationsTask` が `false`");
    }

    /** 命令の中の差し込み（{@code <…>}）は、3.2 の表で控える値か、使う場所で決める物だけ。 */
    @Test
    void 差し込みは3_2の表で控える値か使う場所で決める物() throws IOException {
        String text = text();
        String table = section(text, "### 3.2");
        Set<String> missing = new TreeSet<>();
        Matcher placeholder = Pattern.compile("<([^<>\\n]+)>").matcher(text);
        int count = 0;
        while (placeholder.find()) {
            String written = placeholder.group(1);
            String name = written.replaceFirst(" の値$", "");
            count++;
            if (!table.contains("<" + written + ">") && !table.contains("`" + name + "`") && !LOCAL_PLACEHOLDERS.contains(written)) {
                missing.add(written);
            }
        }
        assertThat(count).isGreaterThan(100);
        assertThat(missing).isEmpty();
        for (String local : LOCAL_PLACEHOLDERS) {
            assertThat(text).as(local).contains("<" + local + ">");
        }
    }

    /**
     * 作業する人の権限（3.1）は、手順書が使う RDS・AWS Backup・ECR・IAM・CloudFormation・CloudWatch Logs・ECS の命令を全て含む。暗号化した
     * snapshot と secret の鍵への権限も書く。
     */
    @Test
    void 権限の一覧は手順書が使うRDSとAWS_Backupの命令を含む() throws IOException {
        String text = text();
        String prepare = section(text, "### 3.1");
        Set<String> granted = Pattern.compile("`([a-z0-9-]+):([A-Za-z]+)`").matcher(prepare).results()
                .map(each -> each.group(1) + ":" + each.group(2).toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        // 命令の名前と権限の名前が違う物（待ちの命令は、状態を読む命令を繰り返す。log の tail は、log の event を読む）
        Map<String, String> renamed = Map.of("ecs:wait tasks-stopped", "ecs:describetasks", "logs:tail", "logs:filterlogevents");
        Set<String> used = new TreeSet<>();
        Matcher command = Pattern.compile("\\baws (rds|backup|ecr|iam|cloudformation|logs|ecs) ([a-z-]+)(?: (tasks-stopped))?").matcher(text);
        while (command.find()) {
            String written = command.group(1) + ":" + command.group(2) + (command.group(3) != null ? " " + command.group(3) : "");
            used.add(renamed.getOrDefault(written, command.group(1) + ":" + command.group(2).replace("-", "")));
        }
        assertThat(used).contains("rds:restoredbinstancefromdbsnapshot", "rds:createdbsnapshot", "backup:startbackupjob", "ecr:describeimages",
                "cloudformation:describestackresource", "cloudformation:gettemplate", "cloudformation:describestacks", "ecs:runtask", "ecs:describetasks",
                "logs:filterlogevents");
        assertThat(used).noneMatch(each -> each.startsWith("ecs:wait") || each.equals("logs:tail"));
        assertThat(used.stream().filter(each -> !granted.contains(each)).toList()).isEmpty();
        assertThat(prepare).contains("`kms:CreateGrant`", "`alias/<10-data の名前>-data`", "`<JournalKeyArn>`", "`<SecretsKeyArn>`", "`iam:PassRole`",
                "10-data の resource の `BackupRole`", "`cloudformation:GetTemplate`", "`cloudformation:GetStackPolicy`", "`cloudformation:DetectStackResourceDrift`",
                "戻す手順書の 3.1 の「file を補う時（7 章）」の権限", "B59");
        // backup の role は、CloudFormation が付けた名前を stack から読む（名前の頭で探さない。長い stack 名では名前が切られる）
        assertThat(text).doesNotContain("list-roles", "starts_with(RoleName");
        assertThat(section(text, "### 6.4")).contains("--logical-resource-id BackupRole", "--query StackResourceDetail.PhysicalResourceId",
                "\"arn:aws:iam::<AWS の account ID>:role/$ROLE\"");
        assertThat(asMap(CfnTemplate.load("10-data").properties("BackupRole"))).doesNotContainKey("Path");
        assertThat(Files.readString(RESTORE, StandardCharsets.UTF_8)).contains("  - file を補う時（7 章）: `backup:StartRestoreJob`");
        // 10-data の backup の role と、DB の鍵の名前は template のとおり
        String data = CfnTemplate.load("10-data").text();
        assertThat(data).contains("AliasName: !Sub alias/${AWS::StackName}-data");
        assertThat(CfnTemplate.load("10-data").ofType("AWS::IAM::Role")).contains("BackupRole");
        assertThat(asMap(CfnTemplate.load("10-data").properties("BackupRole"))).doesNotContainKey("RoleName");
        assertThat(Files.readString(README, StandardCharsets.UTF_8)).contains("版上げの手順書（7.4）の 3.1");
    }

    /** 演習は本番を止めず、本番の app・DB・file を変えない。作った物は片付ける。 */
    @Test
    void 演習は本番を変えず作った物を片付ける() throws IOException {
        String drill = section(text(), "### 16.1");
        assertThat(drill).contains("`<10-data の名前>-drill-<日付>`", "`--deletion-protection` を `--no-deletion-protection` に替える",
                "--skip-final-snapshot --delete-automated-backups", "aws rds delete-db-snapshot --db-snapshot-identifier <10-data の名前>-drill-<日付>",
                "app を起動しません");
        assertThat(drill).doesNotContain("--new-db-instance-identifier", "DesiredCount", "DbRestoreMark", "SchedulerEnabled", "\"command\"");
        assertThat(section(text(), "## 16.")).contains("| 演習 | 場所 | 確かめること | 業務への影響 |", "B51〜B60");
        assertThat(section(text(), "### 16.2")).contains("**旧い版**", "B51〜B60");
        assertThat(text()).contains("### 16.3 費用の注意", "### 16.4 片付けの確認", "### 16.5 結果の記録の書式");
        assertThat(section(text(), "### 16.5")).contains("付録B の確かめた点と結果（B51〜B60）", "作業の時間枠の判断（15.2）");
        // 時間枠は、演習で測った値だけで決める
        assertThat(section(text(), "### 15.2")).contains("**演習で測った値だけで決めます**");
        assertThat(section(text(), "### 15.1")).contains("| # | 段 | 演習 1 の所要（本番の account） | 演習 2 の所要（検証用の account） |");
    }

    /** 版上げの手順書は納品物に入り、README と戻す手順書から導かれる。README・DB の手順書・戻す手順書・納品の一式の手順書の参照先と、付録B の番号がある。 */
    @Test
    void 版上げの手順書は納品物に入り参照先がある() throws IOException {
        String text = text();
        String readme = Files.readString(README, StandardCharsets.UTF_8);
        String restore = Files.readString(RESTORE, StandardCharsets.UTF_8);
        String migrator = Files.readString(MIGRATOR_README, StandardCharsets.UTF_8);
        String delivery = Files.readString(DELIVERY_README, StandardCharsets.UTF_8);
        assertThat(text.substring(0, text.indexOf("## 目次"))).contains("`infra/aws/README.md`。以下「README」）", "（以下「DB の手順書」）", "（以下「納品の一式の手順書」）",
                "同じ場所の `restore.md`（以下「戻す手順書」）", "**本番で初めて行わないでください。**");
        assertThat(readme).contains("**同じ場所の `upgrade.md`（以下「版上げの手順書」）に従います。**");
        assertThat(restore).contains("同じ場所の `upgrade.md`（以下「版上げの手順書」）");
        assertThat(Files.readString(Path.of("scripts", "release", "assemble_delivery.py"), StandardCharsets.UTF_8))
                .contains("(\"infra/aws/upgrade.md\", \"cloudformation/upgrade.md\", \"document\"),");
        String inspect = Files.readString(Path.of("scripts", "release", "inspect_delivery.py"), StandardCharsets.UTF_8);
        assertThat(inspect.substring(inspect.indexOf("REQUIRED_CLOUDFORMATION = ("))).contains("\"cloudformation/upgrade.md\"");
        // 納品物の中では、README と DB の手順書の path が書き換わる。他の repo の path・開発の語・個人の directory を残さない
        String delivered = text.replace("infra/aws/README.md", "cloudformation/README.md").replace("ops/migrator/README.md", "migrator/README.md");
        assertThat(Pattern.compile("(?<![\\w/.-])(?:infra|ops|scripts|src|docs|tools|sql|\\.kiro|\\.github)/[\\w.-]").matcher(delivered).find()).isFalse();
        assertThat(Pattern.compile("deploy-runbook|\\bENT-[A-Z]+-[A-Z0-9]|\\bNF[0-9]{2}\\b|\\bDG-[0-9]|\\bSRE-[0-9]|\\bDBA-[0-9]|\\.kiro\\b|\\brecheck\\b")
                .matcher(text).find()).isFalse();
        assertThat(Pattern.compile("/home/[A-Za-z0-9._-]+/|/Users/[A-Za-z0-9._-]+/", Pattern.CASE_INSENSITIVE).matcher(text).find()).isFalse();
        // 参照先の章が、それぞれの手順書にある
        assertReferences(text, "README の ", readme, 4);
        assertReferences(text, "DB の手順書の ", migrator, 4);
        assertReferences(text, "戻す手順書の ", restore, 4);
        assertReferences(text, "納品の一式の手順書の ", delivery, 1);
        // 版上げの手順書の中の章の参照（「N 章」「N.M の」）が、手順書にある
        Set<String> own = headings(text);
        Matcher chapter = Pattern.compile("(?<![の0-9.A-Z])([0-9]{1,2}) 章|(?<![の0-9.])([0-9]{1,2}\\.[0-9]{1,2}) の")
                .matcher(text.replaceAll("README の[^）。、]*|DB の手順書の[^）。、]*|戻す手順書の[^）。、]*|納品の一式の手順書の[^）。、]*", ""));
        while (chapter.find()) {
            String number = chapter.group(1) != null ? chapter.group(1) : chapter.group(2);
            assertThat(own).as(number).contains(number);
        }
        // README と戻す手順書からの参照先が、版上げの手順書にある
        for (String from : List.of(readme, restore)) {
            List<String> cited = Pattern.compile("版上げの手順書(?:（7\\.4）)?の ([0-9]+(?:\\.[0-9]+)?)").matcher(from).results().map(each -> each.group(1)).toList();
            assertThat(cited).isNotEmpty();
            assertThat(own).containsAll(cited);
        }
        assertThat(section(restore, "### 2.1")).contains("版上げの手順書の 11 章に従う", "版上げの手順書の 14.3");
        assertThat(section(restore, "## 14.")).contains("版上げの手順書の 13 章", "**業務の DB と一緒に戻しません。**");
        // README の、保全の記録の DB は一緒に戻さないという 2 か所も、版上げを取りやめる時の例外（13 章）へ導く
        assertThat(flat(section(readme, "### 7.6"))).contains("この DB は、業務の DB と一緒に戻しません（9 章）。版上げを取りやめて前の版へ戻す時だけは、版上げの手順書の 13 章で、戻すかを決めます。");
        assertThat(flat(section(readme, "## 9."))).contains("製品の提供元の指示がある時だけです（版上げを取りやめて前の版へ戻す時は、版上げの手順書の 13 章）。");
        // 付録B の番号が README にある。B51〜B60 は版上げの手順書の物
        Set<String> rows = Pattern.compile("(?m)^\\| (B[0-9]+) \\|").matcher(readme).results().map(each -> each.group(1)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> cited = Pattern.compile("\\bB([0-9]+)\\b").matcher(text).results().map(each -> "B" + each.group(1)).collect(Collectors.toCollection(TreeSet::new));
        assertThat(rows).containsAll(cited);
        for (int number = 51; number <= 60; number++) {
            assertThat(rows).contains("B" + number);
            assertThat(cited).contains("B" + number);
        }
        assertThat(section(readme, "## 12.")).contains("版上げの手順書の 16.2（演習 2。", "B51〜B60");
    }

    private static void assertSameAsTemplate(Map<String, String> flags, Map<String, Object> db) {
        assertThat(flags).containsEntry("--port", String.valueOf(db.get("Port")))
                .containsEntry("--storage-type", String.valueOf(db.get("StorageType")))
                .containsEntry("--ca-certificate-identifier", String.valueOf(db.get("CACertificateIdentifier")))
                .containsEntry("--enable-cloudwatch-logs-exports", String.join(" ", ((List<?>) db.get("EnableCloudwatchLogsExports")).stream().map(String::valueOf).toList()));
        assertThat(flags.containsKey("--multi-az")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("MultiAZ"))));
        assertThat(flags.containsKey("--no-publicly-accessible")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("PubliclyAccessible"))));
        assertThat(flags.containsKey("--deletion-protection")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("DeletionProtection"))));
        assertThat(flags.containsKey("--copy-tags-to-snapshot")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("CopyTagsToSnapshot"))));
        assertThat(flags.containsKey("--no-auto-minor-version-upgrade")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("AutoMinorVersionUpgrade"))));
        assertThat(flags.keySet()).isEqualTo(SNAPSHOT_RESTORE_FLAGS).doesNotContainAnyElementsOf(MODIFY_ONLY_FLAGS);
        // 鍵は snapshot と同じ物が使われる（snapshot から作る命令は、鍵を指定できない）
        assertThat(db).containsKey("KmsKeyId").containsEntry("StorageEncrypted", true).containsKey("MaxAllocatedStorage");
    }

    private static void assertModifyAsTemplate(Map<String, String> modify, Map<String, Object> db) {
        assertThat(modify).containsEntry("--backup-retention-period", String.valueOf(db.get("BackupRetentionPeriod")))
                .containsEntry("--preferred-backup-window", String.valueOf(db.get("PreferredBackupWindow")))
                .containsEntry("--preferred-maintenance-window", String.valueOf(db.get("PreferredMaintenanceWindow")))
                .containsKey("--apply-immediately");
        assertThat(modify.keySet()).containsAll(MODIFY_ONLY_FLAGS);
        assertThat(modify.containsKey("--no-enable-performance-insights")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("EnablePerformanceInsights"))));
    }

    /** 出力の値（手順書が控える値）が、DB の指定と同じ物を指す。 */
    private static void assertOutputsPointToDb(CfnStack stack, Map<String, Object> db, String keyOutput) {
        Map<String, Object> outputs = stack.outputs();
        assertThat(asMap(outputs.get("DbParameterGroupName")).get("Value")).isEqualTo(db.get("DBParameterGroupName"));
        assertThat(asMap(outputs.get("DbSubnetGroupName")).get("Value")).isEqualTo(db.get("DBSubnetGroupName"));
        assertThat(List.of(asMap(outputs.get("DbSecurityGroupId")).get("Value"))).isEqualTo(db.get("VPCSecurityGroups"));
        assertThat(asMap(outputs.get(keyOutput)).get("Value")).isEqualTo(asMap(db.get("MasterUserSecret")).get("KmsKeyId"));
        assertThat(db).containsEntry("ManageMasterUserPassword", true);
    }

    private static void assertReferences(String text, String prefix, String target, int minimum) {
        Set<String> headings = headings(target);
        Matcher reference = Pattern.compile(Pattern.quote(prefix) + "([0-9]+(?:\\.[0-9]+)?)").matcher(text);
        int count = 0;
        while (reference.find()) {
            assertThat(headings).as(prefix + reference.group(1)).contains(reference.group(1));
            count++;
        }
        assertThat(count).as(prefix).isGreaterThanOrEqualTo(minimum);
    }

    private static Set<String> headings(String text) {
        return Pattern.compile("(?m)^#{2,3} ([0-9]+(?:\\.[0-9]+)?)[. ]").matcher(text).results().map(each -> each.group(1)).collect(Collectors.toSet());
    }

    /** `--name value` と `--flag` の組（値の無い指定は空の文字）。 */
    private static Map<String, String> flags(String block) {
        Map<String, String> flags = new LinkedHashMap<>();
        List<String> words = new ArrayList<>();
        Matcher word = Pattern.compile("<[^>]*>[^\\s\\\\]*|[^\\s\\\\]+").matcher(block);
        while (word.find()) {
            words.add(word.group());
        }
        for (int i = 0; i < words.size(); i++) {
            String each = words.get(i);
            if (!each.startsWith("--")) {
                continue;
            }
            List<String> values = new ArrayList<>();
            while (i + 1 < words.size() && !words.get(i + 1).startsWith("--")) {
                values.add(words.get(++i));
            }
            assertThat(flags.put(each, String.join(" ", values))).as(each).isNull();
        }
        return flags;
    }

    private static String codeBlockContaining(String text, String marker) {
        Matcher block = Pattern.compile("(?s)```(?:bash|json|text)?\\n(.*?)```").matcher(text);
        List<String> found = new ArrayList<>();
        while (block.find()) {
            if (block.group(1).contains(marker)) {
                found.add(block.group(1));
            }
        }
        assertThat(found).as(marker).hasSize(1);
        return found.get(0);
    }

    /** 見出し（## と ###）ごとの本文。 */
    private static Map<String, String> sections(String text) {
        Map<String, String> sections = new LinkedHashMap<>();
        Matcher heading = Pattern.compile("(?m)^#{2,3} .+$").matcher(text);
        List<int[]> starts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (heading.find()) {
            starts.add(new int[] {heading.start(), heading.end()});
            names.add(heading.group());
        }
        for (int i = 0; i < starts.size(); i++) {
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : text.length();
            sections.put(names.get(i), text.substring(starts.get(i)[1], end));
        }
        return sections;
    }

    /** 見出しが {@code prefix} で始まる節（## なら次の ## まで、### なら次の見出しまで）。 */
    private static String section(String text, String prefix) {
        Matcher start = Pattern.compile("(?m)^" + Pattern.quote(prefix) + "[ .]").matcher(text);
        assertThat(start.find()).as(prefix).isTrue();
        Matcher end = Pattern.compile(prefix.startsWith("### ") ? "(?m)^#{2,3} " : "(?m)^## ").matcher(text);
        return text.substring(start.start(), end.find(start.end()) ? end.start() : text.length());
    }

    private static String mainSources() throws IOException {
        StringBuilder sources = new StringBuilder();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                sources.append(Files.readString(file, StandardCharsets.UTF_8)).append('\n');
            }
        }
        return sources.toString();
    }

    private static String text() throws IOException {
        return Files.readString(RUNBOOK, StandardCharsets.UTF_8);
    }

    /** 折り返しを除いた文（日本語の文は、行の途中で折り返しても空白を入れない）。 */
    private static String flat(String text) {
        return text.replaceAll("\\n[ \\t]*", "");
    }
}
