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
import static com.ses.ops.cloudformation.CfnFixtures.emergency;
import static com.ses.ops.cloudformation.CfnFixtures.local;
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
                // 秘密は parameter に渡さない（外部カレンダーの client secret も Secrets Manager の枠に入れる）。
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
                "MailFrom", "a@example.com", "FreeeEnabled", "true", "FreeeClientId", "c", "FreeeRedirectUri", "https://ses.example.com/f",
                "CalendarGoogleEnabled", "true", "CalendarGoogleClientId", "g",
                "CalendarGoogleRedirectUri", "https://ses.example.com/integrations/calendar/google/callback",
                "CalendarMicrosoftEnabled", "true", "CalendarMicrosoftClientId", "m",
                "CalendarMicrosoftRedirectUri", "https://ses.example.com/integrations/calendar/microsoft/callback"))) {
            for (String resource : List.of("AppTaskDefinition", "MigratorTaskDefinition")) {
                JsonNode definition = EcsTaskDefinitionJson.render(CfnFixtures.app(parameters).properties(resource));
                for (JsonNode container : definition.path("containerDefinitions")) {
                    container.path("environment").forEach(entry -> {
                        String envName = entry.path("name").asText();
                        assertThat(envName).as("環境変数")
                                .doesNotMatch("(?i).*(SECRET|PASSWORD|PEPPER|HASH_KEY|ENCRYPTION_KEY|_KEYS_V[0-9]+)$");
                    });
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
        assertThat(empty).containsExactlyInAnyOrder("OidcSecret", "SmtpSecret", "FreeeSecret",
                "CalendarGoogleSecret", "CalendarMicrosoftSecret", "IntegrationTruststoreSecret");
        assertThat(generated).hasSize(18);
        assertThat(data.ofType("AWS::SecretsManager::Secret")).hasSize(25);
        // 使う時だけ作る物（既定では 1 つも作らない）
        CfnStack plain = CfnFixtures.data(Map.of());
        assertThat(data.ofType("AWS::SecretsManager::Secret").stream().filter(id -> !plain.created(id)).toList()).containsExactlyInAnyOrder(
                "ImportRowReferenceKeySecret", "IntegrationPublicIdKeySecret", "IntegrationCryptoKeySecret", "IntegrationPepperSecret",
                "IntegrationTruststoreSecret");
        // 保全の記録の DB の secret は、その stack の鍵で暗号化し、自動で作る
        CfnTemplate journal = CfnTemplate.load("15-hold-journal");
        assertThat(journal.ofType("AWS::SecretsManager::Secret")).containsExactly("JournalMigratorSecret", "JournalAppSecret").allSatisfy(id -> {
            assertThat(journal.properties(id)).containsEntry("KmsKeyId", Map.of("Fn::GetAtt", List.of("JournalKey", "Arn")))
                    .containsKey("GenerateSecretString").doesNotContainKeys("SecretString", "Condition");
            CloudFormationTemplateTest.walk(journal.properties(id).get("GenerateSecretString"), (function, argument) -> {
                throw new AssertionError(id + " の GenerateSecretString は固定の値だけにします: " + function);
            });
        });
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
                } else if (retained.contains(template.type(id)) || Set.of("UploadsAccessPoint", "PrivacyTrustAccessPoint", "IntegrationTrustAccessPoint").contains(id)) {
                    assertThat(policies).as(id).isEqualTo(retain);
                } else {
                    assertThat(policies).as(id).isEmpty();
                }
            });
        }
        for (String name : List.of("10-data", "15-hold-journal", "20-registry")) {
            CfnTemplate template = CfnTemplate.load(name);
            Set<String> expected = new TreeSet<>();
            template.resources().keySet().stream().filter(id -> template.resource(id).containsKey("DeletionPolicy"))
                    .forEach(id -> expected.add("LogicalResourceId/" + id));
            JsonNode policy = EcsTaskDefinitionJson.JSON.readTree(Files.readString(
                    CfnTemplate.DIRECTORY.resolve("stack-policy-" + name + ".json"), StandardCharsets.UTF_8));
            Set<String> denied = new TreeSet<>();
            Set<String> frozen = new TreeSet<>();
            for (JsonNode statement : policy.path("Statement")) {
                assertThat(statement.path("Principal").asText()).isEqualTo("*");
                if (statement.path("Effect").asText().equals("Deny")) {
                    boolean everything = statement.path("Action").asText().equals("Update:*");
                    if (!everything) {
                        assertThat(statement.path("Action").toString()).isEqualTo("[\"Update:Replace\",\"Update:Delete\"]");
                    }
                    statement.path("Resource").forEach(resource -> (everything ? frozen : denied).add(resource.asText()));
                } else {
                    assertThat(statement.path("Action").asText()).isEqualTo("Update:*");
                    assertThat(statement.path("Resource").asText()).isEqualTo("*");
                }
            }
            assertThat(denied).as(name).isEqualTo(expected);
            // 自動で作る秘密の値は、規則（長さ等）を変えるだけで作り直される（置換ではなく変更なので、上の拒否では止まらない）。鍵も同じく固める
            Set<String> expectedFrozen = new TreeSet<>();
            template.resources().keySet().stream().filter(id -> template.type(id).equals("AWS::KMS::Key")
                            || template.properties(id).containsKey("GenerateSecretString"))
                    .forEach(id -> expectedFrozen.add("LogicalResourceId/" + id));
            assertThat(frozen).as("%s の変更も拒む物", name).isEqualTo(expectedFrozen).hasSize(Map.of("10-data", 20, "15-hold-journal", 3, "20-registry", 0).get(name));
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
        replacing.put("IntegrationTrustAccessPoint", List.of("FileSystemId", "PosixUser", "RootDirectory"));
        replacing.put("BackupVault", List.of("BackupVaultName", "EncryptionKeyArn"));
        for (String id : data.ofType("AWS::SecretsManager::Secret")) {
            replacing.put(id, List.of("Name"));
        }
        for (String id : data.ofType("AWS::Logs::LogGroup")) {
            replacing.put(id, List.of("LogGroupName"));
        }
        notFromParameters(data, replacing);
        // 保全の記録の DB も同じ（stack の名前は記録の識別子にもなる）
        CfnTemplate journal = CfnTemplate.load("15-hold-journal");
        Map<String, List<String>> journalReplacing = new LinkedHashMap<>();
        journalReplacing.put("Db", replacing.get("Db"));
        journalReplacing.put("BackupVault", replacing.get("BackupVault"));
        journalReplacing.put("JournalKeyAlias", List.of("AliasName"));
        journal.ofType("AWS::SecretsManager::Secret").forEach(id -> journalReplacing.put(id, List.of("Name")));
        journal.ofType("AWS::Logs::LogGroup").forEach(id -> journalReplacing.put(id, List.of("LogGroupName")));
        notFromParameters(journal, journalReplacing);
        CfnTemplate registry = CfnTemplate.load("20-registry");
        assertThat(registry.section("Parameters")).isEmpty();
    }

    private static void notFromParameters(CfnTemplate template, Map<String, List<String>> replacing) {
        Set<String> parameters = template.section("Parameters").keySet();
        replacing.forEach((id, properties) -> properties.forEach(property -> {
            Object value = template.properties(id).get(property);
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
    }

    @Test
    void 保全の記録のDBは業務のDBと別の鍵と置き場所に置き暗号化し公開しない() {
        CfnStack journal = CfnFixtures.journal(Map.of());
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, Object> db = journal.properties("Db");
        Map<String, Object> business = data.properties("Db");

        assertThat(db).containsEntry("Engine", "mysql").containsEntry("EngineVersion", business.get("EngineVersion"))
                .containsEntry("AutoMinorVersionUpgrade", false).containsEntry("AllowMajorVersionUpgrade", false).containsEntry("StorageEncrypted", true)
                .containsEntry("PubliclyAccessible", false).containsEntry("MultiAZ", "true").containsEntry("DeletionProtection", true)
                .containsEntry("BackupRetentionPeriod", 35).containsEntry("ManageMasterUserPassword", true).containsEntry("CopyTagsToSnapshot", true)
                .containsEntry("DeleteAutomatedBackups", false).containsEntry("EnableCloudwatchLogsExports", List.of("error"))
                .containsEntry("EnablePerformanceInsights", false).containsEntry("CACertificateIdentifier", business.get("CACertificateIdentifier"))
                .containsEntry("Port", "3306").doesNotContainKeys("DBName", "MasterUserPassword", "DBSnapshotIdentifier", "SourceDBInstanceIdentifier");
        // 業務の DB とは別の instance・鍵・backup の置き場所（業務の DB と一緒に巻き戻らない）
        Object key = journal.resolve(Map.of("Fn::GetAtt", List.of("JournalKey", "Arn")));
        assertThat(db).containsEntry("KmsKeyId", key).containsEntry("MasterUserSecret", Map.of("KmsKeyId", key));
        assertThat(key).isNotEqualTo(business.get("KmsKeyId"));
        assertThat(db.get("DBInstanceIdentifier")).isEqualTo("ses-prod-journal-db").isNotEqualTo(business.get("DBInstanceIdentifier"));
        assertThat(journal.properties("BackupVault")).containsEntry("EncryptionKeyArn", key)
                .doesNotContainEntry("BackupVaultName", data.properties("BackupVault").get("BackupVaultName"));
        assertThat(asList(asMap(journal.properties("BackupPlan").get("BackupPlan")).get("BackupPlanRule"))).hasSize(1)
                .allSatisfy(rule -> assertThat(asMap(rule)).containsEntry("Lifecycle", Map.of("DeleteAfterDays", 35)));
        assertThat(asMap(journal.properties("BackupSelection").get("BackupSelection")).get("Resources"))
                .isEqualTo(List.of("arn:aws:rds:ap-northeast-1:123456789012:db:ses-prod-journal-db"));
        // master の secret は RDS が管理し、stack ごとに別
        assertThat(String.valueOf(journal.exports().get("ses-prod-journal-DbMasterSecretArn"))).contains(":secret:rds!")
                .isNotEqualTo(String.valueOf(data.exports().get("ses-prod-data-DbMasterSecretArn")));
        // 入口は 30-app が足す物だけ。外へは出ない
        assertThat(journal.properties("DbSecurityGroup")).doesNotContainKey("SecurityGroupIngress");
        assertThat(journal.properties("DbErrorLogGroup")).containsEntry("LogGroupName", "/aws/rds/instance/ses-prod-journal-db/error");
        assertThat(journal.exports()).containsEntry("ses-prod-journal-JournalId", "ses-prod-journal").containsEntry("ses-prod-journal-DbSchemaName", "privacy_journal");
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
            CfnStack data = CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", writer,
                    "TrustDocumentWriterSecurityGroupId", writer.isEmpty() ? "" : "sg-0123456789abcdef0"));
            assertThat(data.ruleViolations()).isEmpty();
            assertThat(data.created("FileSystemFromTrustWriter")).isEqualTo(!writer.isEmpty());
            if (!writer.isEmpty()) {
                assertThat(data.properties("FileSystemFromTrustWriter")).containsEntry("SourceSecurityGroupId", "sg-0123456789abcdef0")
                        .containsEntry("FromPort", 2049).containsEntry("ToPort", 2049);
                // 口だけ（role だけ・security group だけ）の組は、届かないか届きすぎるため拒む
                assertThat(CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", writer)).ruleViolations()).hasSize(1);
                assertThat(CfnFixtures.data(Map.of("TrustDocumentWriterSecurityGroupId", "sg-0123456789abcdef0")).ruleViolations()).hasSize(1);
            }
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
            // 補助の拒否。AWS が判定すると書いている条件ではないため、template も手順書も「管理者でも mount できない」とは書かない
            List<Object> roles = new ArrayList<>(List.of(data.resolve(Map.of("Fn::GetAtt", List.of("AppTaskRole", "Arn")))));
            if (!writer.isEmpty()) {
                roles.add(writer);
            }
            assertThat(asMap(asMap(statements.get("DenyOtherRoles").get("Condition")).get("ArnNotEquals"))).isEqualTo(Map.of("aws:PrincipalArn", roles));
            assertThat(data.template().text()).doesNotContain("管理者の権限を持っていても");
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
        assertThat(data.template().text()).contains("指定した時だけ信頼文書を書く担当者の端末だけ");
        // task role に他の権限は無い
        assertThat(data.template().properties("AppTaskRole")).doesNotContainKeys("Policies", "ManagedPolicyArns");
        assertThat(data.template().ofType("AWS::IAM::Policy")).containsExactlyInAnyOrder("AppTaskRoleFilePolicy", "OpsTaskRoleFilePolicy");
        assertThat(data.created("OpsTaskRoleFilePolicy")).isFalse();
        for (String id : List.of("UploadsAccessPoint", "PrivacyTrustAccessPoint", "PrivacyTrustWriterAccessPoint", "IntegrationTrustAccessPoint",
                "IntegrationTrustWriterAccessPoint")) {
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

    /** 使う時だけの file の口: 外部システムの証明書（app は読むだけ）と、点検用の task（uploads だけを読み書き）。 */
    @Test
    void 追加の機能のfileの口はappが読むだけで点検用のtaskはuploadsだけに書ける() {
        String writer = "arn:aws:iam::123456789012:role/partner-writer";
        CfnStack data = CfnFixtures.data(Map.of("EnablePartnerIntegration", "true", "EnableOperationsTask", "true",
                "IntegrationTrustWriterRoleArn", writer, "IntegrationTrustWriterSecurityGroupId", "sg-0123456789abcdef1"));
        assertThat(data.ruleViolations()).isEmpty();
        Object uploads = data.resolve(Map.of("Fn::GetAtt", List.of("UploadsAccessPoint", "Arn")));
        Object trust = data.resolve(Map.of("Fn::GetAtt", List.of("PrivacyTrustAccessPoint", "Arn")));
        Object partner = data.resolve(Map.of("Fn::GetAtt", List.of("IntegrationTrustAccessPoint", "Arn")));
        Map<String, Map<String, Object>> app = statements(data.properties("AppTaskRoleFilePolicy").get("PolicyDocument"));
        assertThat(condition(app.get("MountUploadsAndTrustDocuments"), "StringEquals"))
                .isEqualTo(Map.of("elasticfilesystem:AccessPointArn", List.of(uploads, trust, partner)));
        assertThat(condition(app.get("WriteUploads"), "StringEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", uploads));
        Map<String, Map<String, Object>> ops = statements(data.properties("OpsTaskRoleFilePolicy").get("PolicyDocument"));
        assertThat(ops.keySet()).containsExactly("MountAndWriteUploads", "DenyOutsideUploads");
        assertThat(asList(ops.get("MountAndWriteUploads").get("Action"))).containsExactly("elasticfilesystem:ClientMount", "elasticfilesystem:ClientWrite");
        assertThat(condition(ops.get("MountAndWriteUploads"), "StringEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", uploads));
        assertThat(condition(ops.get("MountAndWriteUploads"), "Bool")).isEqualTo(Map.of("aws:SecureTransport", "true"));
        assertThat(ops.get("DenyOutsideUploads")).containsEntry("Effect", "Deny");
        assertThat(condition(ops.get("DenyOutsideUploads"), "StringNotEquals")).isEqualTo(Map.of("elasticfilesystem:AccessPointArn", uploads));
        assertThat(data.properties("OpsTaskRole")).doesNotContainKeys("Policies", "ManagedPolicyArns");
        Map<String, Map<String, Object>> fileSystem = statements(data.properties("FileSystem").get("FileSystemPolicy"));
        assertThat(asMap(asMap(fileSystem.get("DenyOtherRoles").get("Condition")).get("ArnNotEquals"))).isEqualTo(Map.of("aws:PrincipalArn",
                List.of(data.resolve(Map.of("Fn::GetAtt", List.of("AppTaskRole", "Arn"))), writer,
                        data.resolve(Map.of("Fn::GetAtt", List.of("OpsTaskRole", "Arn"))))));
        // 書く担当者の口は、証明書の directory と同じ所を指し、uploads・信頼文書の directory とは重ならない
        assertThat(rootPath(data, "IntegrationTrustWriterAccessPoint")).isEqualTo(rootPath(data, "IntegrationTrustAccessPoint"));
        for (String other : List.of("UploadsAccessPoint", "PrivacyTrustAccessPoint")) {
            assertThat(rootPath(data, other) + "/").doesNotStartWith(rootPath(data, "IntegrationTrustAccessPoint") + "/");
            assertThat(rootPath(data, "IntegrationTrustAccessPoint") + "/").doesNotStartWith(rootPath(data, other) + "/");
        }
        assertThat(data.properties("FileSystemFromIntegrationTrustWriter")).containsEntry("SourceSecurityGroupId", "sg-0123456789abcdef1")
                .containsEntry("FromPort", 2049).containsEntry("ToPort", 2049);
        // 口だけ（role だけ・security group だけ）の組は拒む
        assertThat(CfnFixtures.data(Map.of("EnablePartnerIntegration", "true", "IntegrationTrustWriterRoleArn", writer)).ruleViolations()).isNotEmpty();
        assertThat(CfnFixtures.data(Map.of("EnablePartnerIntegration", "true", "IntegrationTrustWriterSecurityGroupId", "sg-0123456789abcdef1"))
                .ruleViolations()).isNotEmpty();
        // 使わない時は 1 つも作らない
        CfnStack plain = CfnFixtures.data(Map.of());
        for (String id : List.of("OpsTaskRole", "OpsTaskRoleFilePolicy", "IntegrationTrustAccessPoint", "IntegrationTrustWriterAccessPoint",
                "FileSystemFromIntegrationTrustWriter")) {
            assertThat(plain.created(id)).as(id).isFalse();
        }
        assertThat(asMap(asMap(statements(plain.properties("FileSystem").get("FileSystemPolicy")).get("DenyOtherRoles").get("Condition"))
                .get("ArnNotEquals"))).isEqualTo(Map.of("aws:PrincipalArn", List.of(plain.resolve(Map.of("Fn::GetAtt", List.of("AppTaskRole", "Arn"))))));
    }

    /**
     * DB と file を戻す時だけの値（戻す手順書 {@code infra/aws/restore.md}）。file を補う端末は、指定した間だけ EFS に届き、補助の拒否の例外に
     * なる（他の拒否はそのまま）。DB の印は、指定した時だけ DB のタグになり、作り直しになる property も出力も変えない。
     */
    @Test
    void 戻す時だけの値は指定した間だけfileを補う端末を通しDBにはタグだけを付ける() {
        String worker = "arn:aws:iam::123456789012:role/file-restore";
        CfnStack data = CfnFixtures.data(Map.of("FileRestoreRoleArn", worker, "FileRestoreSecurityGroupId", "sg-0123456789abcdef2"));
        assertThat(data.ruleViolations()).isEmpty();
        assertThat(data.properties("FileSystemFromFileRestoreWorker"))
                .containsEntry("GroupId", data.resolve(Map.of("Fn::GetAtt", List.of("FileSystemSecurityGroup", "GroupId"))))
                .containsEntry("SourceSecurityGroupId", "sg-0123456789abcdef2").containsEntry("FromPort", 2049).containsEntry("ToPort", 2049);
        Map<String, Map<String, Object>> fileSystem = statements(data.properties("FileSystem").get("FileSystemPolicy"));
        assertThat(asMap(asMap(fileSystem.get("DenyOtherRoles").get("Condition")).get("ArnNotEquals"))).isEqualTo(Map.of("aws:PrincipalArn",
                List.of(data.resolve(Map.of("Fn::GetAtt", List.of("AppTaskRole", "Arn"))), worker)));
        // 補う端末にも、TLS の無い通信・access point を経ない mount・root の権限を許す例外は無い
        assertThat(fileSystem.keySet()).containsExactlyInAnyOrder("DenyWithoutTls", "DenyWithoutAccessPoint", "DenyRootAccess", "DenyOtherRoles");
        // 片方だけの組と、信頼文書や証明書の file を書く担当者と同じ role・security group の組は拒む
        assertThat(CfnFixtures.data(Map.of("FileRestoreRoleArn", worker)).ruleViolations()).hasSize(1);
        assertThat(CfnFixtures.data(Map.of("FileRestoreSecurityGroupId", "sg-0123456789abcdef2")).ruleViolations()).hasSize(1);
        assertThat(CfnFixtures.data(Map.of("FileRestoreRoleArn", worker, "FileRestoreSecurityGroupId", "sg-0123456789abcdef2",
                "TrustDocumentWriterRoleArn", worker, "TrustDocumentWriterSecurityGroupId", "sg-0123456789abcdef0")).ruleViolations()).hasSize(1);
        assertThat(CfnFixtures.data(Map.of("FileRestoreRoleArn", worker, "FileRestoreSecurityGroupId", "sg-0123456789abcdef1",
                "EnablePartnerIntegration", "true", "IntegrationTrustWriterRoleArn", "arn:aws:iam::123456789012:role/partner-writer",
                "IntegrationTrustWriterSecurityGroupId", "sg-0123456789abcdef1")).ruleViolations()).hasSize(1);
        // 既定では作らず、DB にもタグを付けない
        CfnStack plain = CfnFixtures.data(Map.of());
        assertThat(plain.created("FileSystemFromFileRestoreWorker")).isFalse();
        assertThat(plain.properties("Db")).doesNotContainKey("Tags");
        // 印は DB のタグだけ。作り直しになる property（名前・鍵等）と出力は変わらない
        CfnStack marked = CfnFixtures.data(Map.of("DbRestoreMark", "20261208"));
        assertThat(marked.properties("Db")).containsEntry("Tags", List.of(Map.of("Key", "ses-db-restore-mark", "Value", "20261208")));
        Map<String, Object> after = new LinkedHashMap<>(marked.properties("Db"));
        after.remove("Tags");
        assertThat(after).isEqualTo(plain.properties("Db"));
        assertThat(marked.exports()).isEqualTo(plain.exports());
        Map<String, Object> mark = asMap(CfnTemplate.load("10-data").section("Parameters").get("DbRestoreMark"));
        assertThat(CfnStack.parameterProblem(mark, "20261208-back")).isNull();
        for (String wrong : List.of("-20261208", "R20261208", "2026 1208", "a".repeat(41))) {
            assertThat(CfnStack.parameterProblem(mark, wrong)).as(wrong).isNotNull();
        }
    }

    @Test
    void backupはfileだけを1時間ごとに取り35日残す() {
        CfnStack data = CfnFixtures.data(Map.of());
        List<Object> rules = asList(asMap(data.properties("BackupPlan").get("BackupPlan")).get("BackupPlanRule"));

        // 時間帯の重なる規則を足さない（重なると、AWS Backup は片方だけを取り、1 時間ごとの backup が欠ける）
        assertThat(rules).hasSize(1).allSatisfy(rule -> {
            assertThat(asMap(rule)).containsEntry("Lifecycle", Map.of("DeleteAfterDays", 35));
            assertThat(asMap(rule).get("TargetBackupVault")).isEqualTo("ses-prod-data-files");
        });
        assertThat(rules).extracting(rule -> asMap(rule).get("ScheduleExpression")).containsExactly("cron(0 * * * ? *)");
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
        List<String> actual = new ArrayList<>();
        CfnStack data = CfnFixtures.data(Map.of());
        CfnStack app = CfnFixtures.app(with(steady(), "ClientCidr2", "203.0.113.20/32", "ClientCidr3", "203.0.113.30/32",
                "MetricsScraperCidr", "198.51.100.8/32", "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com",
                "ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "3128"));
        collectRules(List.of(data, app), actual);
        assertThat(actual).containsExactlyInAnyOrder(
                "AlbSecurityGroup <- 443 0.0.0.0/0", "AlbSecurityGroup <- 80 0.0.0.0/0", "AlbSecurityGroup <- 443 203.0.113.20/32",
                "AlbSecurityGroup <- 80 203.0.113.20/32", "AlbSecurityGroup <- 443 203.0.113.30/32", "AlbSecurityGroup <- 80 203.0.113.30/32",
                "AlbSecurityGroup <- 443 198.51.100.8/32",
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
        // 範囲が空なら（規則の検査をすり抜けても）、入口は開かない
        for (Map<String, String> empty : List.of(with(bootstrap(), "BootstrapClientCidr", ""), with(steady(), "ClientCidr", ""))) {
            assertThat(asList(CfnFixtures.app(empty).properties("AlbSecurityGroup").get("SecurityGroupIngress"))).isEmpty();
        }
        // 初回の準備の間は、Steady 用の範囲や計測の送信元に何が書いてあっても、作業する端末からしか入れない
        assertThat(asList(CfnFixtures.app(with(bootstrap(), "ClientCidr", "0.0.0.0/0", "ClientCidr2", "10.0.0.0/8", "ClientCidr3", "192.0.2.0/24",
                "MetricsScraperCidr", "198.51.100.8/32")).properties("AlbSecurityGroup").get("SecurityGroupIngress")))
                .extracting(rule -> asMap(rule).get("FromPort") + " " + asMap(rule).get("CidrIp")).containsExactly("443 203.0.113.10/32", "80 203.0.113.10/32");
    }

    /** 同じ許可を 2 回書くと、EC2 が重複として作成・更新を拒む。port や範囲が重なる組でも、書くのは 1 回だけ（か、先に Rules が拒む）。 */
    @Test
    void 同じ通信の許可を2回書かない() {
        String[][] combinations = {
                {"MetricsScraperCidr", "203.0.113.40/32", "ClientCidr", "203.0.113.40/32"},
                {"MetricsScraperCidr", "203.0.113.40/32", "ClientCidr2", "203.0.113.40/32"},
                {"MetricsScraperCidr", "203.0.113.40/32", "ClientCidr3", "203.0.113.40/32"},
                {"ClientCidr", "203.0.113.40/32", "ClientCidr2", "203.0.113.40/32"},
                {"ClientCidr", "203.0.113.40/32", "ClientCidr3", "203.0.113.40/32"},
                {"ClientCidr2", "203.0.113.40/32", "ClientCidr3", "203.0.113.40/32"},
                {"ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "443"},
                {"MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com", "SmtpPort", "443"},
                {"MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com", "SmtpPort", "3128",
                        "ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "3128"},
                {"MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com", "SmtpPort", "443",
                        "ClamavProxyServer", "proxy.example.com", "ClamavProxyPort", "443"},
                // 外部システムの範囲が、利用者・計測の範囲と同じ時（その範囲は既に 443 が開いている）
                {"EnablePartnerInbound", "true", "PartnerCidr", "0.0.0.0/0"},
                {"EnablePartnerInbound", "true", "PartnerCidr", "203.0.113.64/28", "PartnerCidr2", "198.51.100.8/32", "MetricsScraperCidr", "198.51.100.8/32"},
                {"EnablePartnerInbound", "true", "PartnerCidr", "203.0.113.64/28", "PartnerCidr3", "203.0.113.40/32", "ClientCidr2", "203.0.113.40/32"},
                // 点検用の task の mail の port が 443 の時
                {"EnableOperationsTask", "true", "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com", "SmtpPort", "443"}};
        List<String> duplicated = new ArrayList<>();
        for (String[] combination : combinations) {
            CfnStack app = CfnFixtures.app(with(steady(), combination));
            List<String> rules = new ArrayList<>();
            collectRules(List.of(CfnFixtures.dataFor(with(steady(), combination)), app), rules);
            if (app.ruleViolations().isEmpty() && new TreeSet<>(rules).size() != rules.size()) {
                duplicated.add(String.join(" ", combination));
            }
            // 使う port と送信元は、重なっていても必ず 1 回は開いている
            assertThat(rules).contains("AppSecurityGroup -> 443 0.0.0.0/0");
        }
        assertThat(duplicated).as("同じ許可を 2 回書く組").isEmpty();
        // 計測の server と利用者が同じ送信元（社内の 1 つの出口）なのは正しい組で、拒まない
        assertThat(CfnFixtures.app(with(steady(), "MetricsScraperCidr", "203.0.113.40/32", "ClientCidr", "203.0.113.40/32")).ruleViolations()).isEmpty();
        assertThat(CfnFixtures.app(with(steady(), "ClientCidr", "203.0.113.40/32", "ClientCidr2", "203.0.113.40/32")).ruleViolations()).hasSize(1);
    }

    /** 作られる security group の規則（保全の記録の DB の security group は、名前の前に Journal を付ける）。 */
    private static void collectRules(List<CfnStack> stacks, List<String> actual) {
        Map<Object, String> groups = new LinkedHashMap<>();
        for (CfnStack stack : stacks) {
            stack.template().ofType("AWS::EC2::SecurityGroup").stream().filter(stack::created)
                    .forEach(id -> groups.put(stack.resolve(Map.of("Ref", id)), label(stack, id)));
        }
        for (CfnStack stack : stacks) {
            for (String id : stack.template().ofType("AWS::EC2::SecurityGroup").stream().filter(stack::created).toList()) {
                Map<String, Object> group = stack.properties(id);
                for (String direction : List.of("SecurityGroupIngress", "SecurityGroupEgress")) {
                    Object rules = group.get(direction);
                    if (rules != null) {
                        asList(rules).forEach(rule -> rule(actual, label(stack, id), direction, asMap(rule), groups));
                    }
                }
                assertThat(group).as("%s: 書かないと全て許す", id).containsKey("SecurityGroupEgress");
            }
            for (String type : List.of("SecurityGroupIngress", "SecurityGroupEgress")) {
                for (String id : stack.template().ofType("AWS::EC2::" + type).stream().filter(stack::created).toList()) {
                    Map<String, Object> rule = stack.properties(id);
                    rule(actual, groups.get(rule.get("GroupId")), type, rule, groups);
                }
            }
        }
    }

    private static String label(CfnStack stack, String id) {
        return stack.template().name().equals("15-hold-journal") ? "Journal" + id : id;
    }

    /** 追加の機能と準備の作業の通信の許可。使わない時は 1 つも足さない。 */
    @Test
    void 追加の機能と準備の作業の通信の許可は許可表の物だけで使わない時は1つも足さない() {
        Map<String, String> mail = with(steady(), "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "a@example.com");
        Map<String, String> all = CfnFixtures.everything(mail);
        CfnStack app = CfnFixtures.app(all);
        assertThat(app.ruleViolations()).isEmpty();
        List<String> actual = new ArrayList<>();
        collectRules(List.of(CfnFixtures.dataFor(all), CfnFixtures.journal(Map.of()), app), actual);
        List<String> plain = new ArrayList<>();
        collectRules(List.of(CfnFixtures.data(Map.of()), CfnFixtures.app(mail)), plain);
        plain.forEach(actual::remove);
        assertThat(actual).containsExactlyInAnyOrder(
                "AlbSecurityGroup <- 443 203.0.113.64/28", "AlbSecurityGroup <- 443 198.51.100.32/28",
                "AppSecurityGroup -> 3306 JournalDbSecurityGroup",
                // 保全の記録の DB: app と、その DB の移行用の task だけ（DB の管理者の task も同じ security group）
                "JournalJobSecurityGroup -> 443 0.0.0.0/0", "JournalJobSecurityGroup -> 3306 JournalDbSecurityGroup",
                "JournalDbSecurityGroup <- 3306 AppSecurityGroup", "JournalDbSecurityGroup <- 3306 JournalJobSecurityGroup",
                "JournalDbSecurityGroup -> all 127.0.0.1/32");
        // DB の管理者の task は、移行用の task と同じ security group（DB の 3306 と AWS の API の 443 だけ）
        assertThat(String.valueOf(asMap(app.outputs().get("MigratorNetworkConfiguration")).get("Value")))
                .contains(String.valueOf(app.resolve(Map.of("Fn::GetAtt", List.of("JobSecurityGroup", "GroupId")))));
        // 点検用の task は、app と同じ subnet・security group（network の確認が、app と同じ経路で届くかを確かめる）。自分の security group も規則も持たない
        assertThat(String.valueOf(asMap(app.outputs().get("OpsNetworkConfiguration")).get("Value")))
                .isEqualTo("awsvpcConfiguration={subnets=[" + CfnFixtures.APP_A + "," + CfnFixtures.APP_B + "],securityGroups=["
                        + app.resolve(Map.of("Fn::GetAtt", List.of("AppSecurityGroup", "GroupId"))) + "],assignPublicIp=DISABLED}");
        assertThat(String.valueOf(app.properties("Service").get("NetworkConfiguration")))
                .contains(String.valueOf(app.resolve(Map.of("Fn::GetAtt", List.of("AppSecurityGroup", "GroupId")))));
        // 既定では、security group も規則も 1 つも増えない
        CfnStack plainApp = CfnFixtures.app(steady());
        assertThat(plainApp.template().resources().keySet().stream().filter(plainApp::created)
                .filter(id -> plainApp.template().type(id).startsWith("AWS::EC2::SecurityGroup")).toList())
                .containsExactlyInAnyOrder("AlbSecurityGroup", "AlbToApp", "AppSecurityGroup", "JobSecurityGroup", "DbFromApp", "DbFromJob", "FileSystemFromApp");
    }

    private static void rule(List<String> actual, String group, String direction, Map<String, Object> rule, Map<Object, String> groups) {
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
        actual.add(group + (direction.endsWith("Ingress") ? " <- " : " -> ") + port + " " + peer);
    }

    // ---- (d) IAM

    /** {@code *} を使ってよい所（理由は template の comment に書いてある）。 */
    private static final Set<String> WILDCARD_RESOURCES = Set.of(
            // 鍵の policy の * は、その鍵だけを指す
            "10-data DataKey EnableIamPolicies", "10-data SecretsKey EnableIamPolicies",
            "30-app TopicKey EnableIamPolicies", "30-app TopicKey AllowNotifications", "30-app TopicKey AllowEventRules",
            // GetAuthorizationToken は repository を指定できない
            "30-app AppExecutionRole RegistryLogin", "30-app MigratorExecutionRole RegistryLogin", "30-app AdminExecutionRole RegistryLogin",
            "30-app OpsExecutionRole RegistryLogin", "30-app JournalMigratorExecutionRole RegistryLogin", "30-app JournalAdminExecutionRole RegistryLogin",
            "15-hold-journal JournalKey EnableIamPolicies");

    @Test
    void IAMのstarは許可表の所だけでservice全体の権限を渡さない() {
        Set<String> wildcard = new TreeSet<>();
        Map<String, String> all = CfnFixtures.everything(steady());
        for (CfnStack stack : List.of(CfnFixtures.data(Map.of("TrustDocumentWriterRoleArn", "arn:aws:iam::123456789012:role/trust-writer")),
                CfnFixtures.dataFor(all), CfnFixtures.journal(Map.of()), CfnFixtures.app(steady()), CfnFixtures.app(bootstrap()), CfnFixtures.app(all))) {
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
        Map<String, Map<String, Object>> topicKey = statements(CfnFixtures.app(steady()).properties("TopicKey").get("KeyPolicy"));
        assertThat(condition(topicKey.get("AllowNotifications"), "StringEquals")).isEqualTo(Map.of("aws:SourceAccount", "123456789012"));
        assertThat(asMap(topicKey.get("AllowEventRules").get("Principal"))).isEqualTo(Map.of("Service", "events.amazonaws.com"));
        // 管理 policy は AWS Backup の物だけ（保全の記録の DB には、戻す権限を渡さない）
        List<String> managed = new ArrayList<>();
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            template.ofType("AWS::IAM::Role").forEach(id -> list(template.properties(id).get("ManagedPolicyArns"))
                    .forEach(arn -> managed.add(id + " " + asMap(arn).get("Fn::Sub"))));
        }
        assertThat(managed).containsExactly(
                "BackupRole arn:${AWS::Partition}:iam::aws:policy/service-role/AWSBackupServiceRolePolicyForBackup",
                "BackupRole arn:${AWS::Partition}:iam::aws:policy/service-role/AWSBackupServiceRolePolicyForRestores",
                "BackupRole arn:${AWS::Partition}:iam::aws:policy/service-role/AWSBackupServiceRolePolicyForBackup");
        // role を引き受けられるのは AWS の service だけで、他の account の task からは使えない
        for (CfnStack stack : List.of(CfnFixtures.dataFor(all), CfnFixtures.journal(Map.of()), CfnFixtures.app(all))) {
            for (String id : stack.template().ofType("AWS::IAM::Role")) {
                Map<String, Object> trust = asMap(asList(asMap(stack.properties(id).get("AssumeRolePolicyDocument")).get("Statement")).get(0));
                assertThat(asMap(trust.get("Principal")).get("Service")).as(id).isIn("ecs-tasks.amazonaws.com", "backup.amazonaws.com");
                // ECS は aws:SourceAccount を渡す。AWS Backup は渡すと文書に書かれていないため、条件を付けない（渡されないと 10-data が作れない）
                assertThat(trust.get("Condition") == null ? Map.of() : condition(trust, "StringEquals")).as(id)
                        .isEqualTo(id.equals("BackupRole") ? Map.of() : Map.of("aws:SourceAccount", "123456789012"));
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
        // 外部カレンダーの client secret は、有効な provider の分だけ読める（既定の無効では読めない）。
        // token の暗号鍵は、どちらか一方でも有効なら読める。
        assertThat(resources(CfnFixtures.app(steady()), "AppExecutionRole", "ReadSecrets"))
                .noneMatch(arn -> arn.contains("/calendar-") || arn.contains("CALENDAR_TOKEN_ENCRYPTION_KEY"));
        assertThat(resources(CfnFixtures.app(with(steady(), "CalendarGoogleEnabled", "true", "CalendarGoogleClientId", "g",
                "CalendarGoogleRedirectUri", "https://ses.example.com/g")), "AppExecutionRole", "ReadSecrets"))
                .contains(secret + "calendar-google-Ab12Cd", secret + "app/CALENDAR_TOKEN_ENCRYPTION_KEY-Ab12Cd")
                .noneMatch(arn -> arn.contains("/calendar-microsoft-"));
        assertThat(resources(CfnFixtures.app(with(steady(), "CalendarMicrosoftEnabled", "true", "CalendarMicrosoftClientId", "m",
                "CalendarMicrosoftRedirectUri", "https://ses.example.com/m")), "AppExecutionRole", "ReadSecrets"))
                .contains(secret + "calendar-microsoft-Ab12Cd", secret + "app/CALENDAR_TOKEN_ENCRYPTION_KEY-Ab12Cd")
                .noneMatch(arn -> arn.contains("/calendar-google-"));
        // LOCAL の方式では、app は IdP の client の secret を読まない（task definition が参照しない物は読めない）
        for (Map<String, String> parameters : List.of(local(bootstrap()), local(steady()))) {
            CfnStack stack = CfnFixtures.app(parameters);
            Set<String> referenced = new TreeSet<>();
            EcsTaskDefinitionJson.render(stack.properties("AppTaskDefinition")).path("containerDefinitions").get(0).path("secrets")
                    .forEach(entry -> referenced.add(entry.path("valueFrom").asText().replaceFirst(":[^:]+::$", "")));
            assertThat(new TreeSet<>(resources(stack, "AppExecutionRole", "ReadSecrets"))).isEqualTo(referenced).noneMatch(arn -> arn.contains("/oidc-"));
        }
        assertThat(resources(CfnFixtures.app(steady()), "AppExecutionRole", "ReadSecrets")).contains(secret + "oidc-Ab12Cd");
    }

    /** 6 つの task は、それぞれ別の execution role で、自分の task definition が参照する secret だけを読む。master の secret は 2 つの Admin だけ。 */
    @Test
    void 準備と点検と保全の記録のtaskのroleはそれぞれのsecretだけを読みmasterはAdminだけが読める() {
        Map<String, String> roles = new LinkedHashMap<>();
        roles.put("AppExecutionRole", "AppTaskDefinition");
        roles.put("MigratorExecutionRole", "MigratorTaskDefinition");
        roles.put("AdminExecutionRole", "MigratorAdminTaskDefinition");
        roles.put("OpsExecutionRole", "MigratorOpsTaskDefinition");
        roles.put("JournalMigratorExecutionRole", "JournalMigratorTaskDefinition");
        roles.put("JournalAdminExecutionRole", "JournalAdminTaskDefinition");
        String businessMaster = String.valueOf(CfnFixtures.data(Map.of()).exports().get("ses-prod-data-DbMasterSecretArn"));
        String journalMaster = String.valueOf(CfnFixtures.journal(Map.of()).exports().get("ses-prod-journal-DbMasterSecretArn"));
        for (String rotate : List.of("none", "app", "migrator")) {
            Map<String, String> parameters = with(CfnFixtures.everything(steady()), "DatabaseAdminRotate", rotate);
            CfnStack stack = CfnFixtures.app(parameters);
            assertThat(stack.ruleViolations()).isEmpty();
            Set<String> executionRoles = new TreeSet<>();
            roles.forEach((role, taskDefinition) -> {
                JsonNode definition = EcsTaskDefinitionJson.render(stack.properties(taskDefinition));
                assertThat(definition.path("executionRoleArn").asText()).as(taskDefinition)
                        .isEqualTo(stack.resolve(Map.of("Fn::GetAtt", List.of(role, "Arn"))));
                executionRoles.add(definition.path("executionRoleArn").asText());
                Set<String> referenced = new TreeSet<>();
                definition.path("containerDefinitions").get(0).path("secrets").forEach(entry -> {
                    String reference = entry.path("valueFrom").asText();
                    // 版の ID を指さない。版の label は、替える方の password の AWSPENDING だけ
                    boolean pending = role.equals("AdminExecutionRole") && (rotate.equals("app") && entry.path("name").asText().equals("APP_DB_PASSWORD")
                            || rotate.equals("migrator") && entry.path("name").asText().equals("MIGRATOR_DB_PASSWORD"));
                    assertThat(reference).as("%s %s", taskDefinition, entry.path("name").asText()).endsWith(pending ? ":password:AWSPENDING:" : "::");
                    referenced.add(reference.replaceFirst(":[^:]+:[^:]*:$", ""));
                });
                assertThat(new TreeSet<>(resources(stack, role, "ReadSecrets"))).as(role).isEqualTo(referenced);
                assertThat(referenced.contains(businessMaster)).as("%s が業務の DB の master を読む", role).isEqualTo(role.equals("AdminExecutionRole"));
                assertThat(referenced.contains(journalMaster)).as("%s が保全の記録の DB の master を読む", role).isEqualTo(role.equals("JournalAdminExecutionRole"));
                assertThat(referenced.stream().filter(arn -> arn.contains(":secret:rds!")).count()).as(role)
                        .isEqualTo(role.endsWith("AdminExecutionRole") ? 1 : 0);
                assertThat(resources(stack, role, "PullImages")).as(role).hasSize(role.equals("AppExecutionRole") ? 2 : 1);
                assertThat(resources(stack, role, "WriteLog")).as(role).containsExactly("arn:aws:logs:ap-northeast-1:123456789012:log-group:"
                        + Map.of("AppExecutionRole", "/ecs/ses-prod-data/app", "JournalMigratorExecutionRole", "/ecs/ses-prod-journal/migrator",
                        "JournalAdminExecutionRole", "/ecs/ses-prod-journal/migrator").getOrDefault(role, "/ecs/ses-prod-data/migrator") + ":*");
            });
            assertThat(executionRoles).hasSize(6);
        }
        // 点検用の task だけが task role（10-data の点検用の role）を持つ
        Map<String, String> all = CfnFixtures.everything(steady());
        CfnStack stack = CfnFixtures.app(all);
        assertThat(EcsTaskDefinitionJson.render(stack.properties("MigratorOpsTaskDefinition")).path("taskRoleArn").asText())
                .isEqualTo(CfnFixtures.dataFor(all).resolve(Map.of("Fn::GetAtt", List.of("OpsTaskRole", "Arn"))));
        for (String taskDefinition : List.of("MigratorAdminTaskDefinition", "JournalMigratorTaskDefinition", "JournalAdminTaskDefinition")) {
            assertThat(stack.properties(taskDefinition)).as(taskDefinition).doesNotContainKey("TaskRoleArn");
        }
        // 既定では、どの role・task definition も増えない
        CfnStack plain = CfnFixtures.app(steady());
        roles.keySet().stream().filter(role -> !role.equals("AppExecutionRole") && !role.equals("MigratorExecutionRole"))
                .forEach(role -> assertThat(plain.created(role)).as(role).isFalse());
        roles.values().stream().filter(td -> !td.equals("AppTaskDefinition") && !td.equals("MigratorTaskDefinition"))
                .forEach(td -> assertThat(plain.created(td)).as(td).isFalse());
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
                .containsEntry("waf.fail_open.enabled", "false")
                // #1480: 購読URLの秘密tokenが平文で残るためALBアクセスログは有効化しない
                .containsEntry("access_logs.s3.enabled", "false");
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
        // 外部システムを使う時は、決めた送信元の /external-api/ の下だけを先に渡し、他の送信元の /external-api は今までどおり遮断する
        CfnStack partner = CfnFixtures.app(with(steady(), CfnFixtures.PARTNER_INBOUND));
        assertThat(partner.template().ofType("AWS::ElasticLoadBalancingV2::ListenerRule").stream().filter(partner::created)
                .sorted(java.util.Comparator.comparing(id -> (Integer) partner.properties(id).get("Priority"))).toList())
                .containsExactly("PartnerRule", "DenyExternalApiRule", "DenyActuatorRule", "ForwardRule");
        assertThat(String.valueOf(partner.properties("PartnerRule").get("Conditions"))).contains("host-header").contains("ses.example.com")
                .contains("/external-api/*").contains("source-ip").contains("203.0.113.64/28").contains("198.51.100.32/28");
        assertThat(stack.created("PartnerRule")).isFalse();
        assertThat(String.valueOf(CfnFixtures.app(with(steady(), "MetricsScraperCidr", "198.51.100.8/32")).properties("MetricsRule").get("Conditions")))
                .contains("/actuator/prometheus").contains("source-ip").contains("198.51.100.8/32");
        Map<String, Object> target = stack.properties("TargetGroup");
        assertThat(target).containsEntry("HealthCheckPath", "/actuator/health/readiness").containsEntry("Matcher", Map.of("HttpCode", "200"))
                .containsEntry("TargetType", "ip").containsEntry("Port", 8080).containsEntry("Protocol", "HTTP");
        // DB の切替え（60〜120 秒ほど）の間に task を止めない。判定まで 300 秒以上（回数の上限は 10）
        assertThat((Integer) target.get("HealthCheckIntervalSeconds") * (Integer) target.get("UnhealthyThresholdCount")).isGreaterThanOrEqualTo(300);
        assertThat((Integer) target.get("UnhealthyThresholdCount")).isLessThanOrEqualTo(10);
        assertThat(String.valueOf(target.get("TargetGroupAttributes"))).contains("deregistration_delay.timeout_seconds, Value=120");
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
            // 標本の要求には伏せ字が効かない（cookie・認証・query がそのまま見える）
            assertThat(String.valueOf(stack.properties("WebAcl"))).doesNotContain("SampledRequestsEnabled=true");
            assertThat(asMap(stack.properties("WebAcl").get("VisibilityConfig"))).containsEntry("SampledRequestsEnabled", false);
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
        // 外部システムを使う時も、/external-api の下を通すのは決めた送信元だけ（書かれたままの path と、書き方を揃えた path の両方で確かめる）
        CfnStack partner = CfnFixtures.app(with(steady(), CfnFixtures.PARTNER_INBOUND));
        String external = String.valueOf(asList(partner.properties("WebAcl").get("Rules")).get(0));
        assertThat(external).contains("Name=deny-external-api").contains("Block").contains("AndStatement").contains("OrStatement").contains("NotStatement")
                .contains("PositionalConstraint=STARTS_WITH").contains("SearchString=/external-api/").contains("IPSetReferenceStatement")
                .contains("Type=NORMALIZE_PATH").contains("Type=LOWERCASE");
        // 遮断: 書き方を揃えた path（小文字にもする）か、書かれたままの path が /external-api を含む。通す: 決めた送信元で、両方の path が /external-api/ で始まる
        List<Object> both = asList(asMap(asMap(asMap(asList(partner.properties("WebAcl").get("Rules")).get(0)).get("Statement")).get("AndStatement")).get("Statements"));
        List<Object> denied = asList(asMap(asMap(both.get(0)).get("OrStatement")).get("Statements"));
        List<Object> allowed = asList(asMap(asMap(asMap(asMap(both.get(1)).get("NotStatement")).get("Statement")).get("AndStatement")).get("Statements"));
        assertThat(denied).extracting(each -> byteMatch(each, "CONTAINS", "/external-api")).containsExactly("URL_DECODE NORMALIZE_PATH LOWERCASE", "NONE");
        assertThat(allowed.get(0)).isEqualTo(Map.of("IPSetReferenceStatement", Map.of("Arn", partner.resolve(Map.of("Fn::GetAtt", List.of("PartnerIpSet", "Arn"))))));
        assertThat(allowed.subList(1, allowed.size())).extracting(each -> byteMatch(each, "STARTS_WITH", "/external-api/"))
                .containsExactly("NONE", "URL_DECODE NORMALIZE_PATH");
        assertThat(partner.properties("PartnerIpSet")).containsEntry("Addresses", List.of("203.0.113.64/28", "198.51.100.32/28"));
        assertThat(CfnFixtures.app(steady()).created("PartnerIpSet")).isFalse();
        assertThat(String.valueOf(asList(CfnFixtures.app(steady()).properties("WebAcl").get("Rules")).get(0))).doesNotContain("IPSetReferenceStatement");
        Map<String, Object> logging = CfnFixtures.app(steady()).properties("WebAclLogging");
        assertThat(String.valueOf(logging.get("LogDestinationConfigs"))).contains("log-group:aws-waf-logs-ses-prod-data");
        assertThat(String.valueOf(logging.get("RedactedFields"))).contains("authorization").contains("cookie").contains("QueryString");
    }

    /** path の照合（決めた位置と文字列）の、文字の変換の種類を順に並べた物。 */
    private static String byteMatch(Object statement, String position, String search) {
        Map<String, Object> match = asMap(asMap(statement).get("ByteMatchStatement"));
        assertThat(match).containsEntry("PositionalConstraint", position).containsEntry("SearchString", search)
                .containsEntry("FieldToMatch", Map.of("UriPath", Map.of()));
        List<String> types = new ArrayList<>();
        asList(match.get("TextTransformations")).forEach(each -> types.add(String.valueOf(asMap(each).get("Type"))));
        return String.join(" ", types);
    }

    /** 同じ data に 2 つ目の 30-app を作ると、出力（Export）の名前が重なって作成の時に止まる。接続先の data は必ず人が書く。 */
    @Test
    void 同じdataに2つ目の30appを作れず接続先のdataは必ず書かせる() {
        CfnTemplate template = CfnTemplate.load("30-app");
        for (String name : List.of("DataStackName", "RegistryStackName")) {
            assertThat(asMap(template.section("Parameters").get(name))).as(name).doesNotContainKey("Default");
        }
        List<Object> names = new ArrayList<>();
        template.section("Outputs").values().stream().filter(output -> asMap(output).containsKey("Export"))
                .forEach(output -> {
                    names.add(asMap(asMap(output).get("Export")).get("Name"));
                    assertThat(asMap(output)).as("どの条件でも作る").doesNotContainKey("Condition");
                });
        assertThat(names).containsExactly(Map.of("Fn::Sub", "${DataStackName}-app-stack-lock"));
    }

    /**
     * 出力（Export）の名前の重なりは、全ての resource を作り終えた後に分かる。それまでに 2 つ目の app が動き出さないよう、名前の重なる
     * resource（鍵）を、app を起こす・DB と file と入口を開ける・秘密の値を読む全ての resource より先に作る。
     */
    @Test
    void 鍵はappを起こす物と入口と接続を開ける物の全てより先に作る() {
        CfnTemplate template = CfnTemplate.load("30-app");
        Map<String, Object> lock = template.resource("AppStackLockParameter");

        assertThat(lock).containsEntry("Type", "AWS::SSM::Parameter").doesNotContainKeys("Condition", "DependsOn", "DeletionPolicy");
        assertThat(asMap(lock.get("Properties"))).containsEntry("Name", Map.of("Fn::Sub", "/${DataStackName}/app-stack"))
                .containsEntry("Type", "String").containsEntry("Value", Map.of("Ref", "AWS::StackName"));
        Set<String> opening = Set.of("AWS::ECS::Service", "AWS::ECS::TaskDefinition", "AWS::EC2::SecurityGroupIngress",
                "AWS::ElasticLoadBalancingV2::Listener", "AWS::ElasticLoadBalancingV2::LoadBalancer", "AWS::IAM::Role", "AWS::ECS::Cluster");
        List<String> late = new ArrayList<>();
        for (String id : template.resources().keySet()) {
            if (opening.contains(template.type(id)) && !list(template.resource(id).get("DependsOn")).contains("AppStackLockParameter")) {
                late.add(id);
            }
        }
        assertThat(late).as("鍵より先に作られ得る物").isEmpty();
        // 保全の記録の DB に届く・その secret を読む、使う時だけの物は、その DB の鍵の後に作る（2 つの app が 1 つの記録を使わない）
        Map<String, Object> journalLock = template.resource("HoldJournalLockParameter");
        assertThat(journalLock).containsEntry("Condition", "UseHoldJournal");
        assertThat(asMap(journalLock.get("Properties"))).containsEntry("Name", Map.of("Fn::Sub", "/${HoldJournalStackName}/hold-journal-user"))
                .containsEntry("Value", Map.of("Ref", "AWS::StackName"));
        List<String> journal = new ArrayList<>();
        for (String id : template.resources().keySet()) {
            Object condition = template.resource(id).get("Condition");
            if (("UseHoldJournal".equals(condition) || "UseJournalAdminTask".equals(condition)) && opening.contains(template.type(id))) {
                assertThat(list(template.resource(id).get("DependsOn"))).as(id).contains("AppStackLockParameter", "HoldJournalLockParameter");
                journal.add(id);
            }
        }
        assertThat(journal).contains("JournalFromApp", "JournalFromJob", "JournalMigratorExecutionRole", "JournalAdminExecutionRole",
                "JournalMigratorTaskDefinition", "JournalAdminTaskDefinition");
        assertThat(CfnFixtures.app(with(steady(), CfnFixtures.HOLD_JOURNAL)).properties("HoldJournalLockParameter"))
                .containsEntry("Name", "/ses-prod-journal/hold-journal-user").containsEntry("Value", "ses-prod-app");
        // 同じ data を指す 2 つの 30-app は、stack の名前が違っても鍵の名前が同じになる。別の data なら違う
        CfnStack first = CfnFixtures.app(steady());
        assertThat(first.properties("AppStackLockParameter")).containsEntry("Name", "/ses-prod-data/app-stack").containsEntry("Value", "ses-prod-app");
        CfnStack second = new CfnStack(template, "another-app", steady(), CfnFixtures.imports(steady()));
        assertThat(second.properties("AppStackLockParameter").get("Name")).isEqualTo(first.properties("AppStackLockParameter").get("Name"));
        // 鍵の名前の 1 つ目の区切りは aws・ssm で始められない（AWS の決まり）。10-data の名前で先に拒む
        for (String name : List.of("aws-prod-data", "AWSdata", "ssm-data", "Ssm1")) {
            assertThat(CfnStack.parameterProblem(asMap(template.section("Parameters").get("DataStackName")), name)).as(name).isNotNull();
        }
        for (String name : List.of("ses-prod-data", "saws-data", "Prod1")) {
            assertThat(CfnStack.parameterProblem(asMap(template.section("Parameters").get("DataStackName")), name)).as(name).isNull();
        }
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
        // 数だけの変更は ECS の入替え（deployment）にならない。0 から 1 への変更も入替えにして、起動の失敗を ECS の判定と警報に乗せる
        for (String desired : List.of("0", "1")) {
            assertThat(CfnFixtures.app(with(steady(), "DesiredCount", desired)).properties("Service")).containsEntry("ForceNewDeployment",
                    Map.of("EnableForceNewDeployment", true, "ForceNewDeploymentNonce", "desired-" + desired));
        }
        // task definition は変えると作り直しになるため、更新で「保持する」は使えない（AWS が受け付けない）
        assertThat(stack.template().text()).contains("旧い task definition へ自動で戻さない").doesNotContain("resource を保持する");
    }

    /** task definition を変える更新は、全て同じ 3 段（0 だけ → 設定 → 1 だけ）で行う。段ごとの差を、変える物の種類ごとに確かめる。 */
    @Test
    void task_definitionを変える更新は全て同じ3段で行える() {
        Map<String, String> running = with(steady(), "DesiredCount", "1");
        threeSteps(running, "SchedulerEnabled", "false");
        threeSteps(running, "MailEnabled", "true", "SmtpHost", "smtp.example.com", "MailFrom", "ses@example.com");
        threeSteps(running, "FreeeEnabled", "true", "FreeeClientId", "c", "FreeeRedirectUri", "https://ses.example.com/f");
        threeSteps(running, "TaskSize", "Large");
        threeSteps(running, "AppImageDigest", CfnFixtures.digest('d'));
        threeSteps(running, "ClamavImageDigest", CfnFixtures.digest('e'));
        threeSteps(running, "BreakGlassUsernames", "other1");
        threeSteps(running, "OidcAcceptedMfaAmr", "hwk");
        threeSteps(running, "AlbSubnetCidrs", "10.80.0.0/24,10.80.2.0/24");
        // 追加の機能を使い始める・範囲や送信先を変える（10-data の側を先に有効にしておく）
        threeSteps(running, CfnFixtures.DATA_IMPORT);
        threeSteps(running, CfnFixtures.PARTNER_INBOUND);
        threeSteps(running, CfnFixtures.PARTNER_OUTBOUND);
        threeSteps(running, CfnFixtures.HOLD_JOURNAL);
        Map<String, String> partner = with(with(running, CfnFixtures.PARTNER_INBOUND), CfnFixtures.PARTNER_OUTBOUND);
        threeSteps(partner, "PartnerCidr3", "192.0.2.0/24");
        threeSteps(partner, "PartnerInboundProviders", "partner-c");
        threeSteps(partner, "PartnerDestinations", "api.partner.example.com:443");
        threeSteps(partner, "PartnerTruststoreFile", "/app/integration-trust/partners-2027.p12");
        Map<String, String> bootstrapping = with(bootstrap(), "DesiredCount", "1");
        threeSteps(bootstrapping, "BootstrapExpiresAt", "2030-01-01T00:00:00+09:00");
        // 初回の準備の終わり（Bootstrap から Steady）も同じ。期限の過ぎた Bootstrap の app は起動を拒むため、戻る先が 1 であってはならない
        threeSteps(bootstrapping, "Phase", "Steady", "BootstrapExpiresAt", "", "BreakGlassUsernames", "emergency1", "ClientCidr", "0.0.0.0/0");
        threeSteps(local(bootstrapping), "Phase", "Steady", "BootstrapExpiresAt", "", "BreakGlassUsernames", "emergency1", "ClientCidr", "0.0.0.0/0");
        // 緊急の入口を開く・閉じる（閉じる時も 3 段。期限の過ぎた設定が残ると、次の起動で app が起動しないため、使い終えたら必ず外す）
        for (Map<String, String> each : List.of(running, local(running))) {
            Map<String, String> opened = threeSteps(each, emergency());
            threeSteps(opened, "EmergencyAccessExpiresAt", "", "EmergencyAccessTicket", "");
        }
    }

    /** task definition と service に触らない変更は、app を止めずに 1 回で行える（変更セットの見方の根拠）。 */
    @Test
    void appに関わらない変更はtask_definitionとserviceを変えない() {
        Map<String, String> running = with(steady(), "DesiredCount", "1");
        for (String[] change : new String[][]{{"ClientCidr", "203.0.113.0/24"}, {"ClientCidr2", "203.0.113.0/24"}, {"ForwardedHeaderRuleAction", "BLOCK"},
                {"RateLimitPerFiveMinutes", "30000"}, {"AlarmEmail", "ops@example.com"}, {"IncludeInitialAdminPassword", "false"},
                {"DbConnectionsAlarm", "80"}, {"DbFreeStorageAlarmGiB", "30"}, {"MetricsScraperCidr", "198.51.100.8/32"},
                {"CertificateArn", "arn:aws:acm:ap-northeast-1:123456789012:certificate/11111111-0000-0000-0000-000000000000"},
                // 準備と点検の task は、使う間だけ作り、終わったら外す（app は止めない）
                {"EnableDatabaseAdminTask", "true"}, {"EnableDatabaseAdminTask", "true", "DatabaseAdminRotate", "app"},
                {"EnableDatabaseAdminTask", "true", "DatabaseAdminRotate", "migrator"}, {"EnableOperationsTask", "true"}}) {
            assertThat(differences(running, with(running, change))).as(String.join("=", change)).isNotEmpty()
                    .noneMatch(name -> name.startsWith("AppTaskDefinition.") || name.startsWith("Service."));
        }
    }

    /** 3 段の差を確かめ、最後の組を返す。 */
    private static Map<String, String> threeSteps(Map<String, String> running, String... change) {
        Map<String, String> stopped = with(running, "DesiredCount", "0");
        Map<String, String> changed = with(stopped, change);
        Map<String, String> restarted = with(changed, "DesiredCount", "1");
        Set<String> numberOnly = new TreeSet<>(Set.of("Service.DesiredCount", "Service.ForceNewDeployment", "NoHealthyAlarm.TreatMissingData",
                "NoTaskAlarm.TreatMissingData"));
        List.of("AlbErrorAlarm", "AppErrorAlarm", "UnhealthyAlarm", "NoHealthyAlarm", "NoTaskAlarm", "AppMemoryAlarm")
                .forEach(id -> numberOnly.add(id + ".ActionsEnabled"));

        // 1. 数だけを 0 に（失敗しても、動いている app がそのまま。task definition は変わらない）
        assertThat(differences(running, stopped)).isEqualTo(numberOnly);
        // 2. 0 のまま設定を変える（失敗しても、戻る先は 0）
        assertThat(differences(stopped, changed)).contains("AppTaskDefinition.ContainerDefinitions").doesNotContainAnyElementsOf(numberOnly);
        // 3. 数だけを 1 に（失敗したら、戻る先は「新しい設定で 0」。旧い設定には戻らない）
        assertThat(differences(changed, restarted)).isEqualTo(numberOnly);
        for (Map<String, String> rollbackTarget : List.of(stopped, changed)) {
            assertThat(CfnFixtures.app(rollbackTarget).properties("Service")).containsEntry("DesiredCount", "0");
        }
        for (Map<String, String> step : List.of(stopped, changed, restarted)) {
            assertThat(CfnFixtures.app(step).ruleViolations()).as(step.toString()).isEmpty();
        }
        return restarted;
    }

    /** 2 つの組で展開した時に違う property（{@code 論理ID.property}）。 */
    private static Set<String> differences(Map<String, String> before, Map<String, String> after) {
        CfnStack first = CfnFixtures.app(before);
        CfnStack second = CfnFixtures.app(after);
        Set<String> found = new TreeSet<>();
        for (String id : first.template().resources().keySet()) {
            Map<String, Object> left = first.created(id) ? first.properties(id) : Map.of();
            Map<String, Object> right = second.created(id) ? second.properties(id) : Map.of();
            Set<String> names = new TreeSet<>(left.keySet());
            names.addAll(right.keySet());
            names.stream().filter(name -> !java.util.Objects.equals(left.get(name), right.get(name))).forEach(name -> found.add(id + "." + name));
        }
        return found;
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
        Set<String> required = new TreeSet<>(Set.of("errorCode=LOCK_CONFLICT", "[bootstrap]", "[ses-clamav] WARN signature-age"));
        while (row.find()) {
            Matcher code = Pattern.compile("errorCode=BACKUP_QUIESCE_[A-Z_]+").matcher(row.group(1));
            while (code.find()) {
                required.add(code.group());
            }
        }
        assertThat(required).hasSizeGreaterThanOrEqualTo(10).allSatisfy(word -> assertThat(all.toString()).contains("\"" + word + "\""));
    }

    /** 1 回（または 1 日に 1 回・5 分に 1 回）しか出ない語は、1 件で知らせる。何度も出る語だけ、続いた時に知らせる。 */
    @Test
    void まれにしか出ない語は1件で知らせる() {
        CfnStack stack = CfnFixtures.app(with(steady(), "DesiredCount", "1"));
        Map<String, Integer> thresholds = new LinkedHashMap<>();
        for (String id : stack.template().ofType("AWS::Logs::MetricFilter")) {
            Object metric = asMap(asList(stack.properties(id).get("MetricTransformations")).get(0)).get("MetricName");
            List<Object> alarms = stack.template().ofType("AWS::CloudWatch::Alarm").stream().filter(stack::created).map(stack::properties)
                    .filter(alarm -> metric.equals(alarm.get("MetricName"))).map(alarm -> alarm.get("Threshold")).toList();
            assertThat(alarms).as(id).hasSize(1);
            Matcher word = Pattern.compile("\"errorCode=([A-Z_]+)\"").matcher(String.valueOf(stack.properties(id).get("FilterPattern")));
            while (word.find()) {
                assertThat(thresholds.put(word.group(1), (Integer) alarms.get(0))).as("1 つの語を 2 つの警報で数えない").isNull();
            }
        }
        for (String rare : List.of("BACKUP_QUIESCE_FENCED", "BACKUP_QUIESCE_STARTUP_ABORT")) {
            assertThat(thresholds).as(rare).containsEntry(rare, 1);
        }
        // 画面「機能の開放」の撤去で、その log の語を数える警報も無くした
        assertThat(thresholds.keySet()).noneMatch(code -> code.startsWith("FEATURE_"));
        assertThat(thresholds).containsEntry("LOCK_CONFLICT", 5).containsEntry("BACKUP_QUIESCE_REFUSED", 2);
    }

    @Test
    void 警報は全て通知先を持ち止めている間は鳴らさない() {
        // 全ての警報（使う時だけの物を含む）を作る組で確かめる
        Map<String, String> all = CfnFixtures.everything(steady());
        CfnStack running = CfnFixtures.app(with(all, "DesiredCount", "1"));
        CfnStack stopped = CfnFixtures.app(all);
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
        // A05〜A07・A29・A30 は撤去した画面「機能の開放」の警報の番号で、使い直さない（README の 8 章）
        Set<Integer> retired = Set.of(5, 6, 7, 29, 30);
        for (int i = 1; i <= 32; i++) {
            if (!retired.contains(i)) {
                expected.add(String.format("A%02d", i));
            }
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
        // 不健康の判定の後、ECS がすぐ task を止めるため、続くのを待つと鳴らない
        assertThat(running.properties("UnhealthyAlarm")).containsEntry("EvaluationPeriods", 1);
        assertThat(String.valueOf(running.properties("OutOfMemoryRule").get("Description"))).startsWith("A container of the application task or of the migration task");
        // 初回の準備の間は、その間に出て当然の語で鳴らさない
        assertThat(CfnFixtures.app(bootstrap()).properties("BootstrapAlarm")).containsEntry("ActionsEnabled", false);
        assertThat(running.properties("LockConflictAlarm")).containsEntry("Threshold", 5).containsEntry("Period", 300).containsEntry("Statistic", "Sum");
        // 止めている間に「異常」の状態へ入ったままにしない（状態が変わらないと、次の起動の失敗で通知が出ない）
        for (String id : List.of("NoTaskAlarm", "NoHealthyAlarm")) {
            assertThat(running.properties(id)).as(id).containsEntry("TreatMissingData", "breaching");
            assertThat(stopped.properties(id)).as(id).containsEntry("TreatMissingData", "notBreaching");
        }
        assertThat(running.properties("BackupMissingAlarm")).containsEntry("TreatMissingData", "breaching");
        // 使う時だけの警報は、使わない時は作らない
        assertThat(CfnFixtures.app(steady()).created("JournalFreeStorageAlarm")).isFalse();
        // DB の event は、業務の DB と、使う時は保全の記録の DB の両方
        assertThat(running.properties("DbEvents").get("SourceIds")).isEqualTo(List.of("ses-prod-data-db", "ses-prod-journal-db"));
        assertThat(CfnFixtures.app(steady()).properties("DbEvents").get("SourceIds")).isEqualTo(List.of("ses-prod-data-db"));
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
