package com.ses.migrator;

import com.ses.ops.cloudformation.CfnFixtures;
import com.ses.ops.cloudformation.CfnStack;
import com.ses.ops.cloudformation.CfnTemplate;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企業の IT が読む、DB と file を戻す手順書（{@code infra/aws/restore.md}）が、template・移行用の image・app の log・README と食い違わないこと。
 * 戻す作業は年に何度も行わないので、手順書の命令の誤りは、本番で戻す時に初めて見つかる。ここで template と code に照らしておく。
 */
class CloudFormationRestoreRunbookTest {

    private static final Path RUNBOOK = Path.of("infra", "aws", "restore.md");
    private static final Path README = Path.of("infra", "aws", "README.md");
    private static final Path MIGRATOR_README = Path.of("ops", "migrator", "README.md");

    /** 手順書に書く、template の外の名前（RDS が返す項目・AWS の管理する policy）。 */
    private static final Set<String> AWS_NAMES = Set.of("MasterUserSecret", "LatestRestorableTime", "DbiResourceId", "KmsKeyId",
            "AmazonSSMManagedInstanceCore");

    /** 命令の始めの語と、その命令を実行する task（手順書の同じ節に書く名前）。 */
    private static final Map<String, String> RUNNERS = Map.of("verify", "移行用の task", "db", "DB の管理者の task", "uploads", "点検の task");

    /**
     * 手順書の移行用の image の命令を、本物の引数の検査に通す。命令ごとに、それを実行する task を同じ節に書く（DB の管理者の task だけが
     * DB の管理者の secret を読み、点検の task だけが file を読める）。
     */
    @Test
    void 手順書の命令を移行用のimageが受け付け実行するtaskを同じ節に書く() throws Exception {
        String text = text();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map.Entry<String, String> section : sections(text).entrySet()) {
            Matcher written = Pattern.compile("\"command\":\\[([^\\]]+)]").matcher(section.getValue());
            while (written.find()) {
                String[] words = Pattern.compile("\"([^\"]+)\"").matcher(written.group(1)).results().map(word -> word.group(1)
                        .replace("<VPC の CIDR>", "10.80.0.0/16").replaceAll("<[^>]+>", "db.example.com")).toArray(String[]::new);
                MigratorArguments arguments = MigratorArguments.parse(words);
                MigratorCommand command = MigratorApplication.commands().stream().filter(each -> each.name().equals(arguments.command()))
                        .findFirst().orElseThrow();
                arguments.allowOnly(command.options());
                if (command.options().contains(MigrationMode.OPTION)) {
                    assertThat(MigrationMode.of(arguments)).as(section.getKey()).isEqualTo(MigrationMode.UPGRADE);
                }
                assertThat(arguments.required(JdbcTarget.EXPECT_HOST)).isEqualTo("db.example.com");
                assertThat(arguments.required(JdbcTarget.EXPECT_SCHEMA)).isEqualTo("ses_manager_db");
                String first = command.name().split(" ")[0];
                assertThat(section.getValue()).as("%s の %s", section.getKey(), command.name()).contains(RUNNERS.get(first));
                counts.merge(command.name(), 1, Integer::sum);
            }
        }
        // 戻す前と後の verify（本番と演習）、DB の利用者の確認と password の直し、file の照合（本番と演習）
        assertThat(counts).isEqualTo(Map.of("verify", 3, "db accounts check", 1, "db accounts create", 2, "uploads verify", 2));
        // 本番の照合は、無い file を補うために保存名を出す。password の直しは、今の値に替えてから他の password を捨てる
        assertThat(section(text, "### 6.4")).contains("\"--names=show\"");
        assertThat(section(text, "### 6.5")).containsSubsequence("\"--rotate-password=app\"", "\"--discard-old-password=app\"")
                .contains("`DatabaseAdminRotate` は `none` のまま");
        // 演習の時だけ、接続先を演習の DB に替える。本番の作業では command だけを替える
        assertThat(section(text, "### 5.1")).contains("`environment` は上書きしません");
        assertThat(section(text, "### 16.1")).contains("\"environment\":[{\"name\":\"FLYWAY_URL\"", "**演習の時だけ、接続先（`FLYWAY_URL`）を上書きします**");
        assertThat(text.replace(section(text, "### 16.1"), "")).doesNotContain("FLYWAY_URL");
    }

    /** 演習で接続先を替える設定と、log を読む場所は、移行用・点検の task definition の物と同じ。 */
    @Test
    void 演習で替える接続先とlogの場所はtask_definitionと同じ() throws IOException {
        CfnStack app = CfnFixtures.app(CfnFixtures.with(CfnFixtures.with(CfnFixtures.steady(), CfnFixtures.OPERATIONS_TASK), CfnFixtures.ADMIN_TASK));
        String text = text();
        for (String runner : List.of("MigratorTaskDefinition", "MigratorAdminTaskDefinition", "MigratorOpsTaskDefinition")) {
            List<?> containers = (List<?>) app.properties(runner).get("ContainerDefinitions");
            assertThat(containers).as(runner).hasSize(1);
            Map<String, Object> container = asMap(containers.get(0));
            assertThat(container.get("Name")).isEqualTo("ses-migrator");
            assertThat(String.valueOf(asMap(asMap(container.get("LogConfiguration")).get("Options")).get("awslogs-stream-prefix"))).isEqualTo("migrator");
            assertThat(((List<?>) container.get("Environment")).stream().map(entry -> String.valueOf(asMap(entry).get("Name"))))
                    .as(runner).contains("FLYWAY_URL");
        }
        assertThat(text).contains("\"name\":\"ses-migrator\"", "\"migrator/ses-migrator/${TASK##*/}\"", "containerDefinitions[0].environment[?name=='FLYWAY_URL']");
        // 証拠の行の印と、照合の結果の項目
        assertThat(text).contains("'" + MigratorEvidence.PREFIX.trim() + "'", "'" + MigratorEvidence.CHECK_PREFIX.trim() + "'",
                "sed 's/^.*" + MigratorEvidence.PREFIX + "//'", "sed 's/^.*" + MigratorEvidence.CHECK_PREFIX + "//'");
    }

    /** 無い file の一覧を、照合の証拠の行から取り出せる（見出しの語・件数の上限・区切り）。 */
    @Test
    void 補うfileの一覧は照合の証拠の行の形に合う() throws IOException {
        String supplement = section(text(), "### 7.3");
        String missing = UploadsVerification.Problem.MISSING.label();
        assertThat(supplement).contains("grep -F '" + missing + "（保存名'", "jq -r '.observed' | tr ' ' '\\n'");
        assertThat(section(text(), "## 7.") + section(text(), "### 7.3")).contains("一覧は " + UploadsVerification.MAX_LISTED + " 件まで");
        // 照合の結果の項目の名前（補うのは missing だけ。参照の無い file は消さない）
        String check = section(text(), "### 6.4");
        for (UploadsVerification.Problem problem : UploadsVerification.Problem.values()) {
            assertThat(check).contains("`" + problem.name().toLowerCase(Locale.ROOT) + "`");
        }
        assertThat(Arrays.stream(UploadsVerification.Extra.values()).map(extra -> extra.name().toLowerCase(Locale.ROOT))).contains("old", "recent");
        assertThat(check).contains("`old`・`recent`（参照の無い file）", "**消しません**");
        // 上書きせずに、DB が参照する名前の file だけを写す。写しに 2 つ以上ある名前は写さない
        assertThat(supplement).contains("cp -n --preserve=mode,timestamps", "umask 027", "grep -c .)\" != 1", "-o tls,ro", "accesspoint=<UploadsAccessPointId>")
                .doesNotContain("rsync", "cp -r", "rm ");
    }

    /** 戻す DB の指定は、10-data の DB と全て同じ（parameter group を忘れると、業務の日時が 9 時間ずれる）。 */
    @Test
    void 戻すDBの指定は10_dataのDBと同じ() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, Object> db = data.properties("Db");
        Map<String, Object> outputs = data.outputs();
        String restore = codeBlockContaining(text(), "aws rds restore-db-instance-to-point-in-time");
        Map<String, String> flags = flags(restore);
        assertThat(db.get("DBInstanceIdentifier")).isEqualTo(CfnFixtures.DATA + "-db");
        assertThat(flags).containsEntry("--source-db-instance-identifier", "<10-data の名前>-db")
                .containsEntry("--target-db-instance-identifier", "<10-data の名前>-db-r<印>")
                .containsEntry("--db-instance-class", "<DbInstanceClass の値>")
                .containsEntry("--max-allocated-storage", "<DbMaxAllocatedStorageGiB の値>")
                .containsEntry("--db-parameter-group-name", "<DbParameterGroupName>")
                .containsEntry("--db-subnet-group-name", "<DbSubnetGroupName>")
                .containsEntry("--vpc-security-group-ids", "<DbSecurityGroupId>")
                .containsEntry("--port", String.valueOf(db.get("Port")))
                .containsEntry("--storage-type", String.valueOf(db.get("StorageType")))
                .containsEntry("--ca-certificate-identifier", String.valueOf(db.get("CACertificateIdentifier")))
                .containsEntry("--enable-cloudwatch-logs-exports", String.join(" ", ((List<?>) db.get("EnableCloudwatchLogsExports")).stream().map(String::valueOf).toList()));
        // 出力の値が、DB の指定と同じ物を指す
        assertThat(asMap(outputs.get("DbParameterGroupName")).get("Value")).isEqualTo(db.get("DBParameterGroupName"));
        assertThat(asMap(outputs.get("DbSubnetGroupName")).get("Value")).isEqualTo(db.get("DBSubnetGroupName"));
        assertThat(List.of(asMap(outputs.get("DbSecurityGroupId")).get("Value"))).isEqualTo(db.get("VPCSecurityGroups"));
        assertThat(asMap(outputs.get("SecretsKeyArn")).get("Value")).isEqualTo(asMap(db.get("MasterUserSecret")).get("KmsKeyId"));
        // 真偽の指定
        assertThat(flags.containsKey("--multi-az")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("MultiAZ"))));
        assertThat(flags.containsKey("--no-publicly-accessible")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("PubliclyAccessible"))));
        assertThat(flags.containsKey("--deletion-protection")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("DeletionProtection"))));
        assertThat(flags.containsKey("--copy-tags-to-snapshot")).isEqualTo(Boolean.parseBoolean(String.valueOf(db.get("CopyTagsToSnapshot"))));
        assertThat(flags.containsKey("--no-auto-minor-version-upgrade")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("AutoMinorVersionUpgrade"))));
        assertThat(flags).containsOnlyKeys("--source-db-instance-identifier", "--target-db-instance-identifier", "--restore-time", "--db-instance-class",
                "--db-subnet-group-name", "--vpc-security-group-ids", "--db-parameter-group-name", "--multi-az", "--no-publicly-accessible", "--port",
                "--storage-type", "--max-allocated-storage", "--ca-certificate-identifier", "--copy-tags-to-snapshot", "--deletion-protection",
                "--enable-cloudwatch-logs-exports", "--no-auto-minor-version-upgrade");
        // 戻す命令で指定できない物は、名前を入れ替える前に変更で合わせる
        Map<String, String> modify = flags(codeBlockContaining(section(text(), "### 5.3"), "--backup-retention-period"));
        assertThat(modify).containsEntry("--db-instance-identifier", "<10-data の名前>-db-r<印>")
                .containsEntry("--backup-retention-period", String.valueOf(db.get("BackupRetentionPeriod")))
                .containsEntry("--preferred-backup-window", String.valueOf(db.get("PreferredBackupWindow")))
                .containsEntry("--preferred-maintenance-window", String.valueOf(db.get("PreferredMaintenanceWindow")))
                .containsKey("--apply-immediately");
        assertThat(modify.containsKey("--no-enable-performance-insights")).isEqualTo(!Boolean.parseBoolean(String.valueOf(db.get("EnablePerformanceInsights"))));
        Map<String, String> secret = flags(codeBlockContaining(section(text(), "### 5.3"), "--manage-master-user-password"));
        assertThat(secret).containsEntry("--master-user-secret-kms-key-id", "<SecretsKeyArn>");
        assertThat(db).containsEntry("ManageMasterUserPassword", true);
        // 表で確かめる値も同じ
        assertThat(section(text(), "### 5.3")).contains("`" + db.get("CACertificateIdentifier") + "`", "`<DbParameterGroupName>`・`in-sync`", "`DbMultiAz` の値");
        // 10-data の template が知らない値（戻した DB を表す parameter）は無い。名前を入れ替えた DB を、そのまま Db として管理する
        assertThat(CfnTemplate.load("10-data").text()).doesNotContain("SourceDBInstanceIdentifier", "RestoreTime", "UseLatestRestorableTime");
    }

    /** 名前の入替えは、元の DB を先に退かしてから戻した DB を元の名前にする。名前は RDS の上限（63 文字）に収まり、印は parameter の形に合う。 */
    @Test
    void 名前の入替えはtemplateのDBの名前と印の形に合う() throws IOException {
        String swap = section(text(), "### 5.4");
        assertThat(swap).containsSubsequence(
                "--db-instance-identifier <10-data の名前>-db --new-db-instance-identifier <10-data の名前>-db-old-<印>",
                "= available ]; do sleep 30; done",
                "--db-instance-identifier <10-data の名前>-db-r<印> --new-db-instance-identifier <10-data の名前>-db --apply-immediately",
                "= available ]; do sleep 30; done");
        assertThat(swap).doesNotContain("wait db-instance-available");
        String back = section(text(), "## 13.");
        assertThat(back).containsSubsequence("--new-db-instance-identifier <10-data の名前>-db-ng-<印>",
                "--db-instance-identifier <10-data の名前>-db-old-<印> --new-db-instance-identifier <10-data の名前>-db", "`DbRestoreMark` を `<印>-back`");
        // 10-data の名前は 40 文字まで（README の 3 章）。最も長い名前でも RDS の 63 文字に収まる
        assertThat(Files.readString(README, StandardCharsets.UTF_8)).contains("40 文字まで");
        for (String suffix : List.of("-db-old-20261208z", "-db-ng-20261208z", "-db-r20261208z", "-drill-20261208")) {
            assertThat(40 + suffix.length()).as(suffix).isLessThanOrEqualTo(63);
        }
        // 印の例と、切り戻しの印が parameter の形に合う。書いた印で DB にタグが付き、DB は置換されない（property は Tags だけ増える）
        assertThat(text()).contains("`20261208`", "`20261208b`");
        for (String mark : List.of("20261208", "20261208b", "20261208-back", "20261208b-back")) {
            CfnStack marked = CfnFixtures.data(Map.of("DbRestoreMark", mark));
            assertThat(marked.parameterProblems()).as(mark).isEmpty();
            assertThat(marked.properties("Db").get("Tags")).isEqualTo(List.of(Map.of("Key", "ses-db-restore-mark", "Value", mark)));
        }
        Map<String, Object> plain = new LinkedHashMap<>(CfnFixtures.data(Map.of()).properties("Db"));
        Map<String, Object> marked = new LinkedHashMap<>(CfnFixtures.data(Map.of("DbRestoreMark", "20261208")).properties("Db"));
        marked.remove("Tags");
        assertThat(marked).isEqualTo(plain);
        // 更新の前提: DB の管理者の secret の出力は、DB の管理者の task を作る間だけ 30-app に読まれる
        CfnStack app = CfnFixtures.app(CfnFixtures.steady());
        CfnStack admin = CfnFixtures.app(CfnFixtures.with(CfnFixtures.steady(), CfnFixtures.ADMIN_TASK));
        List<String> readers = app.template().resources().entrySet().stream()
                .filter(entry -> String.valueOf(entry.getValue()).contains("{DataStackName}-DbMasterSecretArn")).map(Map.Entry::getKey).toList();
        assertThat(readers).isNotEmpty().allSatisfy(id -> {
            assertThat(app.created(id)).as(id).isFalse();
            assertThat(admin.created(id)).as(id).isTrue();
        });
        assertThat(section(text(), "### 5.6")).contains("`EnableDatabaseAdminTask` が `false`", "`DbRestoreMark` を `<印>`", "`DbAllocatedStorageGiB`",
                "`EnableOperationsTask` を `true`", "`DbMasterSecretArn`");
    }

    /** 手順書の parameter・出力・resource の名前は、template にある物だけ。 */
    @Test
    void 手順書の名前はtemplateのparameterと出力とresourceにある() throws IOException {
        Set<String> known = new TreeSet<>(AWS_NAMES);
        for (String name : List.of("10-data", "30-app")) {
            CfnTemplate template = CfnTemplate.load(name);
            known.addAll(template.section("Parameters").keySet());
            known.addAll(template.section("Outputs").keySet());
            known.addAll(template.resources().keySet());
        }
        Set<String> written = new TreeSet<>();
        Matcher name = Pattern.compile("`<?([A-Z][a-z]+[A-Za-z0-9]*)>?`|<([A-Z][a-z]+[A-Za-z0-9]*)>").matcher(text());
        while (name.find()) {
            written.add(name.group(1) != null ? name.group(1) : name.group(2));
        }
        assertThat(written).isNotEmpty();
        assertThat(new TreeSet<>(written.stream().filter(each -> !known.contains(each)).toList())).isEmpty();
        // 使う時だけの parameter は、使う間だけ書いて、終わったら空に戻す
        String supplement = section(text(), "## 7.");
        assertThat(supplement).containsSubsequence("`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` に", "更新します",
                "`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` を空に戻して更新します");
        assertThat(section(text(), "### 16.4")).contains("`FileRestoreRoleArn`・`FileRestoreSecurityGroupId` が空", "`EnableOperationsTask` が `false`",
                "`EnableDatabaseAdminTask`・`EnableOperationsTask` が `false`");
    }

    /** 確かめる log の語は、app が実際に出す物と同じ（語が違えば、やり直す操作を見落とす）。 */
    @Test
    void 確かめるlogの語はappが実際に出す物() throws IOException {
        String sources = mainSources();
        String text = text();
        List<String> markers = List.of("API操作監査", "FEATURE_ENABLEMENT_EVENT", "errorCode=FEATURE_ENABLEMENT_MASTER_CLOSED", "errorCode=FEATURE_AUTO_CLOSE_PENDING",
                "[schema guard]", "[privacy-journal] Journal の起動時検査に適合しました（hold の効力・開放の条件とも）",
                "[privacy-hold] 判断を保留します（gateはUNAVAILABLEのまま）", "[privacy-hold] reconcilerの実行に失敗しました",
                "[privacy-hold] 保全holdの対象であるか判定できないため処分を拒否します");
        for (String marker : markers) {
            assertThat(text).as(marker).contains(marker);
            String code = marker.replaceFirst("^errorCode=", "");
            assertThat(sources.contains(code)).as(marker).isTrue();
        }
        // 操作の log の形（操作した人・方法・対象・結果）。照合の式は、この順と区切りを前提にする
        assertThat(sources.contains("API操作監査: user={} method={} uri={} status={} ")).isTrue();
        assertThat(text).contains("@message like /status=2\\d\\d /", "@message like /method=DELETE uri=\\S+ status=2\\d\\d /",
                "@message like /uri=\\/api\\/privacy\\/\\S+ status=2\\d\\d /", "`method=POST uri=/api/privacy/holds `");
        // 機能の開閉の log の項目と値
        assertThat(inOrder(sources, "FEATURE_ENABLEMENT_EVENT tenant={} subjectType={} subjectKey={} subjectId={} eventType={} from={} to={} ",
                "reason={} generation={}", "subjectType, subjectKey, subjectId, eventType, fromState, toState, reasonCode,")).isTrue();
        for (String value : List.of("\"FEATURE\"", "\"SUBGATE\"", "\"SETTING\"", "\"OPENED\"", "\"CLOSED\"", "\"AUTO_CLOSED\"", "\"CHANGED\"")) {
            assertThat(sources.contains(value)).as(value).isTrue();
            assertThat(text).as(value).contains("`" + value.replace("\"", "") + "`");
        }
        // 戻す時に入れ直す設定の名前（画面の名前と、log の key の最後の部分）
        Matcher setting = Pattern.compile("(?m)^   \\| `([a-z-]+)` \\| ([^|]+) \\|$").matcher(section(text, "### 10.1"));
        int settings = 0;
        while (setting.find()) {
            assertThat(sources.contains("." + setting.group(1) + "\"")).as(setting.group(1)).isTrue();
            settings++;
        }
        assertThat(settings).isEqualTo(5);
        // 操作の API の path
        for (String path : List.of("\"/api/privacy/holds\"", "\"/api/users\"")) {
            assertThat(sources.contains(path)).as(path).isTrue();
        }
    }

    /** 手順の順番（止める → 定期の処理を止める設定 → 戻す → 確かめる → 補う → 起動 → 業務の確かめ → やり直し → 定期の処理を戻す → 片付け）。 */
    @Test
    void 手順は止めてから戻し確かめてから定期の処理を戻す順() throws IOException {
        String text = text();
        // 目次と見出しが同じ
        List<String> toc = new ArrayList<>();
        Matcher item = Pattern.compile("(?m)^([0-9]+)\\. (.+)$").matcher(text.substring(text.indexOf("## 目次"), text.indexOf("## 1.")));
        while (item.find()) {
            toc.add(item.group(1) + ". " + item.group(2));
        }
        List<String> headings = Pattern.compile("(?m)^## ([0-9]+\\. .+)$").matcher(text).results().map(each -> each.group(1)).toList();
        assertThat(toc).isEqualTo(headings).hasSize(16);
        assertThat(text).containsSubsequence(
                "aws ecs update-service --cluster <ClusterName> --service <ServiceName> --desired-count 0",
                "`SchedulerEnabled` を `false`",
                "`FeatureEnablementAllowed` を `false`",
                "aws rds restore-db-instance-to-point-in-time",
                "--manage-master-user-password",
                "--new-db-instance-identifier <10-data の名前>-db-old-<印>",
                "`DbRestoreMark` を `<印>`",
                "\"command\":[\"verify\"",
                "\"command\":[\"db\",\"accounts\",\"check\"",
                "\"command\":[\"uploads\",\"verify\"",
                "## 7. 無くなった file を補う",
                "`DesiredCount` だけを `1` にして更新します",
                "## 9. 業務の確かめ",
                "`FeatureEnablementAllowed` を `true` に戻します",
                "オンデマンドバックアップを作成",
                "`SchedulerEnabled` と `ClientCidr`・`ClientCidr2`・`ClientCidr3` を、3.2 の表に",
                "## 12. 古い instance の片付け",
                "--final-db-snapshot-identifier");
        // 起動する前に、利用者を入れず、定期の処理と追加の機能を止める
        String stop = section(text, "## 4.");
        assertThat(stop).contains("`ClientCidr` を作業する端末の address（/32）", "`ClientCidr2`・`ClientCidr3` を空");
        // 全ての機能が閉じたことを確かめてから、総スイッチを戻す
        assertThat(section(text, "### 10.1")).containsSubsequence("全ての機能が閉じている", "**1 つでも開いたまま残っている間は、次へ進みません**",
                "`FeatureEnablementAllowed` を `true` に戻します", "1 つずつ開き直します");
        // 保全を始め直してから削除をやり直し、判定できずに拒まれた削除は、定期の処理を戻した後にやり直す
        assertThat(text).containsSubsequence("### 10.2", "始め直します", "### 10.3", "11 章の 4 の後にやり直します", "## 11.", "10.3 の 4 で残した削除をやり直します");
        // 古い instance はすぐ消さない。消す時は最後の snapshot を取り、自動 backup を残す
        assertThat(section(text, "## 12.")).contains("**7 日以上**", "--no-deletion-protection", "--no-delete-automated-backups")
                .doesNotContain("--skip-final-snapshot", "--delete-automated-backups ");
        // 切り戻しは、利用者を入れる前だけ
        assertThat(section(text, "## 11.")).contains("**この章を終えると、切り戻し（13 章）はできなくなります**");
        assertThat(section(text, "## 13.")).contains("**11 章の前（利用者を入れる前）までだけ**");
    }

    /** 保全の記録の DB は戻さない。業務の DB の instance が替わった後の命令には、新しい server_uuid を使う。 */
    @Test
    void 保全の記録のDBは戻さず新しいserver_uuidを使う() throws IOException {
        String journal = section(text(), "## 14.");
        assertThat(journal).contains("**業務の DB と一緒に戻しません。**", "`--app-server-uuid` に 6.2 で書いた新しい値", "DB の手順書の 7.1");
        assertThat(JournalCommands.APP_SERVER_UUID).isEqualTo("app-server-uuid");
        assertThat(Files.readString(MIGRATOR_README, StandardCharsets.UTF_8)).contains("業務の DB を戻した後は、`verify` の新しい証拠の値を使います");
        assertThat(section(text(), "### 6.2")).contains("`server.serverUuid` が 5.1 の 2 の値と違う", "`server.timeZone` が `Asia/Tokyo`");
    }

    /** 演習は本番を止めず、本番の app・DB・file を変えない。作った物は片付ける。 */
    @Test
    void 演習は本番を変えず作った物を片付ける() throws IOException {
        String drill = section(text(), "### 16.1");
        assertThat(drill).contains("`--target-db-instance-identifier <10-data の名前>-drill-<日付>`", "`--no-deletion-protection`",
                "--skip-final-snapshot --delete-automated-backups", "app を起動しません");
        assertThat(drill).doesNotContain("--new-db-instance-identifier", "DesiredCount", "DbRestoreMark", "uploads init", "\"--names=show\"",
                "db\",\"accounts", "SchedulerEnabled");
        assertThat(drill).containsSubsequence("5.2 と同じ命令で", "`EnableOperationsTask` を `true`", "\"verify\"", "\"uploads\",\"verify\"",
                "delete-db-instance", "`EnableOperationsTask` を `false`");
        assertThat(text()).contains("### 16.3 費用の注意", "### 16.4 片付けの確認", "### 16.5 結果の記録の書式");
        assertThat(section(text(), "### 16.5")).contains("各段の所要時間", "RTO 4 時間の判断", "付録B の確かめた点と結果（B32〜B43）");
        // 所要時間は、演習で測った値だけで判断する
        assertThat(section(text(), "### 15.2")).contains("**4 時間に収まるかは、演習で測った値だけで判断します**");
    }

    /** 戻す手順書は納品物に入り、README から導かれる。README・DB の手順書の参照先と、付録B の番号がある。 */
    @Test
    void 戻す手順書は納品物に入りREADMEとDBの手順書の参照先がある() throws IOException {
        String text = text();
        String readme = Files.readString(README, StandardCharsets.UTF_8);
        String migrator = Files.readString(MIGRATOR_README, StandardCharsets.UTF_8);
        assertThat(readme).contains("`restore.md`（以下「戻す手順書」）");
        assertThat(Files.readString(Path.of("scripts", "release", "assemble_delivery.py"), StandardCharsets.UTF_8))
                .contains("(\"infra/aws/restore.md\", \"cloudformation/restore.md\", \"document\"),");
        // 納品物の中では、README と DB の手順書の path が書き換わる。他の repo の path と、開発の語を残さない
        String delivered = text.replace("infra/aws/README.md", "cloudformation/README.md").replace("ops/migrator/README.md", "migrator/README.md");
        assertThat(Pattern.compile("(?<![\\w/.-])(?:infra|ops|scripts|src|docs|tools|sql|\\.kiro|\\.github)/[\\w.-]").matcher(delivered).find()).isFalse();
        assertThat(Pattern.compile("deploy-runbook|\\bENT-[A-Z]+-[A-Z0-9]|\\bNF[0-9]{2}\\b|\\bDG-[0-9]|\\bSRE-[0-9]|\\bDBA-[0-9]|\\.kiro\\b|\\brecheck\\b")
                .matcher(text).find()).isFalse();
        // 参照先の章が、README と DB の手順書にある
        assertReferences(text, "README の ", readme);
        assertReferences(text, "DB の手順書の ", migrator);
        // 付録B の番号が README にある
        Set<String> rows = Pattern.compile("(?m)^\\| (B[0-9]+) \\|").matcher(readme).results().map(each -> each.group(1)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> cited = Pattern.compile("\\bB([0-9]+)\\b").matcher(text).results().map(each -> "B" + each.group(1)).collect(Collectors.toCollection(TreeSet::new));
        assertThat(rows).containsAll(cited);
        assertThat(cited).contains("B32", "B43");
        for (int number = 32; number <= 43; number++) {
            assertThat(rows).contains("B" + number);
        }
        // 戻す手順書の中の章の参照（「N 章」「N.M」）が、手順書にある
        Set<String> own = Pattern.compile("(?m)^#{2,3} ([0-9]+(?:\\.[0-9]+)?)[. ]").matcher(text).results().map(each -> each.group(1)).collect(Collectors.toSet());
        Matcher chapter = Pattern.compile("(?<![の0-9.A-Z])([0-9]{1,2}) 章|(?<![の0-9.])([0-9]{1,2}\\.[0-9]{1,2}) の").matcher(text.replaceAll("README の[^）。、]*|DB の手順書の[^）。、]*", ""));
        while (chapter.find()) {
            String number = chapter.group(1) != null ? chapter.group(1) : chapter.group(2);
            assertThat(own).as(number).contains(number);
        }
    }

    /** {@code pieces} が、この順に {@code text} にある（大きな文を失敗の表示に出さない）。 */
    private static boolean inOrder(String text, String... pieces) {
        int from = 0;
        for (String piece : pieces) {
            int found = text.indexOf(piece, from);
            if (found < 0) {
                return false;
            }
            from = found + piece.length();
        }
        return true;
    }

    private static void assertReferences(String text, String prefix, String target) {
        Set<String> headings = Pattern.compile("(?m)^#{2,3} ([0-9]+(?:\\.[0-9]+)?)[. ]").matcher(target).results().map(each -> each.group(1)).collect(Collectors.toSet());
        Matcher reference = Pattern.compile(Pattern.quote(prefix) + "([0-9]+(?:\\.[0-9]+)?)").matcher(text);
        int count = 0;
        while (reference.find()) {
            assertThat(headings).as(prefix + reference.group(1)).contains(reference.group(1));
            count++;
        }
        assertThat(count).as(prefix).isGreaterThan(3);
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
}
