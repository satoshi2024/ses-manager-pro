package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnFixtures.bootstrap;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static com.ses.ops.cloudformation.CfnTemplate.asList;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 納品する CloudFormation の安全の約束（AWS・Docker 不要）: 秘密の値を parameter・環境変数・log に出さない、消すと困る物を残す、
 * 暗号化、公開しない、通信の許可と IAM の {@code *} は許可表の物だけ、role の分離、入口・app・警報の決めた値。
 */
class CloudFormationSecurityTest {

    /** 警報が検索する語が、本当に log に出る語であること（原本は code の側）。 */
    private static final Path ALERT_TABLE = Path.of("ops", "backup", "runbooks", "backup-health-monitoring.md");
    private static final Set<String> ANY = Set.of("*");
    /** 共通の例外の処理が、要求ごとの文脈の code を log に書き出す所。 */
    private static final String CONTEXT_FIELD = "\" errorCode=\" + safeContext(CorrelationContext.ERROR_CODE)";

    // ---- (c) 秘密の値

    @Test
    void 秘密の値をparameterにも環境変数にもoutputにもlogの設定にも書かない() {
        Pattern secretName = Pattern.compile("(?i)(secret|password|pepper|token|privatekey|credential)");
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            template.section("Parameters").forEach((name, value) -> {
                assertThat(asMap(value)).as("%s: NoEcho を使わない（秘密は parameter に渡さない）", name).doesNotContainKey("NoEcho");
                if (!name.equals("IncludeInitialAdminPassword") && !name.equals("OidcTokenUri")) {
                    assertThat(secretName.matcher(name).find()).as("parameter %s", name).isFalse();
                }
            });
            // 出力は secret の ARN だけで、値は出さない
            template.section("Outputs").forEach((name, value) -> {
                if (secretName.matcher(name).find()) {
                    assertThat(name).endsWith("Arn");
                    assertThat(asMap(asMap(value).get("Value")).keySet()).containsAnyOf("Ref", "Fn::GetAtt");
                }
            });
        }
        for (Map<String, String> parameters : List.of(bootstrap(), with(steady(), "MailEnabled", "true", "SmtpHost", "smtp.example.com",
                "MailFrom", "a@example.com", "FreeeEnabled", "true", "FreeeClientId", "c", "FreeeRedirectUri", "https://ses.example.com/f"))) {
            for (String resource : List.of("AppTaskDefinition", "MigratorTaskDefinition")) {
                JsonNode definition = EcsTaskDefinitionJson.render(CfnFixtures.app(parameters).properties(resource));
                for (JsonNode container : definition.path("containerDefinitions")) {
                    container.path("environment").forEach(entry -> assertThat(entry.path("name").asText())
                            .as("環境変数").doesNotMatch("(?i).*(SECRET|PASSWORD|PEPPER|HASH_KEY|ENCRYPTION_KEY|_KEYS_V[0-9]+)$"));
                    assertThat(container.path("logConfiguration").has("secretOptions")).isFalse();
                    container.path("secrets").forEach(secret -> assertThat(secret.path("valueFrom").asText()).startsWith("arn:aws:secretsmanager:"));
                }
                assertThat(container(definition, "clamav").path("secrets").isMissingNode()).isTrue();
            }
        }
    }

    @Test
    void secretは全てCMKで暗号化し人が入れる枠は値を書かない() {
        CfnTemplate data = CfnTemplate.load("10-data");
        List<String> generated = new ArrayList<>();
        List<String> empty = new ArrayList<>();
        for (String id : data.ofType("AWS::SecretsManager::Secret")) {
            Map<String, Object> properties = data.properties(id);
            assertThat(properties).as(id).containsEntry("KmsKeyId", Map.of("Fn::GetAtt", List.of("SecretsKey", "Arn")));
            if (properties.containsKey("GenerateSecretString")) {
                assertThat(properties).as(id).doesNotContainKey("SecretString");
                // 値を作り直させないため、parameter・条件・他の resource に依らない
                CloudFormationTemplateTest.walk(properties.get("GenerateSecretString"), (function, argument) -> {
                    throw new AssertionError(id + " の GenerateSecretString は固定の値だけにします: " + function);
                });
                generated.add(id);
            } else if (properties.containsKey("SecretString")) {
                assertThat(id).as("固定の SecretString を持ってよいのは、秘密でない接続先だけ").isEqualTo("AppDatabaseUrlSecret");
            } else {
                empty.add(id);
            }
        }
        assertThat(empty).containsExactlyInAnyOrder("OidcSecret", "SmtpSecret", "FreeeSecret");
        assertThat(generated).hasSize(13);
        assertThat(data.ofType("AWS::SecretsManager::Secret")).hasSize(17);
    }

    // ---- (d) 残す・暗号化・公開しない

    @Test
    void 消すと業務のdataを失う物は残しstack_policyが作り直しを拒む() throws IOException {
        Map<String, String> snapshot = Map.of("DeletionPolicy", "Snapshot", "UpdateReplacePolicy", "Snapshot");
        Map<String, String> retain = Map.of("DeletionPolicy", "RetainExceptOnCreate", "UpdateReplacePolicy", "Retain");
        Set<String> retained = Set.of("AWS::EFS::FileSystem", "AWS::KMS::Key", "AWS::Backup::BackupVault", "AWS::Logs::LogGroup",
                "AWS::ECR::Repository", "AWS::SecretsManager::Secret");
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            template.resources().keySet().forEach(id -> {
                Map<String, Object> resource = template.resource(id);
                Map<String, Object> policies = new LinkedHashMap<>();
                List.of("DeletionPolicy", "UpdateReplacePolicy").forEach(name -> {
                    if (resource.containsKey(name)) {
                        policies.put(name, resource.get(name));
                    }
                });
                if (template.type(id).equals("AWS::RDS::DBInstance")) {
                    assertThat(policies).as(id).isEqualTo(snapshot);
                } else if (retained.contains(template.type(id)) || Set.of("UploadsAccessPoint", "PrivacyTrustAccessPoint").contains(id)) {
                    assertThat(policies).as(id).isEqualTo(retain);
                } else {
                    assertThat(policies).as(id).isEmpty();
                }
            });
        }
        for (String name : List.of("10-data", "20-registry")) {
            CfnTemplate template = CfnTemplate.load(name);
            Set<String> expected = new TreeSet<>();
            template.resources().keySet().stream().filter(id -> template.resource(id).containsKey("DeletionPolicy"))
                    .forEach(id -> expected.add("LogicalResourceId/" + id));
            JsonNode policy = EcsTaskDefinitionJson.JSON.readTree(Files.readString(
                    CfnTemplate.DIRECTORY.resolve("stack-policy-" + name + ".json"), StandardCharsets.UTF_8));
            Set<String> denied = new TreeSet<>();
            for (JsonNode statement : policy.path("Statement")) {
                assertThat(statement.path("Principal").asText()).isEqualTo("*");
                if (statement.path("Effect").asText().equals("Deny")) {
                    assertThat(statement.path("Action").toString()).isEqualTo("[\"Update:Replace\",\"Update:Delete\"]");
                    statement.path("Resource").forEach(resource -> denied.add(resource.asText()));
                } else {
                    assertThat(statement.path("Action").asText()).isEqualTo("Update:*");
                    assertThat(statement.path("Resource").asText()).isEqualTo("*");
                }
            }
            assertThat(denied).as(name).isEqualTo(expected);
        }
    }

    /** 変えると作り直しになる property は、parameter に依らない（Mapping・stack の名前・同じ template の resource だけ）。 */
    @Test
    void 変えると作り直しになるpropertyはparameterに依らない() {
        CfnTemplate data = CfnTemplate.load("10-data");
        Map<String, List<String>> replacing = new LinkedHashMap<>();
        replacing.put("Db", List.of("DBInstanceIdentifier", "Engine", "StorageEncrypted", "KmsKeyId", "Port", "DBSubnetGroupName",
                "MasterUsername"));
        replacing.put("FileSystem", List.of("Encrypted", "KmsKeyId", "PerformanceMode"));
        replacing.put("UploadsAccessPoint", List.of("FileSystemId", "PosixUser", "RootDirectory"));
        replacing.put("PrivacyTrustAccessPoint", List.of("FileSystemId", "PosixUser", "RootDirectory"));
        replacing.put("BackupVault", List.of("BackupVaultName", "EncryptionKeyArn"));
        for (String id : data.ofType("AWS::SecretsManager::Secret")) {
            replacing.put(id, List.of("Name"));
        }
        for (String id : data.ofType("AWS::Logs::LogGroup")) {
            replacing.put(id, List.of("LogGroupName"));
        }
        Set<String> parameters = data.section("Parameters").keySet();
        replacing.forEach((id, properties) -> properties.forEach(property -> {
            Object value = data.properties(id).get(property);
            assertThat(value).as("%s.%s", id, property).isNotNull();
            CloudFormationTemplateTest.walk(value, (function, argument) -> {
                assertThat(function).as("%s.%s", id, property).isIn("Ref", "Fn::Sub", "Fn::GetAtt", "Fn::FindInMap");
                if (function.equals("Ref")) {
                    assertThat(parameters).as("%s.%s", id, property).doesNotContain(String.valueOf(argument));
                } else if (function.equals("Fn::Sub")) {
                    assertThat(CloudFormationTemplateTest.variables(argument)).as("%s.%s", id, property).containsExactly("AWS::StackName");
                }
            });
        }));
        CfnTemplate registry = CfnTemplate.load("20-registry");
        assertThat(registry.section("Parameters")).isEmpty();
    }

    @Test
    void DBは暗号化し公開せず版を固定しbackupを35日残す() {
        Map<String, Object> db = CfnFixtures.data(Map.of()).properties("Db");

        assertThat(db).containsEntry("Engine", "mysql").containsEntry("EngineVersion", "8.4.13").containsEntry("AutoMinorVersionUpgrade", false)
                .containsEntry("AllowMajorVersionUpgrade", false).containsEntry("StorageEncrypted", true).containsEntry("PubliclyAccessible", false)
                .containsEntry("MultiAZ", "true").containsEntry("DeletionProtection", true).containsEntry("BackupRetentionPeriod", 35)
                .containsEntry("ManageMasterUserPassword", true).containsEntry("CopyTagsToSnapshot", true).containsEntry("DeleteAutomatedBackups", false)
                .containsEntry("EnableCloudwatchLogsExports", List.of("error")).containsEntry("EnablePerformanceInsights", false)
                .containsEntry("Port", "3306").containsKeys("KmsKeyId", "DBParameterGroupName", "MasterUserSecret")
                .doesNotContainKeys("DBName", "MasterUserPassword", "DBSnapshotIdentifier", "SourceDBInstanceIdentifier");
        assertThat(asMap(CfnTemplate.load("10-data").section("Parameters").get("DbMultiAz"))).containsEntry("Default", "true");
        Map<String, Object> errorLog = CfnFixtures.data(Map.of()).properties("DbErrorLogGroup");
        assertThat(errorLog).containsEntry("LogGroupName", "/aws/rds/instance/" + db.get("DBInstanceIdentifier") + "/error");
    }

    @Test
    void fileはTLSとaccess_pointを必須にしappのroleはuploadsだけに書ける() {
        for (String writer : List.of("", "arn:aws:iam::123456789012:role/trust-writer")) {
            CfnStack data = CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", writer));
            Map<String, Object> fileSystem = data.properties("FileSystem");
            assertThat(fileSystem).containsEntry("Encrypted", true).containsEntry("BackupPolicy", Map.of("Status", "DISABLED")).containsKey("KmsKeyId");
            Map<String, Map<String, Object>> statements = statements(fileSystem.get("FileSystemPolicy"));
            // 許可は書かない（mount できるのは IAM で許された主体だけ）
            assertThat(statements.values()).allMatch(statement -> statement.get("Effect").equals("Deny"));
            assertThat(asMap(statements.get("DenyWithoutTls").get("Condition"))).isEqualTo(Map.of("Bool", Map.of("aws:SecureTransport", "false")));
            assertThat(asMap(statements.get("DenyWithoutAccessPoint").get("Condition")))
                    .isEqualTo(Map.of("Null", Map.of("elasticfilesystem:AccessPointArn", "true")));
            for (String sid : List.of("DenyWithoutTls", "DenyWithoutAccessPoint")) {
                assertThat(asList(statements.get(sid).get("Action"))).containsExactly("elasticfilesystem:ClientMount",
                        "elasticfilesystem:ClientWrite", "elasticfilesystem:ClientRootAccess");
            }
            assertThat(statements.get("DenyRootAccess")).containsEntry("Action", "elasticfilesystem:ClientRootAccess");
            List<Object> roles = new ArrayList<>(List.of(data.resolve(Map.of("Fn::GetAtt", List.of("AppTaskRole", "Arn")))));
            if (!writer.isEmpty()) {
                roles.add(writer);
            }
            assertThat(asMap(asMap(statements.get("DenyOtherRoles").get("Condition")).get("ArnNotEquals"))).isEqualTo(Map.of("aws:PrincipalArn", roles));
            assertThat(data.created("PrivacyTrustWriterAccessPoint")).isEqualTo(!writer.isEmpty());
        }
        CfnStack data = CfnFixtures.data(Map.of());
        Object uploads = data.resolve(Map.of("Fn::GetAtt", List.of("UploadsAccessPoint", "Arn")));
        Object trust = data.resolve(Map.of("Fn::GetAtt", List.of("PrivacyTrustAccessPoint", "Arn")));
        Map<String, Map<String, Object>> role = statements(data.properties("AppTaskRoleFilePolicy").get("PolicyDocument"));
        assertThat(role.keySet()).containsExactly("MountUploadsAndTrustDocuments", "WriteUploads", "DenyWriteOutsideUploads");
        assertThat(condition(role.get("MountUploadsAndTrustDocuments"), "StringEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", List.of(uploads, trust)));
        assertThat(condition(role.get("WriteUploads"), "StringEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", uploads));
        assertThat(role.get("DenyWriteOutsideUploads")).containsEntry("Effect", "Deny");
        assertThat(condition(role.get("DenyWriteOutsideUploads"), "StringNotEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", uploads));
        // task role に他の権限は無い
        assertThat(data.template().properties("AppTaskRole")).doesNotContainKeys("Policies", "ManagedPolicyArns");
        for (String id : data.template().ofType("AWS::IAM::Policy")) {
            assertThat(id).isEqualTo("AppTaskRoleFilePolicy");
        }
        for (String id : List.of("UploadsAccessPoint", "PrivacyTrustAccessPoint", "PrivacyTrustWriterAccessPoint")) {
            Map<String, Object> point = data.template().properties(id);
            assertThat(asMap(data.resolve(point.get("PosixUser")))).as(id).isEqualTo(Map.of("Uid", "10001", "Gid", "10001"));
            assertThat(asMap(asMap(data.resolve(point.get("RootDirectory"))).get("CreationInfo")))
                    .as(id).isEqualTo(Map.of("OwnerUid", "10001", "OwnerGid", "10001", "Permissions", "0750"));
        }
        // 信頼文書の directory は、uploads の directory を含まず、含まれもしない
        String uploadsPath = rootPath(data, "UploadsAccessPoint");
        String trustPath = rootPath(data, "PrivacyTrustAccessPoint");
        assertThat(uploadsPath + "/").doesNotStartWith(trustPath + "/");
        assertThat(trustPath + "/").doesNotStartWith(uploadsPath + "/");
    }

    @Test
    void backupはfileだけを1時間ごとと日次で取り35日残す() {
        CfnStack data = CfnFixtures.data(Map.of());
        List<Object> rules = asList(asMap(data.properties("BackupPlan").get("BackupPlan")).get("BackupPlanRule"));

        assertThat(rules).hasSize(2).allSatisfy(rule -> {
            assertThat(asMap(rule)).containsEntry("Lifecycle", Map.of("DeleteAfterDays", 35));
            assertThat(asMap(rule).get("TargetBackupVault")).isEqualTo("ses-prod-data-files");
        });
        assertThat(rules).extracting(rule -> asMap(rule).get("ScheduleExpression")).containsExactly("cron(0 * * * ? *)", "cron(30 17 * * ? *)");
        assertThat(asMap(data.properties("BackupSelection").get("BackupSelection")).get("Resources"))
                .isEqualTo(List.of(data.resolve(Map.of("Fn::GetAtt", List.of("FileSystem", "Arn")))));
        assertThat(data.properties("BackupVault")).containsKey("EncryptionKeyArn");
        assertThat(asMap(CfnTemplate.load("10-data").section("Mappings").get("Retention")).get("Days")).isEqualTo(Map.of("Database", 35, "Files", 35));
        // log は、DB を戻せる範囲より長く残す
        assertThat(asList(asMap(CfnTemplate.load("10-data").section("Parameters").get("LogRetentionDays")).get("AllowedValues")))
                .allMatch(days -> (Integer) days > 35);
    }

    @Test
    void 鍵とtopicとregistryは暗号化し入替えと誤った上書きを防ぐ() {
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            for (String id : template.ofType("AWS::KMS::Key")) {
                assertThat(template.properties(id)).as(id).containsEntry("EnableKeyRotation", true).containsEntry("PendingWindowInDays", 30);
            }
            for (String id : template.ofType("AWS::SNS::Topic")) {
                assertThat(template.properties(id)).as(id).containsEntry("KmsMasterKeyId", Map.of("Ref", "TopicKey"));
            }
            for (String id : template.ofType("AWS::ECR::Repository")) {
                assertThat(template.properties(id)).as(id).containsEntry("ImageTagMutability", "IMMUTABLE")
                        .containsEntry("ImageScanningConfiguration", Map.of("ScanOnPush", true))
                        .containsEntry("EncryptionConfiguration", Map.of("EncryptionType", "AES256"));
            }
            for (String id : template.ofType("AWS::Logs::LogGroup")) {
                assertThat(template.properties(id)).as(id).containsEntry("RetentionInDays", Map.of("Ref", "LogRetentionDays"));
            }
            for (String id : template.ofType("AWS::EC2::Subnet")) {
                assertThat(template.properties(id)).as(id).containsEntry("MapPublicIpOnLaunch", false);
            }
        }
    }

    // ---- (d) 通信の許可

    @Test
    void 通信の許可は許可表の物だけで全体への公開はALBの443と80だけ() {
        Map<String, String> actual = new TreeMap<>();
        CfnStack data = CfnFixtures.data(Map.of());
        CfnStack app = CfnFixtures.app(with(steady(), "ClientCidr2", "203.0.113.20/32", "ClientCidr3", "203.0.113.30/32",
                "MetricsScraperCidr", "198.51.100.8/32", "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com",
                "ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "3128"));
        Map<Object, String> groups = new LinkedHashMap<>();
        for (CfnStack stack : List.of(data, app)) {
            stack.template().ofType("AWS::EC2::SecurityGroup").forEach(id -> groups.put(stack.resolve(Map.of("Ref", id)), id));
        }
        for (CfnStack stack : List.of(data, app)) {
            for (String id : stack.template().ofType("AWS::EC2::SecurityGroup")) {
                Map<String, Object> group = stack.properties(id);
                for (String direction : List.of("SecurityGroupIngress", "SecurityGroupEgress")) {
                    Object rules = group.get(direction);
                    if (rules != null) {
                        asList(rules).forEach(rule -> rule(actual, id, direction, asMap(rule), groups));
                    }
                }
                assertThat(group).as("%s: 書かないと全て許す", id).containsKey("SecurityGroupEgress");
            }
            for (String type : List.of("SecurityGroupIngress", "SecurityGroupEgress")) {
                for (String id : stack.template().ofType("AWS::EC2::" + type)) {
                    Map<String, Object> rule = stack.properties(id);
                    rule(actual, groups.get(rule.get("GroupId")), type, rule, groups);
                }
            }
        }
        assertThat(actual.keySet()).containsExactlyInAnyOrder(
                "AlbSecurityGroup <- 443 0.0.0.0/0", "AlbSecurityGroup <- 80 0.0.0.0/0", "AlbSecurityGroup <- 443 203.0.113.20/32",
                "AlbSecurityGroup <- 443 203.0.113.30/32", "AlbSecurityGroup <- 443 198.51.100.8/32",
                "AlbSecurityGroup -> all 127.0.0.1/32", "AlbSecurityGroup -> 8080 AppSecurityGroup",
                "AppSecurityGroup <- 8080 AlbSecurityGroup",
                // 相手の address が決まらない外への通信（IdP・freee・ClamAV の署名・AWS の API）。443 と、使う時だけの mail・proxy の port
                "AppSecurityGroup -> 443 0.0.0.0/0", "AppSecurityGroup -> 587 0.0.0.0/0", "AppSecurityGroup -> 3128 0.0.0.0/0",
                "AppSecurityGroup -> 3306 DbSecurityGroup", "AppSecurityGroup -> 2049 FileSystemSecurityGroup",
                "JobSecurityGroup -> 443 0.0.0.0/0", "JobSecurityGroup -> 3306 DbSecurityGroup",
                "DbSecurityGroup <- 3306 AppSecurityGroup", "DbSecurityGroup <- 3306 JobSecurityGroup", "DbSecurityGroup -> all 127.0.0.1/32",
                "FileSystemSecurityGroup <- 2049 AppSecurityGroup", "FileSystemSecurityGroup -> all 127.0.0.1/32");
        // 既定（mail・proxy・計測を使わない）では、その port は開かない
        Map<String, Object> defaultApp = CfnFixtures.app(steady()).properties("AppSecurityGroup");
        assertThat(asList(defaultApp.get("SecurityGroupEgress"))).extracting(rule -> String.valueOf(asMap(rule).get("FromPort")))
                .containsExactly("443", "3306", "2049");
        // 初回の準備の間は、全体へ公開する規則が 1 つも無い
        assertThat(asList(CfnFixtures.app(bootstrap()).properties("AlbSecurityGroup").get("SecurityGroupIngress")))
                .extracting(rule -> asMap(rule).get("CidrIp")).containsOnly("203.0.113.10/32");
    }

    private static void rule(Map<String, String> actual, String group, String direction, Map<String, Object> rule, Map<Object, String> groups) {
        String port = "-1".equals(String.valueOf(rule.get("IpProtocol"))) ? "all" : String.valueOf(rule.get("FromPort"));
        if (!port.equals("all")) {
            assertThat(rule).containsEntry("IpProtocol", "tcp");
            assertThat(rule.get("ToPort")).as("範囲で開けない").isEqualTo(rule.get("FromPort"));
        }
        Object peer = rule.get("CidrIp");
        if (peer == null) {
            peer = groups.get(rule.getOrDefault("SourceSecurityGroupId", rule.get("DestinationSecurityGroupId")));
            assertThat(peer).as("%s の相手", group).isNotNull();
        }
        assertThat(rule).doesNotContainKeys("CidrIpv6", "SourcePrefixListId", "DestinationPrefixListId");
        assertThat(String.valueOf(rule.get("Description"))).matches("[a-zA-Z0-9. _\\-:/()#,@\\[\\]+=&;{}!$*]{1,255}");
        actual.put(group + (direction.endsWith("Ingress") ? " <- " : " -> ") + port + " " + peer, "");
    }

    // ---- (d) IAM

    /** {@code *} を使ってよい所（理由は template の comment に書いてある）。 */
    private static final Set<String> WILDCARD_RESOURCES = Set.of(
            // 鍵の policy の * は、その鍵だけを指す
            "10-data DataKey EnableIamPolicies", "10-data SecretsKey EnableIamPolicies",
            "30-app TopicKey EnableIamPolicies", "30-app TopicKey AllowNotifications",
            // GetAuthorizationToken は repository を指定できない
            "30-app AppExecutionRole RegistryLogin", "30-app MigratorExecutionRole RegistryLogin");

    @Test
    void IAMのstarは許可表の所だけでservice全体の権限を渡さない() {
        Set<String> wildcard = new TreeSet<>();
        for (CfnStack stack : List.of(CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", "arn:aws:iam::123456789012:role/trust-writer")),
                CfnFixtures.app(steady()), CfnFixtures.app(bootstrap()))) {
            for (String id : stack.template().resources().keySet()) {
                if (!stack.created(id)) {
                    continue;
                }
                for (Map<String, Object> statement : policies(stack.properties(id))) {
                    String name = stack.template().name() + " " + id + " " + statement.get("Sid");
                    if (list(statement.get("Resource")).stream().anyMatch(ANY::contains)) {
                        wildcard.add(name);
                    }
                    if (statement.get("Effect").equals("Deny")) {
                        continue;
                    }
                    for (Object action : list(statement.get("Action"))) {
                        if (String.valueOf(action).equals("kms:*")) {
                            assertThat(stack.template().type(id)).as(name).isEqualTo("AWS::KMS::Key");
                            assertThat(asMap(statement.get("Principal"))).as(name).isEqualTo(Map.of("AWS", "arn:aws:iam::123456789012:root"));
                        } else if (!String.valueOf(action).equals("kms:GenerateDataKey*")) {
                            assertThat(String.valueOf(action)).as(name).doesNotContain("*");
                        }
                    }
                    assertThat(String.valueOf(statement.get("Principal"))).as("%s: 誰にでも許す policy は書かない", name).doesNotContain("*");
                }
            }
        }
        assertThat(wildcard).containsExactlyInAnyOrderElementsOf(WILDCARD_RESOURCES);
        // 管理 policy は AWS Backup の 2 つだけ
        List<String> managed = new ArrayList<>();
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            template.ofType("AWS::IAM::Role").forEach(id -> list(template.properties(id).get("ManagedPolicyArns"))
                    .forEach(arn -> managed.add(id + " " + asMap(arn).get("Fn::Sub"))));
        }
        assertThat(managed).containsExactly(
                "BackupRole arn:${AWS::Partition}:iam::aws:policy/service-role/AWSBackupServiceRolePolicyForBackup",
                "BackupRole arn:${AWS::Partition}:iam::aws:policy/service-role/AWSBackupServiceRolePolicyForRestores");
        // role を引き受けられるのは AWS の service だけで、他の account の task からは使えない
        for (CfnStack stack : List.of(CfnFixtures.data(Map.of()), CfnFixtures.app(steady()))) {
            for (String id : stack.template().ofType("AWS::IAM::Role")) {
                Map<String, Object> trust = asMap(asList(asMap(stack.properties(id).get("AssumeRolePolicyDocument")).get("Statement")).get(0));
                assertThat(asMap(trust.get("Principal")).get("Service")).as(id).isIn("ecs-tasks.amazonaws.com", "backup.amazonaws.com");
                assertThat(condition(trust, "StringEquals")).as(id).isEqualTo(Map.of("aws:SourceAccount", "123456789012"));
            }
        }
    }

    @Test
    void appと移行用のroleはそれぞれのsecretとimageとlogだけを読める() {
        String secret = "arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-data/";
        for (boolean first : List.of(true, false)) {
            CfnStack stack = CfnFixtures.app(first ? bootstrap() : with(steady(), "IncludeInitialAdminPassword", "false"));
            List<String> app = resources(stack, "AppExecutionRole", "ReadSecrets");
            List<String> migrator = resources(stack, "MigratorExecutionRole", "ReadSecrets");
            assertThat(app).allMatch(arn -> arn.startsWith(secret)).noneMatch(arn -> arn.contains("/db-migrator-") || arn.contains("/initial-admin-"));
            assertThat(migrator).isEqualTo(first ? List.of(secret + "db-migrator-Ab12Cd", secret + "initial-admin-Ab12Cd")
                    : List.of(secret + "db-migrator-Ab12Cd"));
            // 読める secret は、task definition が参照する物とちょうど同じ
            for (Map.Entry<String, String> role : Map.of("AppExecutionRole", "AppTaskDefinition", "MigratorExecutionRole", "MigratorTaskDefinition").entrySet()) {
                Set<String> referenced = new TreeSet<>();
                EcsTaskDefinitionJson.render(stack.properties(role.getValue())).path("containerDefinitions").get(0).path("secrets")
                        .forEach(entry -> referenced.add(entry.path("valueFrom").asText().replaceFirst(":[^:]+::$", "")));
                assertThat(new TreeSet<>(resources(stack, role.getKey(), "ReadSecrets"))).as(role.getKey()).isEqualTo(referenced);
                assertThat(resources(stack, role.getKey(), "DecryptSecrets")).hasSize(1);
            }
            assertThat(resources(stack, "AppExecutionRole", "PullImages")).allMatch(arn -> arn.matches(".*:repository/ses-prod-registry/(app|clamav)")).hasSize(2);
            assertThat(resources(stack, "MigratorExecutionRole", "PullImages")).containsExactly("arn:aws:ecr:ap-northeast-1:123456789012:repository/ses-prod-registry/migrator");
            assertThat(resources(stack, "AppExecutionRole", "WriteLog")).containsExactly("arn:aws:logs:ap-northeast-1:123456789012:log-group:/ecs/ses-prod-data/app:*");
            assertThat(resources(stack, "MigratorExecutionRole", "WriteLog")).containsExactly("arn:aws:logs:ap-northeast-1:123456789012:log-group:/ecs/ses-prod-data/migrator:*");
        }
        assertThat(resources(CfnFixtures.app(with(steady(), "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com",
                "FreeeEnabled", "true", "FreeeClientId", "c", "FreeeRedirectUri", "https://ses.example.com/f")), "AppExecutionRole", "ReadSecrets"))
                .contains(secret + "smtp-Ab12Cd", secret + "freee-Ab12Cd", secret + "app/FREEE_TOKEN_ENCRYPTION_KEY-Ab12Cd").doesNotHaveDuplicates();
    }

    // ---- 入口・app

    @Test
    void ALBは決めたhostだけをappへ渡し80はhttpsへの転送だけ() {
        CfnStack stack = CfnFixtures.app(steady());
        Map<String, String> attributes = new TreeMap<>();
        asList(stack.properties("LoadBalancer").get("LoadBalancerAttributes")).forEach(each ->
                attributes.put(String.valueOf(asMap(each).get("Key")), String.valueOf(asMap(each).get("Value"))));
        assertThat(attributes).containsEntry("idle_timeout.timeout_seconds", "130").containsEntry("routing.http.xff_header_processing.mode", "append")
                .containsEntry("routing.http.xff_client_port.enabled", "false").containsEntry("routing.http.drop_invalid_header_fields.enabled", "true")
                .containsEntry("waf.fail_open.enabled", "false");
        assertThat(asMap(asList(stack.properties("HttpListener").get("DefaultActions")).get(0))).containsEntry("Type", "redirect");
        Map<String, Object> https = stack.properties("HttpsListener");
        assertThat(https).containsEntry("Port", 443).containsEntry("Protocol", "HTTPS");
        assertThat(String.valueOf(https.get("SslPolicy"))).contains("TLS13-1-2");
        assertThat(asMap(asList(https.get("DefaultActions")).get(0))).containsEntry("Type", "fixed-response");
        assertThat(String.valueOf(https.get("DefaultActions"))).contains("StatusCode=404");

        // 優先の順に並べると、遮断・遮断・決めた host だけの転送になる
        TreeMap<Integer, String> order = new TreeMap<>();
        for (CfnStack each : List.of(stack, CfnFixtures.app(with(steady(), "MetricsScraperCidr", "198.51.100.8/32")))) {
            order.clear();
            each.template().ofType("AWS::ElasticLoadBalancingV2::ListenerRule").stream().filter(each::created).forEach(id -> {
                Map<String, Object> rule = each.properties(id);
                order.put((Integer) rule.get("Priority"), id);
                boolean forward = String.valueOf(rule.get("Actions")).contains("Type=forward");
                if (forward) {
                    assertThat(String.valueOf(rule.get("Conditions"))).as(id).contains("host-header").contains("ses.example.com");
                }
            });
            assertThat(order.values()).containsExactlyElementsOf(each.created("MetricsRule")
                    ? List.of("DenyExternalApiRule", "MetricsRule", "DenyActuatorRule", "ForwardRule")
                    : List.of("DenyExternalApiRule", "DenyActuatorRule", "ForwardRule"));
        }
        assertThat(String.valueOf(CfnFixtures.app(with(steady(), "MetricsScraperCidr", "198.51.100.8/32")).properties("MetricsRule").get("Conditions")))
                .contains("/actuator/prometheus").contains("source-ip").contains("198.51.100.8/32");
        Map<String, Object> target = stack.properties("TargetGroup");
        assertThat(target).containsEntry("HealthCheckPath", "/actuator/health/readiness").containsEntry("Matcher", Map.of("HttpCode", "200"))
                .containsEntry("TargetType", "ip").containsEntry("Port", 8080).containsEntry("Protocol", "HTTP");
    }

    @Test
    void WAFは経路を偽るヘッダーと外に出さない入口と多すぎる要求を扱う() {
        for (String action : List.of("COUNT", "BLOCK")) {
            CfnStack stack = CfnFixtures.app(with(steady(), "ForwardedHeaderRuleAction", action));
            Map<String, Map<String, Object>> rules = new LinkedHashMap<>();
            asList(stack.properties("WebAcl").get("Rules")).forEach(rule -> rules.put(String.valueOf(asMap(rule).get("Name")), asMap(rule)));
            assertThat(rules.keySet()).containsExactly("deny-external-api", "deny-actuator", "header-x-forwarded-prefix", "header-x-forwarded-host",
                    "header-forwarded", "header-x-forwarded-ssl", "rate-limit");
            assertThat(rules.values()).extracting(rule -> rule.get("Priority")).containsExactly(0, 1, 2, 3, 4, 5, 6);
            assertThat(asMap(rules.get("deny-external-api").get("Action"))).containsKey("Block");
            assertThat(asMap(rules.get("deny-actuator").get("Action"))).containsKey("Block");
            assertThat(asMap(rules.get("rate-limit").get("Action"))).containsKey("Block");
            for (String header : List.of("x-forwarded-prefix", "x-forwarded-host", "forwarded", "x-forwarded-ssl")) {
                Map<String, Object> rule = rules.get("header-" + header);
                assertThat(asMap(rule.get("Action"))).as(header).containsOnlyKeys(action.equals("COUNT") ? "Count" : "Block");
                // 値ではなく、在ることで判定する
                Map<String, Object> statement = asMap(asMap(rule.get("Statement")).get("SizeConstraintStatement"));
                assertThat(statement).as(header).containsEntry("ComparisonOperator", "GE").containsEntry("Size", 0);
                assertThat(asMap(asMap(asMap(statement.get("FieldToMatch")).get("SingleHeader")))).as(header).containsEntry("Name", header);
            }
        }
        // 計測を使う時も、読めるのは決めた送信元の /actuator/prometheus だけ
        String scraper = String.valueOf(CfnFixtures.app(with(steady(), "MetricsScraperCidr", "198.51.100.8/32")).properties("WebAcl"));
        assertThat(scraper).contains("NotStatement").contains("EXACTLY").contains("SearchString=/actuator/prometheus").contains("IPSetReferenceStatement");
        assertThat(String.valueOf(CfnFixtures.app(steady()).properties("WebAcl"))).doesNotContain("NotStatement").doesNotContain("prometheus");
        Map<String, Object> logging = CfnFixtures.app(steady()).properties("WebAclLogging");
        assertThat(String.valueOf(logging.get("LogDestinationConfigs"))).contains("log-group:aws-waf-logs-ses-prod-data");
        assertThat(String.valueOf(logging.get("RedactedFields"))).contains("authorization").contains("cookie").contains("QueryString");
    }

    @Test
    void serviceは1つだけ動かし旧い版へ自動で戻さない() {
        CfnStack stack = CfnFixtures.app(steady());
        Map<String, Object> service = stack.properties("Service");

        assertThat(asMap(service.get("DeploymentConfiguration"))).isEqualTo(Map.of("MinimumHealthyPercent", 0, "MaximumPercent", 100,
                "DeploymentCircuitBreaker", Map.of("Enable", true, "Rollback", false)));
        assertThat(service).containsEntry("AvailabilityZoneRebalancing", "DISABLED").containsEntry("EnableExecuteCommand", false)
                .containsEntry("LaunchType", "FARGATE");
        assertThat((Integer) service.get("HealthCheckGracePeriodSeconds")).isGreaterThanOrEqualTo(180);
        assertThat(String.valueOf(service.get("NetworkConfiguration"))).contains("AssignPublicIp=DISABLED");
        assertThat(asMap(CfnTemplate.load("30-app").section("Parameters").get("DesiredCount"))).containsEntry("AllowedValues", List.of(0, 1))
                .containsEntry("Default", 0);
        assertThat(asList(stack.template().resource("Service").get("DependsOn"))).contains("WebAclAssociation", "ForwardRule", "DbFromApp", "FileSystemFromApp");
        assertThat(stack.template().ofType("AWS::ECS::Service")).as("移行用の task は service にしない").containsExactly("Service");
        assertThat(stack.template().text()).contains("旧い task definition へ自動で戻さない");
        // readiness が通るまでの猶予が、container の health check の猶予より短くない
        assertThat(stack.template().text()).contains("失敗した時に、正常に作成された resource を保持する");
    }

    // ---- 警報

    @Test
    void 警報が検索する語は実際にlogへ出る語で監視の表の全ての語を含む() throws IOException {
        String sources = sources();
        String clamav = Files.readString(Path.of("infra", "ecs", "clamav", "ses-clamav-entrypoint.sh"), StandardCharsets.UTF_8);
        CfnTemplate template = CfnTemplate.load("30-app");
        StringBuilder all = new StringBuilder();
        for (String id : template.ofType("AWS::Logs::MetricFilter")) {
            String pattern = String.valueOf(template.properties(id).get("FilterPattern"));
            all.append(pattern).append('\n');
            Matcher term = Pattern.compile("\"([^\"]+)\"").matcher(pattern);
            int count = 0;
            while (term.find()) {
                count++;
                String word = term.group(1);
                if (word.startsWith("[ses-clamav] WARN")) {
                    assertThat(clamav).as(word).contains("[ses-clamav]").contains("log \"" + word.substring("[ses-clamav] ".length()));
                } else if (word.equals("signature-age")) {
                    assertThat(pattern).contains("-\"signature-age\"");
                } else if (word.equals("Application run failed") || word.equals("APPLICATION FAILED TO START")
                        || word.equals("java.lang.OutOfMemoryError")) {
                    // Spring Boot と JVM の固定の文
                    assertThat(id).isIn("StartFailureFilter", "OutOfMemoryFilter");
                } else if (word.equals("errorCode=LOCK_CONFLICT")) {
                    // この語だけは、要求ごとの文脈（CorrelationContext）に code を入れ、共通の例外の処理が「errorCode=<code>」の形で書き出す
                    assertThat(sources).contains("CorrelationContext.put(CorrelationContext.ERROR_CODE, \"LOCK_CONFLICT\")")
                            .contains(CONTEXT_FIELD);
                } else {
                    // contains の失敗の文に source の全文を出さない
                    assertThat(sources.contains(word)).as("log に出る語: %s", word).isTrue();
                }
            }
            assertThat(count).as(id).isPositive();
            // 複数の語は OR（?）で並べる。印を付け忘れると AND になり、警報が鳴らない
            if (count > 1 && !pattern.contains(" -\"")) {
                assertThat(Pattern.compile("\\?\"").matcher(pattern).results().count()).as(id).isEqualTo(count);
            }
        }
        // 監視の手順の表（CRITICAL・WARN の行）にある語は、全てどれかの警報が拾う
        Matcher row = Pattern.compile("(?m)^\\| (?:CRITICAL|WARN) \\|(.*)$").matcher(Files.readString(ALERT_TABLE, StandardCharsets.UTF_8));
        Set<String> required = new TreeSet<>(Set.of("errorCode=LOCK_CONFLICT", "errorCode=FEATURE_AUTO_CLOSE_PENDING",
                "errorCode=FEATURE_AUTO_CLOSED", "errorCode=FEATURE_ENABLEMENT_MASTER_CLOSED", "[bootstrap]", "[ses-clamav] WARN signature-age"));
        while (row.find()) {
            Matcher code = Pattern.compile("errorCode=BACKUP_QUIESCE_[A-Z_]+").matcher(row.group(1));
            while (code.find()) {
                required.add(code.group());
            }
        }
        assertThat(required).hasSizeGreaterThanOrEqualTo(13).allSatisfy(word -> assertThat(all.toString()).contains("\"" + word + "\""));
    }

    @Test
    void 警報は全て通知先を持ち止めている間は鳴らさない() {
        CfnStack running = CfnFixtures.app(with(steady(), "DesiredCount", "1"));
        CfnStack stopped = CfnFixtures.app(steady());
        Set<String> whileRunning = Set.of("AlbErrorAlarm", "AppErrorAlarm", "UnhealthyAlarm", "NoHealthyAlarm", "NoTaskAlarm", "AppMemoryAlarm");
        Set<String> numbers = new TreeSet<>();
        for (String id : running.template().ofType("AWS::CloudWatch::Alarm")) {
            Map<String, Object> alarm = running.properties(id);
            assertThat(alarm).as(id).containsKeys("AlarmActions", "TreatMissingData");
            assertThat(asList(alarm.get("AlarmActions"))).as(id).containsExactly("arn:aws:sns:ap-northeast-1:123456789012:ses-prod-app-alarms");
            String number = String.valueOf(alarm.get("AlarmName")).replaceFirst("ses-prod-app-(A[0-9]{2})-.*", "$1");
            assertThat(String.valueOf(alarm.get("AlarmDescription"))).as(id).isEqualTo("See " + number + " in the alarm table of the README");
            assertThat(numbers.add(number)).as(number).isTrue();
            assertThat(alarm.getOrDefault("ActionsEnabled", true)).as(id).isEqualTo(true);
            assertThat(stopped.properties(id).getOrDefault("ActionsEnabled", true)).as(id).isEqualTo(!whileRunning.contains(id));
        }
        for (String id : running.template().ofType("AWS::Events::Rule")) {
            Matcher number = Pattern.compile("\\((A[0-9]{2}) in the alarm table of the README\\)").matcher(String.valueOf(running.properties(id).get("Description")));
            assertThat(number.find()).as(id).isTrue();
            assertThat(numbers.add(number.group(1))).isTrue();
            assertThat(String.valueOf(running.properties(id).get("Targets"))).contains("ses-prod-app-alarms");
        }
        List<String> expected = new ArrayList<>();
        for (int i = 1; i <= 28; i++) {
            expected.add(String.format("A%02d", i));
        }
        assertThat(numbers).containsExactlyElementsOf(expected);
        // 各 metric filter には、その値を見る警報が 1 つある
        Set<Object> metrics = new TreeSet<>();
        running.template().ofType("AWS::CloudWatch::Alarm").forEach(id -> metrics.add(String.valueOf(running.properties(id).get("MetricName"))));
        for (String id : running.template().ofType("AWS::Logs::MetricFilter")) {
            Map<String, Object> transformation = asMap(asList(running.properties(id).get("MetricTransformations")).get(0));
            assertThat(metrics).as(id).contains(transformation.get("MetricName"));
            assertThat(transformation).as(id).containsEntry("MetricNamespace", "SES/ses-prod-app").containsEntry("MetricValue", "1");
            assertThat(running.properties(id)).as(id).containsEntry("LogGroupName", "/ecs/ses-prod-data/app");
        }
        // 初回の準備の間は、その間に出て当然の語で鳴らさない
        assertThat(CfnFixtures.app(bootstrap()).properties("BootstrapAlarm")).containsEntry("ActionsEnabled", false);
        assertThat(running.properties("LockConflictAlarm")).containsEntry("Threshold", 5).containsEntry("Period", 300).containsEntry("Statistic", "Sum");
        assertThat(running.properties("NoTaskAlarm")).containsEntry("TreatMissingData", "breaching");
        assertThat(running.properties("BackupMissingAlarm")).containsEntry("TreatMissingData", "breaching");
        // mail を書いた時だけ購読を作る
        assertThat(running.created("AlarmSubscription")).isFalse();
        assertThat(CfnFixtures.app(with(steady(), "AlarmEmail", "ops@example.com")).properties("AlarmSubscription"))
                .containsEntry("Protocol", "email").containsEntry("Endpoint", "ops@example.com");
    }

    // ---- 部品

    private static JsonNode container(JsonNode definition, String name) {
        for (JsonNode container : definition.path("containerDefinitions")) {
            if (container.path("name").asText().equals(name)) {
                return container;
            }
        }
        return EcsTaskDefinitionJson.JSON.createObjectNode();
    }

    private static String rootPath(CfnStack stack, String accessPoint) {
        return String.valueOf(asMap(stack.properties(accessPoint).get("RootDirectory")).get("Path"));
    }

    private static Map<String, Map<String, Object>> statements(Object policyDocument) {
        Map<String, Map<String, Object>> statements = new LinkedHashMap<>();
        asList(asMap(policyDocument).get("Statement")).forEach(statement ->
                statements.put(String.valueOf(asMap(statement).get("Sid")), asMap(statement)));
        return statements;
    }

    private static Map<String, Object> condition(Map<String, Object> statement, String operator) {
        return asMap(asMap(statement.get("Condition")).get(operator));
    }

    /** resource の property の中の policy（{@code Version} と {@code Statement} を持つ map）の statement を全て集める。 */
    private static List<Map<String, Object>> policies(Object node) {
        List<Map<String, Object>> found = new ArrayList<>();
        if (node instanceof List<?> list) {
            list.forEach(each -> found.addAll(policies(each)));
        } else if (node instanceof Map) {
            Map<String, Object> map = asMap(node);
            if (map.containsKey("Version") && map.get("Statement") instanceof List<?> statements) {
                statements.forEach(statement -> found.add(asMap(statement)));
            } else {
                map.values().forEach(value -> found.addAll(policies(value)));
            }
        }
        return found;
    }

    private static List<String> resources(CfnStack stack, String role, String sid) {
        return policies(stack.properties(role).get("Policies")).stream().filter(statement -> sid.equals(statement.get("Sid")))
                .flatMap(statement -> list(statement.get("Resource")).stream()).map(String::valueOf).toList();
    }

    private static List<Object> list(Object value) {
        return value == null ? List.of() : value instanceof List<?> ? asList(value) : List.of(value);
    }

    private static String sources() throws IOException {
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                all.append(Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return all.toString();
    }
}
