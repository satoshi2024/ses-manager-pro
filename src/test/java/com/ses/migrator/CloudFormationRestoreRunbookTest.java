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

    /** 手順書に書く、template の外の名前（RDS が返す項目・AWS の管理する policy・AWS の命令が返す error と指定）。 */
    private static final Set<String> AWS_NAMES = Set.of("MasterUserSecret", "LatestRestorableTime", "DbiResourceId", "KmsKeyId",
            "AmazonSSMManagedInstanceCore", "PolicyNotFound", "DependencyViolation", "DisableLogTypes");

    /**
     * 3.2 の表に無くてよい差し込み（使う場所で、何を書くかを決めている物）。新しい差し込みを書く時は、3.2 の表に足すか、使う場所で決めてここに足す。
     */
    private static final Set<String> LOCAL_PLACEHOLDERS = Set.of("戻す時点（UTC。例 2026-12-08T01:15:00Z）", "名前", "値", "その行の名前", "上の ID",
            "上の一覧の名前", "上の一覧から選んだ ARN", "控えた ARN", "1 で見つけた directory", "演習の DB の host 名", "日付", "今より大きい値",
            "元の DbiResourceId", "指定", "契約の ID", "6.6 の 2 の一覧の契約の ID");

    /** 命令の始めの語と、その命令を実行する task（手順書の同じ節に書く名前）。 */
    private static final Map<String, String> RUNNERS = Map.of("verify", "移行用の task", "db", "DB の管理者の task", "uploads", "点検の task",
            "restore", "移行用の task");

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
        // 戻す前と後の verify（本番と演習）、DB の利用者の確認と password の直し、file の照合（本番と演習）、ID の続きと失われた登録（本番と演習）
        assertThat(counts).isEqualTo(Map.of("verify", 3, "db accounts check", 1, "db accounts create", 2, "uploads verify", 2,
                "restore advance-ids", 2, "restore lost-records", 2));
        // 本番では、名前を変えた古い instance と比べる。演習では、本番の DB を古い instance の代わりにする（どちらも読むだけ）
        assertThat(section(text, "### 6.6")).contains("\"--compare-host=<古い instance の host 名>\"", "<10-data の名前>-db-old-<印>");
        assertThat(section(text, "### 16.1")).contains("\"--compare-host=<DbHost>\"", "\"--expect-host=<演習の DB の host 名>\"");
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
        assertThat(section(text(), "### 5.3")).contains("`" + db.get("CACertificateIdentifier") + "`", "`<DbParameterGroupName>`・`in-sync`", "`DbMultiAz` の値",
                "`" + db.get("PreferredBackupWindow") + "`・`" + db.get("PreferredMaintenanceWindow") + "`", "`" + db.get("Port") + "`・`"
                        + db.get("AutoMinorVersionUpgrade") + "`・`" + db.get("CopyTagsToSnapshot") + "`", "`" + db.get("StorageType") + "`",
                "maxStorage:MaxAllocatedStorage", "minor:AutoMinorVersionUpgrade", "og:OptionGroupMemberships[0].OptionGroupName");
        assertThat(db).doesNotContainKey("OptionGroupName");
        // 10-data の template が知らない値（戻した DB を表す parameter）は無い。名前を入れ替えた DB を、そのまま Db として管理する
        assertThat(CfnTemplate.load("10-data").text()).doesNotContain("SourceDBInstanceIdentifier", "RestoreTime", "UseLatestRestorableTime");
    }

    /**
     * 戻した DB の設定は、10-data の更新では直らない（CloudFormation は template の値どうしを比べる）。名前を入れ替えて 10-data を更新した後、
     * drift の検出で template の全ての項目を比べ、差の出た項目ごとの合わせ方を書く。表の項目は、template の DB の項目と過不足なく同じ。
     */
    @Test
    void 戻したDBの設定はdriftの検出でtemplateの全ての項目と比べる() throws IOException {
        Set<String> properties = new TreeSet<>(asMap(asMap(CfnTemplate.load("10-data").resources().get("Db")).get("Properties")).keySet());
        assertThat(properties).contains("AutoMinorVersionUpgrade", "MaxAllocatedStorage", "Tags", "EngineVersion");
        String update = section(text(), "### 5.6");
        assertThat(update).contains("aws cloudformation detect-stack-resource-drift --stack-name <10-data の名前> --logical-resource-id Db",
                "PropertyDifferences[].[PropertyPath,DifferenceType,ExpectedValue,ActualValue]", "`IN_SYNC`", "`MODIFIED`",
                "aws rds modify-db-instance --db-instance-identifier <10-data の名前>-db <指定> --apply-immediately");
        Set<String> rows = new TreeSet<>();
        Matcher row = Pattern.compile("(?m)^   \\| ((?:`[A-Za-z]+`・?)+) \\| [^\\n]+ \\|$").matcher(update);
        while (row.find()) {
            Pattern.compile("`([A-Za-z]+)`").matcher(row.group(1)).results().forEach(name -> assertThat(rows.add(name.group(1))).as(name.group(1)).isTrue());
        }
        assertThat(rows).isEqualTo(properties);
        // 合わせ方の指定は、template の値と同じ
        Map<String, Object> db = CfnFixtures.data(Map.of()).properties("Db");
        assertThat(update).contains("`--db-port-number " + db.get("Port") + "`", "`--storage-type " + db.get("StorageType") + "`",
                "`--ca-certificate-identifier " + db.get("CACertificateIdentifier") + "`", "`--no-auto-minor-version-upgrade`", "`--copy-tags-to-snapshot`",
                "`--deletion-protection`", "`--no-publicly-accessible`", "`--max-allocated-storage <DbMaxAllocatedStorageGiB の値>`",
                "`--vpc-security-group-ids <DbSecurityGroupId>`", "`--db-parameter-group-name <DbParameterGroupName>`",
                "'{\"EnableLogTypes\":[\"error\"]}'");
        assertThat(db).containsEntry("AutoMinorVersionUpgrade", false).containsEntry("CopyTagsToSnapshot", true).containsEntry("DeletionProtection", true)
                .containsEntry("PubliclyAccessible", false).containsEntry("EnableCloudwatchLogsExports", List.of("error"));
        // drift の検出の前に、secret が付いていることを確かめ直す（無いと出力が作れず、更新も戻す処理も失敗する）
        assertThat(update).containsSubsequence("MasterUserSecret.[SecretArn,SecretStatus,KmsKeyId]", "`DbRestoreMark` を `<印>`",
                "`AppDatabaseUrlSecret`", "README の 7.2 の例外と同じ", "detect-stack-resource-drift");
        assertThat(section(text(), "### 3.1")).contains("`cloudformation:DetectStackResourceDrift`");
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
        // drift の検出の表（5.6 の 5）に書く、DB の項目の名前
        known.addAll(asMap(asMap(CfnTemplate.load("10-data").resources().get("Db")).get("Properties")).keySet());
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
        // 本番の作業でも、利用者を入れた後の最後の段で、補う端末の role が本番の file system に書けないことを確かめる
        assertThat(section(text(), "## 11.")).contains("`FileRestoreRoleArn` と `FileRestoreSecurityGroupId` が空");
    }

    /** 命令の中の差し込み（{@code <…>}）は、3.2 の表で控える値か、使う場所で決める物だけ。表に無い値を、作業の途中で探さずに済む。 */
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
        // 使う場所で決める物も、実際に使っている（古い名前を残さない）
        for (String local : LOCAL_PLACEHOLDERS) {
            assertThat(text).as(local).contains("<" + local + ">");
        }
    }

    /** 補う端末の role の policy は、本番の file system に、uploads の access point を通す時だけ、暗号化した接続で書ける。 */
    @Test
    void 補う端末のroleはuploadsのaccess_pointを通す時だけ書ける() throws Exception {
        String prepare = section(text(), "### 3.1");
        Map<String, Object> policy = asMap(new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                codeBlockContaining(prepare, "elasticfilesystem:AccessPointArn"), Map.class));
        List<?> statements = (List<?>) policy.get("Statement");
        assertThat(statements).hasSize(1);
        Map<String, Object> statement = asMap(statements.get(0));
        assertThat(statement).containsEntry("Effect", "Allow").containsEntry("Action", List.of("elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite"))
                .containsEntry("Resource", "arn:aws:elasticfilesystem:<AWS の region>:<AWS の account ID>:file-system/<FileSystemId>");
        Map<String, Object> condition = asMap(statement.get("Condition"));
        assertThat(asMap(condition.get("StringEquals"))).containsEntry("elasticfilesystem:AccessPointArn",
                "arn:aws:elasticfilesystem:<AWS の region>:<AWS の account ID>:access-point/<UploadsAccessPointId>");
        assertThat(asMap(condition.get("Bool"))).containsEntry("aws:SecureTransport", "true");
        // 本番の file system の policy が、端末の role を通す（他の role は拒む）
        String data = CfnTemplate.load("10-data").text();
        assertThat(data).contains("!If [HasFileRestoreWorker, !Ref FileRestoreRoleArn, !Ref AWS::NoValue]");
        // 端末の出口と、足りなくなりがちな権限
        assertThat(prepare).contains("`0.0.0.0/0` への 443 番", "`rds:StartDBInstance`", "`rds:CreateDBSnapshot`", "`rds:DeleteDBSnapshot`", "`ecs:ListTasks`",
                "`logs:DescribeLogGroups`", "`elasticfilesystem:DescribeMountTargets`", "`elasticfilesystem:PutBackupPolicy`", "`ec2:RunInstances`",
                "`ec2:DescribeSecurityGroups`", "`ssm:StartSession`", "補う端末の role（下）への `iam:PassRole`");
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
        assertThat(section(text(), "### 6.2")).contains("戻した instance に繋がったことを、5.5 の方法で確かめる", "`server.timeZone` が `Asia/Tokyo`");
        // DNS の反映の前に古い instance を確かめないよう、server_uuid と hostname の両方で見分ける。値が無い時は、古い instance の接続先と
        // 比べる命令（同じ server なら拒む）で確かめ、それも無理なら測った時間を置く
        String reached = section(text(), "### 5.5");
        assertThat(reached).containsSubsequence("`server.serverUuid` と `server.hostname` の **どちらかが**", "B44", "`lost-records` を、6.2 の前に実行します",
                "終了 code 3", "比べる instance が、戻した DB と別の server", "B35 の時間に 10 分を足した時間");
        assertThat(section(text(), "### 5.1")).contains("`server.serverUuid` と `server.hostname` を記録します");
        assertThat(Files.readString(Path.of("src", "main", "java", "com", "ses", "migrator", "RestoreCommands.java"), StandardCharsets.UTF_8))
                .contains("\"比べる instance が、戻した DB と別の server\"");
        assertThat(section(text(), "## 13.")).contains("`server.serverUuid` と `server.hostname` が 5.1 の 2 の値（元の instance）と同じこと");
    }

    /**
     * 戻すと ID の続きと月ごとの番号も戻るので、app を起動する前に ID の続きを進め、失われた登録を一覧にする。一覧の取り出し方は、命令が書く
     * 証拠の行の形に合う。ID か番号で外と結び付く物（保全・公開の ID・契約書の PDF・請求書の番号・契約・見積・受注・お問い合わせの番号）の扱いを、
     * それぞれの章に書く。表の番号の行は、一覧が番号を出す種類と同じ。
     */
    @Test
    void 起動の前にIDの続きを進め失われた登録を一覧にしてIDと番号で外と結び付く物を扱う() throws IOException {
        String text = text();
        String rewind = section(text, "### 6.6");
        assertThat(text).containsSubsequence("### 6.5", "### 6.6 ID と番号の巻き戻りに備える（app を起動する前に必ず）", "\"restore\",\"advance-ids\"",
                "\"restore\",\"lost-records\"", "## 7.", "## 8.", "**6.6 の 1（ID の続きを進める）が終了 code 0 で終わってから行います。**",
                "`DesiredCount` だけを `1` にして更新します");
        assertThat(rewind).contains("| 保全（", "| 外部システムへの公開の ID（", "| 契約書の PDF（保存先 `contracts/<契約の ID>/`）", "| 請求書の番号（",
                "| 契約・見積・受注・お問い合わせの番号（", "（10.2 の 2）", "（11 章の 6）", "（9 章の 7）", "（9 章の 6）", "（9 章の 8）",
                "--compare-host` を外して実行します", "終了 code 6", "終了 code 7", "検査の「お問い合わせの番号を振る tenant が 1 つ」が不合格の時も終了 code 7 です")
                .doesNotContain("4 つ");
        // 表の番号の行と 6.6 の書き出しは、一覧が番号を出す種類（請求書・契約・見積・受注・お問い合わせ）を全て挙げる
        List<String> kinds = LostRecords.SOURCES.stream().filter(source -> source.numbering() != null)
                .map(source -> source.numbering().title().replace("の番号", "")).toList();
        assertThat(kinds).containsExactlyInAnyOrder("請求書", "契約", "見積", "受注", "お問い合わせ");
        assertThat(rewind).contains("請求書・契約・見積・受注・お問い合わせの番号の続きも、戻す時点の値に戻ります");
        for (LostRecords.Source source : LostRecords.SOURCES) {
            if (source.numbering() != null) {
                assertThat(rewind).as(source.table()).contains("「" + source.numbering().title());
            }
        }
        // 一覧は、命令が書く検査の行の group と題で取り出す
        assertThat(rewind).contains("select(.group == \"" + RestoreCommands.LOST + "\")", "「請求書の番号 2026-12（送付済）」", "（戻した DB の最後の")
                .contains("`schema.changes`", "`schema.lastOperationAt`");
        String sources = Files.readString(Path.of("src", "main", "java", "com", "ses", "migrator", "RestoreCommands.java"), StandardCharsets.UTF_8);
        assertThat(sources).contains("numbering.title() + \" \" + group.getKey()",
                "numbering.title() + \" \" + LostRecords.month(numbering, prefix) + \"（戻した DB の最後の番号）\"", "evidence.schema(\"changes\"",
                "\"lastOperationAt\"");
        assertThat(LostRecords.INVOICE_NO.title()).isEqualTo("請求書の番号");
        assertThat(LostRecords.numbers(LostRecords.INVOICE_NO, List.of(new LostRecords.Row(1, "2026-12-01 10:00:00", "INV-202612-0042", "送付済", false),
                new LostRecords.Row(2, "2026-12-01 10:00:00", "INV-202612-0043", "送付済", true))).keySet())
                .containsExactly("2026-12（送付済・取消）", "2026-12（送付済）");
        assertThat(LostRecords.numbers(LostRecords.CONTRACT_NO, List.of(new LostRecords.Row(1, "2026-12-01 10:00:00", "C-202612-0042", "準備中", true)))
                .keySet()).containsExactly("2026-12（準備中・削除）");
        assertThat(LostRecords.numbers(LostRecords.REQUEST_NO, List.of(new LostRecords.Row(1, "2026-12-01 10:00:00", "REQ-202612-0042", null, false)))
                .keySet()).containsExactly("2026-12");
        assertThat(rewind).contains("「・削除」", "「お問い合わせの番号 2026-12」");
        assertThat(section(text, "## 9.")).contains("「（送付済・取消）」");
        // 請求書: 同じ顧客に同じ番号で作り直すか、明示的に取り消す（番号は手で決められない）
        String business = section(text, "## 9.");
        assertThat(business).contains("「（未送付）」の番号", "「（送付済）」の番号", "同じ顧客の同じ内容の請求書に、同じ番号を振り直します",
                "その番号を明示的に取り消します", "「取消」を申請して承認します", "`uri=/api/invoices/generate`", "**この扱いを終える",
                "まで、その月の請求書を作りません。扱いは、11 章の 3 で利用者を入れる前に終えます。**", "順は、一覧の番号の小さい順です")
                .doesNotContain("扱いが決まるまで");
        assertThat(mainSources()).contains("@PostMapping(\"/generate\")", "@PutMapping(\"/{id}/void\")", "\"invoice.void\"",
                "String title = \"app の全ての instance が止まっている\";");
        assertThat(rewind).contains("「app の全ての instance が止まっている」が不合格なら");
        // 時計のずれを許す・同じ server で拒まれたら 6.2〜6.4 をやり直す・古い instance は 11 章の後に止めてよい
        assertThat(rewind).contains("1 分以上後なら、違う時点の DB です（記録の時刻は app の server の時計なので", "DNS の反映を待ち（5.5）、6.2〜6.4 をやり直して",
                "11 章を終えたら、止めてかまいません（12 章の 1）");
        // 5.5 の 2 の終了 code 8 は message で分け、password の拒否の文の時だけ 6.2・6.5 へ進む
        String refusedLogin = "DB の利用者名か password が違うか、この接続元からの login が許されていません";
        assertThat(section(text, "### 5.5")).containsSubsequence("終了 code 8 の時は、message で分けます。",
                "message に `--compare-host` が出る: 古い instance に繋がらないので、3 の方法で確かめます。", "message が「" + refusedLogin + "」で始まる",
                "6.5 で直した", "それ以外: 名前を入れ替えた直後で、戻した instance が、まだ接続を受け付けていないことがあります。数分置いて、もう一度実行します。");
        assertThat(Files.readString(Path.of("src", "main", "java", "com", "ses", "migrator", "SafeFailure.java"), StandardCharsets.UTF_8))
                .contains("return \"" + refusedLogin + "\";");
        // 保全: 本人で確かめ、入れ直した後の新しい ID で始め直す。古い ID の保全は 11 章の後に解除する
        assertThat(section(text, "### 10.2")).contains("ID ではなく本人", "**新しい ID**", "古い ID の");
        assertThat(section(text, "## 11.")).contains("古い ID の保全");
        // 契約書の PDF: どの契約にも付かないので、入れ直した契約に添付し直す
        assertThat(business).contains("`contracts/` で始まる名前の物", "添付し直します");
        // 他の番号: 11 章の 3 の前に決め、同じ番号で作り直すか、飛ばすか、相手に知らせる。契約の番号は自動更新の草案にも振られる
        String numbers = business.substring(business.indexOf("8. 契約・見積・受注・お問い合わせの番号"));
        // 作り直しと飛ばしの順は一覧の番号の順（作成の log は全ての作り方を写さない。portal の操作は app の log に出ない）
        assertThat(numbers).containsSubsequence("契約は契約の開始月、見積・受注・お問い合わせは作った日の月",
                "**扱いは、11 章の 3 で利用者を入れる前に終えます（作り直しと飛ばしを済ませます）。**", "毎日 7:30 に作る自動更新の草案",
                "順: 作り直しと飛ばし（下の 2 つ）は、月ごとに、一覧の番号の小さい順に 1 件ずつ行い", "同じ番号で作り直す:",
                "3 の一覧と、相手に渡した書類から取ります", "3 の一覧に作成の行が無い物もあります", "顧客が portal から登録したお問い",
                "中身を顧客に確かめ", "番号を飛ばす", "すぐに削除します", "お問い合わせは削除できないので、飛ばせません", "相手に知らせる:",
                "（戻した DB の最後の番号）");
        assertThat(numbers).doesNotContain("uri=/api/portal/", "失われた時と同じ順");
        assertThat(mainSources()).contains("@Scheduled(cron = \"0 30 7 * * *\")", "contractRenewalDraftDaily", "error.quotation.deleteNonDraft",
                "error.order.deleteNotAllowed", "securityMatcher(\"/portal/**\", \"/api/portal/**\")");
        assertThat(section(text, "## 11.")).contains("3. 9 章の 6 と 8 の番号の扱い（作り直し・取消・飛ばし）を終えてから行います",
                "番号を飛ばすためだけに作った請求書・契約（9 章の 6 と 8 で控えた番号と時刻）の event も届く");
        // 請求書の取消: 承認を経る・締めた月は作れず取り消せない・外部システムへ event が出る
        assertThat(business).contains("取消は、承認されてから行われます", "月次の締めの画面で締めを解除し（承認が要ります）",
                "番号を飛ばすためだけに作った請求書の、作成と取消の event も、11 章の 6 で外部システムへ届きます");
        assertThat(mainSources()).contains("monthlyClosingService.assertOpenForUpdate(month);", "\"closing.reopen\"", "\"generate\", \"changeStatus\"",
                "\"deletePayment\", \"voidInvoice\"");
    }

    /**
     * 切り戻しができる間（11 章の前）は、外部システムとの連携を開かない。11 章で、外部システムの担当者に知らせてから開く。送信は種類ごとに、
     * もう一度出る時と扱いを書く。
     */
    @Test
    void 外部システムとの連携は11章の後に開き送信は種類ごとに扱う() throws IOException {
        String text = text();
        assertThat(section(text, "## 4.")).contains("`EnablePartnerInbound`・`PartnerCidr`・`PartnerCidr2`・`PartnerCidr3`）は変えない", "開き直すのは 11 章の 6");
        assertThat(section(text, "### 10.1")).contains("は、ここでは開きません。**", "切り戻しが").doesNotContain("README の 7.6 のとおり起動し直します");
        assertThat(section(text, "## 11.")).containsSubsequence("**この章を終えると、切り戻し（13 章）はできなくなります**", "6. 外部システムとの連携を使う時は",
                "README の 7.6 のとおり起動し直します", "公開の ID は、", "もう一度送ってほしい", "同じ event の ID で再び届く");
        String sends = section(text, "## 9.");
        assertThat(sends).contains("| 通知の外への転送（社内の chat。", "| mail（請求書の送付・提案の mail など） | 自動では出ない", "| 定期の管理の報告（使う時） |",
                "| 外部システムへの送信（使う時） | 11 章の 6 で開き直した後（同じ event の ID のまま送り直す） |", "| freee（使う時） |");
        String sources = mainSources();
        assertThat(sources).contains("notification.webhook-url", "class IntegrationHubWebhookDeliveryScheduler", "class ManagementReportScheduler",
                "class AccountingIntegrationWorker");
        // 2 人目の操作者は、2 つ目の送信元から入る
        assertThat(section(text, "## 4.")).contains("`ClientCidr2` にその端末の address（/32）を書く");
    }

    /** CloudShell の session が切れても続けられ、一時の物は ID を控えるか名前で引いて片付け、写しを残さない。 */
    @Test
    void 長い待ちと一時の物の片付けはsessionが切れても続けられる() throws IOException {
        String text = text();
        assertThat(section(text, "## 1.")).contains("B50", "`TASK=<控えた ARN>`");
        assertThat(section(text, "### 5.1")).contains("echo \"$TASK\"", "until aws ecs wait tasks-stopped --cluster <ClusterName> --tasks \"$TASK\"; do",
                "--desired-status STOPPED");
        // 5.7: 対象を指定しない購読でも、命令が失敗しない
        assertThat(section(text, "### 5.7")).contains("join(`,`,SourceIdsList || `[]`)").doesNotContain("join(`,`,SourceIdsList)");
        // 7 章: 写しの自動 backup を止め、mount target が消えてから file system と security group を消す
        assertThat(section(text, "### 7.1")).contains("aws efs describe-backup-policy", "--backup-policy Status=DISABLED", "B49");
        assertThat(section(text, "### 7.2")).contains("--group-name <10-data の名前>-restore-<印>", "echo \"$SG\"", "`FileSystemFromFileRestoreWorker` の「追加」");
        assertThat(section(text, "### 7.3")).contains("grep -vF '（略）'", "`missing` の件数と比べます");
        assertThat(section(text, "### 7.4")).containsSubsequence("aws efs delete-mount-target", "until [ -z \"$(aws efs describe-mount-targets",
                "aws efs delete-file-system", "Name=group-name,Values=<10-data の名前>-restore-<印>", "aws ec2 delete-security-group", "`DependencyViolation`");
        // 古い instance を消した後も戻せるよう DbiResourceId を控え、写し（最後の snapshot）は保存期間の後に消す
        assertThat(section(text, "## 12.")).contains("--source-dbi-resource-id <元の DbiResourceId>", "aws rds delete-db-snapshot");
        assertThat(section(text, "### 15.1")).contains("5.1 の 1 の `DbiResourceId`");
        assertThat(section(text, "## 11.")).contains("保持期間は、file の backup と同じ 35 日");
        // 切り戻しでも、30-app を先に戻してから 10-data を戻す
        assertThat(section(text, "## 13.")).containsSubsequence("`EnableDatabaseAdminTask`・`EnableOperationsTask` を `false` に戻します。その後で、10-data の",
                "逆の順では");
        // 元の instance の名前を変えられない時の分かれ道
        assertThat(section(text, "### 2.1")).contains("5.4 の終わりの「1 つ目の名前の変更ができない時」");
        assertThat(section(text, "### 5.4")).contains("1 つ目の名前の変更（元の instance を `-db-old-<印>` にする）ができない時", "`storage-full`", "`incompatible-`",
                "--source-dbi-resource-id <元の DbiResourceId>");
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
        assertThat(section(text(), "### 16.5")).contains("各段の所要時間", "RTO 4 時間の判断", "付録B の確かめた点と結果（B32〜B50）",
                "失われた登録の件数（schema.lostRecords）");
        // 演習 1 でも、ID の続きを進める命令と、file の backup を戻す時間を測る（RTO の判断に使う段を、推測で埋めない）
        assertThat(drill).contains("15 章の表の 3 に書きます", "必ず行います", "利用の少ない時間").doesNotContain("（任意）");
        assertThat(section(text(), "## 16.")).contains("| 演習 | 場所 | 確かめること | 業務への影響 |", "B32〜B50");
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
        assertThat(cited).contains("B32", "B50");
        for (int number = 32; number <= 50; number++) {
            assertThat(rows).contains("B" + number);
        }
        // 戻す手順書の中の章の参照（「N 章」「N.M」）が、手順書にある
        Set<String> own = Pattern.compile("(?m)^#{2,3} ([0-9]+(?:\\.[0-9]+)?)[. ]").matcher(text).results().map(each -> each.group(1)).collect(Collectors.toSet());
        Matcher chapter = Pattern.compile("(?<![の0-9.A-Z])([0-9]{1,2}) 章|(?<![の0-9.])([0-9]{1,2}\\.[0-9]{1,2}) の").matcher(text.replaceAll("README の[^）。、]*|DB の手順書の[^）。、]*|版上げの手順書の[^）。、]*", ""));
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
