package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.common.jdbc.ConnectorJUrl;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.ses.ops.cloudformation.CfnFixtures.bootstrap;
import static com.ses.ops.cloudformation.CfnFixtures.digest;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 30-app の task definition を parameter の組で展開し、登録する JSON の雛形（{@code infra/ecs/task-definition.prod.json}・
 * {@code task-definition.migrator.json}）と 1 対 1 で一致することの静的検査（AWS・Docker 不要）。
 *
 * <p>展開した JSON は {@code target/cloudformation-rendered} に書き出す。既存の照合 script
 * （{@code validate-task-definition.ps1}・{@code validate-migrator-task-definition.ps1}）に通すのは
 * {@code scripts/release/validate-rendered-task-definitions.ps1}（CI の job {@code cloudformation-guard}）で、この試験は script を
 * 動かさない。</p>
 */
class CloudFormationTaskDefinitionTest {

    private static final Path OUTPUT = Path.of("target", "cloudformation-rendered");
    private static final Path APP_TEMPLATE = Path.of("infra", "ecs", "task-definition.prod.json");
    private static final Path MIGRATOR_TEMPLATE = Path.of("infra", "ecs", "task-definition.migrator.json");
    private static final Path RUNBOOK = Path.of(".kiro", "specs", "production-launch", "deploy-runbook.md");
    private static final String SITE = "<site>";
    /** 雛形では SSM を指すが、Secrets Manager に統一した物（JSON の key は環境変数の名前）。 */
    private static final Set<String> FORMERLY_SSM = Set.of("SESSION_HASH_KEY", "MFA_ENCRYPTION_KEY");

    /** 展開して照合 script に通す組。 */
    private record Scenario(String file, String kind, String phase, String scheduler, Map<String, String> parameters) {
    }

    private static List<Scenario> scenarios() {
        String[] network = {"ClamavPrivateMirror", "mirror.example.com", "ClamavProxyServer", "http://proxy.example.com", "ClamavProxyPort",
                "3128", "ClamavMaxSignatureAgeHours", "168", "AlbSubnetCidrs", "172.20.0.0/26,172.20.0.64/26", "TaskSize", "Large",
                "AlbScheme", "internal", "MetricsScraperCidr", "198.51.100.8/32"};
        String[] optional = {"MailEnabled", "true", "SmtpHost", "smtp.example.com", "SmtpPort", "465", "MailFrom", "ses@example.com",
                "FreeeEnabled", "true", "FreeeClientId", "client-1", "FreeeRedirectUri", "https://ses.example.com/freee/callback",
                "OidcAcceptedMfaAmr", "mfa,hwk", "OidcAcceptedMfaAcr", "urn:example:acr:2", "PrivacyTrustAnchorFile",
                "/app/privacy-trust/trust.json", "PrivacyTrustMaxDocumentAge", "7d", "QuiesceDisabledTicket", "CHG-1234",
                "FeatureEnablementAllowed", "false", "ResumeLedgerCopyAlignmentEnabled", "true"};
        return List.of(
                new Scenario("app-initial.json", "app", "Initial", "Disabled", bootstrap()),
                new Scenario("app-initial-running-network.json", "app", "Initial", "Disabled", with(with(bootstrap(), network), "DesiredCount", "1")),
                new Scenario("app-steady-scheduler-off.json", "app", "Steady", "Disabled", steady()),
                new Scenario("app-steady-scheduler-on.json", "app", "Steady", "Enabled", with(steady(), "SchedulerEnabled", "true", "DesiredCount", "1")),
                new Scenario("app-steady-network.json", "app", "Steady", "Enabled", with(with(steady(), network), "SchedulerEnabled", "true")),
                new Scenario("app-steady-optional.json", "app", "Steady", "Disabled", with(steady(), optional)),
                new Scenario("app-steady-optional-network.json", "app", "Steady", "Enabled",
                        with(with(with(steady(), optional), network), "SchedulerEnabled", "true")),
                new Scenario("migrator-first.json", "migrator", "", "", bootstrap()),
                new Scenario("migrator-later.json", "migrator", "", "", with(steady(), "IncludeInitialAdminPassword", "false")));
    }

    @Test
    void 展開したtask_definitionを照合scriptに渡すfileとして書き出す() throws IOException {
        Files.createDirectories(OUTPUT);
        ArrayNode index = EcsTaskDefinitionJson.JSON.createArrayNode();
        for (Scenario scenario : scenarios()) {
            CfnStack stack = CfnFixtures.app(scenario.parameters());
            assertThat(stack.parameterProblems()).as(scenario.file()).isEmpty();
            assertThat(stack.ruleViolations()).as(scenario.file()).isEmpty();
            String resource = scenario.kind().equals("app") ? "AppTaskDefinition" : "MigratorTaskDefinition";
            write(scenario.file(), taskDefinition(stack, resource));
            ObjectNode entry = index.addObject();
            entry.put("file", scenario.file());
            entry.put("kind", scenario.kind());
            entry.put("phase", scenario.phase());
            entry.put("scheduler", scenario.scheduler());
            entry.put("appExecutionRoleArn", String.valueOf(stack.resolve(Map.of("Fn::GetAtt", List.of("AppExecutionRole", "Arn")))));
        }
        write("index.json", index);
        assertThat(OUTPUT.resolve("index.json")).exists();
    }

    /** 初回の準備の間の既定の parameter では、雛形そのものになる（置き換えるべき場所だけが違う）。 */
    @Test
    void 初回の準備の間は雛形のtask_definitionと1対1で一致する() throws IOException {
        JsonNode rendered = taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition");
        JsonNode template = read(APP_TEMPLATE);

        assertThat(normalized(rendered, template)).isEqualTo(normalized(template, template));
        assertThat(rendered.path("containerDefinitions").get(0).path("image").asText())
                .isEqualTo("123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-prod-registry/app@" + digest('a'));
        assertThat(rendered.path("containerDefinitions").get(1).path("image").asText())
                .isEqualTo("123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-prod-registry/clamav@" + digest('c'));
        assertThat(environment(rendered, "TRUSTED_PROXIES")).isEqualTo("10.80.0.0/24,10.80.1.0/24");
        assertThat(environment(rendered, "OIDC_ISSUER_URI")).isEqualTo("https://login.example.com/tenant/v2.0");
        assertThat(volume(rendered, "uploads").path("accessPointId")).isNotEqualTo(volume(rendered, "privacy-trust").path("accessPointId"));
    }

    @Test
    void secretの参照はJSONの鍵まで雛形と一致しそれぞれの役割のsecretだけを指す() throws IOException {
        JsonNode template = read(APP_TEMPLATE);
        JsonNode rendered = taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition");
        Map<String, String> actual = secrets(rendered);

        assertThat(actual.keySet()).containsExactlyElementsOf(secrets(template).keySet());
        secrets(template).forEach((name, reference) -> {
            String key = FORMERLY_SSM.contains(name) ? name : reference.split(":")[7];
            assertThat(actual.get(name)).as(name).matches("arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-data/"
                    + "[A-Za-z0-9_/-]+-[A-Za-z0-9]{6}:" + Pattern.quote(key) + "::");
            if (FORMERLY_SSM.contains(name)) {
                assertThat(reference).as("雛形が Secrets Manager に変わったら FORMERLY_SSM から外す").contains(":ssm:");
            }
        });
        // secret の JSON の中に、参照した key がある（自動で作る値の key か、利用者名などの固定の値）
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, Set<String>> keys = new LinkedHashMap<>();
        for (String id : data.template().ofType("AWS::SecretsManager::Secret")) {
            Map<String, Object> properties = data.properties(id);
            Set<String> names = new LinkedHashSet<>();
            if (properties.containsKey("GenerateSecretString")) {
                Map<String, Object> generate = asMap(properties.get("GenerateSecretString"));
                names.add(String.valueOf(generate.get("GenerateStringKey")));
                read(String.valueOf(generate.get("SecretStringTemplate"))).fieldNames().forEachRemaining(names::add);
            } else if (properties.containsKey("SecretString")) {
                read(String.valueOf(properties.get("SecretString"))).fieldNames().forEachRemaining(names::add);
            } else {
                // 人が入れる枠: Description に JSON の key の名前を書く
                Matcher key = Pattern.compile("\\b(client_id|client_secret|username|password)\\b").matcher(String.valueOf(properties.get("Description")));
                while (key.find()) {
                    names.add(key.group(1));
                }
            }
            keys.put(String.valueOf(properties.get("Name")), names);
        }
        for (Scenario scenario : scenarios()) {
            String resource = scenario.kind().equals("app") ? "AppTaskDefinition" : "MigratorTaskDefinition";
            secrets(taskDefinition(CfnFixtures.app(scenario.parameters()), resource)).forEach((name, reference) -> {
                String[] parts = reference.split(":");
                String secret = parts[6].replaceAll("-[A-Za-z0-9]{6}$", "");
                assertThat(keys).as(name).containsKey(secret);
                assertThat(keys.get(secret)).as("%s の %s", secret, name).contains(parts[7]);
            });
        }
    }

    /** 段階・scheduler・任意の設定の差は、決めた環境変数だけに出る。他は雛形のまま。 */
    @Test
    void 段階や任意の設定の差は決めた設定だけに出る() throws IOException {
        JsonNode template = read(APP_TEMPLATE);
        JsonNode initial = taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition");
        for (Scenario scenario : scenarios()) {
            if (!scenario.kind().equals("app")) {
                continue;
            }
            JsonNode rendered = taskDefinition(CfnFixtures.app(scenario.parameters()), "AppTaskDefinition");
            Map<String, String> given = scenario.parameters();
            boolean steady = given.get("Phase").equals("Steady");
            Map<String, String> expected = new LinkedHashMap<>(environments(initial));
            expected.put("SECURITY_BOOTSTRAP_EXPIRES_AT", given.getOrDefault("BootstrapExpiresAt", ""));
            if (steady) {
                expected.remove("SECURITY_BOOTSTRAP_ENABLED");
                expected.remove("SECURITY_BOOTSTRAP_EXPIRES_AT");
                expected.put("BREAK_GLASS_USERNAMES", "emergency1,emergency2");
                expected.put("APP_SCHEDULING_ENABLED", given.getOrDefault("SchedulerEnabled", "false"));
            }
            expected.put("TRUSTED_PROXIES", given.get("AlbSubnetCidrs"));
            Set<String> expectedSecrets = new LinkedHashSet<>(secrets(template).keySet());
            if (given.containsKey("MailEnabled")) {
                expected.putAll(Map.of("SMTP_HOST", "smtp.example.com", "SMTP_PORT", "465", "MAIL_FROM", "ses@example.com", "FREEE_ENABLED", "true",
                        "FREEE_CLIENT_ID", "client-1", "FREEE_REDIRECT_URI", "https://ses.example.com/freee/callback",
                        "OIDC_ACCEPTED_MFA_AMR", "mfa,hwk", "OIDC_ACCEPTED_MFA_ACR", "urn:example:acr:2"));
                expected.putAll(Map.of("PRIVACY_TRUST_KMS_ANCHOR_FILE", "/app/privacy-trust/trust.json", "PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE", "7d",
                        "BACKUP_QUIESCE_ENABLED", "false", "BACKUP_QUIESCE_DISABLED_TICKET", "CHG-1234", "FEATURE_ENABLEMENT_ALLOWED", "false",
                        "RESUME_LEDGER_COPY_ALIGNMENT_ENABLED", "true"));
                expectedSecrets.addAll(List.of("SMTP_USERNAME", "SMTP_PASSWORD", "FREEE_CLIENT_SECRET", "FREEE_TOKEN_ENCRYPTION_KEY"));
            }
            assertThat(new TreeMap<>(environments(rendered))).as(scenario.file()).isEqualTo(new TreeMap<>(expected));
            assertThat(secrets(rendered).keySet()).as(scenario.file()).containsExactlyInAnyOrderElementsOf(expectedSecrets);
            Map<String, String> clamav = new TreeMap<>();
            container(rendered, "clamav").path("environment").forEach(entry -> clamav.put(entry.path("name").asText(), entry.path("value").asText()));
            assertThat(clamav).as(scenario.file()).isEqualTo(given.containsKey("ClamavPrivateMirror")
                    ? Map.of("CLAMAV_PRIVATE_MIRROR", "mirror.example.com", "CLAMAV_HTTP_PROXY_SERVER", "http://proxy.example.com",
                    "CLAMAV_HTTP_PROXY_PORT", "3128", "CLAMAV_MAX_SIGNATURE_AGE_HOURS", "168") : Map.of());
            // 環境変数・secret・大きさの他は、どの組でも初回と同じ
            assertThat(withoutSettings(rendered)).as(scenario.file()).isEqualTo(withoutSettings(initial));
            assertThat(new TreeMap<>(sizes(rendered))).as(scenario.file()).isEqualTo(new TreeMap<>(given.getOrDefault("TaskSize", "Standard").equals("Large")
                    ? Map.of("task", "4096/14336", "ses-manager", "3072/8192", "clamav", "1024/4096") : sizes(template)));
        }
    }

    /**
     * 移行用の task definition も雛形と 1 対 1。雛形の変更（接続先の期待を環境変数から引数へ移すこと、log を待たせないこと）が
     * 合流する前でも後でも同じ検査になるよう、その 2 点だけは合流の後の形を正として比べる。
     */
    @Test
    void 移行用のtask_definitionは雛形と1対1で一致する() throws IOException {
        ObjectNode template = read(MIGRATOR_TEMPLATE).deepCopy();
        template.remove(List.of("_usage", "_commandExamples"));
        ObjectNode container = (ObjectNode) template.path("containerDefinitions").get(0);
        ArrayNode kept = EcsTaskDefinitionJson.JSON.createArrayNode();
        container.path("environment").forEach(entry -> {
            if (!Set.of("EXPECTED_DB_HOST", "EXPECTED_SCHEMA").contains(entry.path("name").asText())) {
                kept.add(entry);
            }
        });
        container.set("environment", kept);
        ((ObjectNode) container.path("logConfiguration").path("options")).put("mode", "non-blocking").put("max-buffer-size", "25m");

        JsonNode rendered = taskDefinition(CfnFixtures.app(bootstrap()), "MigratorTaskDefinition");

        assertThat(normalized(rendered, template)).isEqualTo(normalized(template, template));
        assertThat(rendered.has("taskRoleArn")).as("移行用の task は AWS の API を使わない").isFalse();
        assertThat(environments(rendered).keySet()).containsExactly("FLYWAY_URL");
        assertThat(secrets(rendered)).hasSize(3).containsKeys("FLYWAY_USER", "FLYWAY_PASSWORD", "ADMIN_INITIAL_PASSWORD");
        assertThat(secrets(taskDefinition(CfnFixtures.app(with(bootstrap(), "IncludeInitialAdminPassword", "false")), "MigratorTaskDefinition")))
                .containsOnlyKeys("FLYWAY_USER", "FLYWAY_PASSWORD");
        assertThat(rendered.path("executionRoleArn")).isNotEqualTo(taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition").path("executionRoleArn"));
        assertThat(environment(rendered, "FLYWAY_URL")).isEqualTo("jdbc:mysql://ses-prod-data-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/"
                + "ses_manager_db?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo");
    }

    /** runbook §1.0 の必須の設定（1〜26。freee を使う時は 30 まで。31 と 42 は明示する）が、どの段階でも task definition に現れる。 */
    @Test
    void runbookの必須の設定は全てtask_definitionに現れる() throws IOException {
        Map<Integer, String> rows = requiredSettings();
        assertThat(rows).hasSize(42);
        for (Scenario scenario : scenarios()) {
            if (!scenario.kind().equals("app")) {
                continue;
            }
            JsonNode rendered = taskDefinition(CfnFixtures.app(scenario.parameters()), "AppTaskDefinition");
            Set<String> names = new LinkedHashSet<>(environments(rendered).keySet());
            names.addAll(secrets(rendered).keySet());
            boolean freee = scenario.parameters().getOrDefault("FreeeEnabled", "false").equals("true");
            rows.forEach((number, name) -> {
                if (number <= 26 || number <= 30 && freee || number == 31 || number == 42) {
                    assertThat(names).as("%s: %d 番の設定", scenario.file(), number).contains(name.replace("<VERSION>", "V1"));
                }
            });
            assertThat(names).contains("INTEGRATION_HUB_BOUND_TENANT_ID", "TZ", "FILE_SCANNER_HOST", "METRICS_SCRAPER_PASSWORD");
            assertThat(environment(rendered, "SECURITY_BOOTSTRAP_ENABLED")).isEqualTo(scenario.phase().equals("Initial") ? "true" : null);
        }
    }

    /** DB への接続は、driver の解析でも host が1つで、接続先の証明書を検証する。 */
    @Test
    void DBへの接続はhostが1つで証明書を検証する() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        String url = read(String.valueOf(data.properties("AppDatabaseUrlSecret").get("SecretString"))).path("url").asText();

        assertThat(url).isEqualTo("jdbc:mysql://ses-prod-data-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db"
                + "?useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Tokyo&sslMode=VERIFY_IDENTITY");
        for (String each : List.of(url, environment(taskDefinition(CfnFixtures.app(bootstrap()), "MigratorTaskDefinition"), "FLYWAY_URL"))) {
            assertThat(ConnectorJUrl.inspect(each, new Properties())).isEqualTo(ConnectorJUrl.SINGLE_HOST);
            ConnectorJUrl.Effective effective = ConnectorJUrl.effectiveProperties(each, new Properties());
            assertThat(effective.connectorJ()).isTrue();
            assertThat(effective.properties().get("sslMode")).isEqualTo("VERIFY_IDENTITY");
            assertThat(each).doesNotContainIgnoringCase("autoReconnect").doesNotContain("@", "#", "readOnlyPropagatesToServer");
        }
    }

    // ---- 部品

    private static JsonNode taskDefinition(CfnStack stack, String resource) {
        return EcsTaskDefinitionJson.render(stack.properties(resource));
    }

    /** 置き換えるべき場所を同じ印にする。rendered の側では、値が本当に置き換わっていることも確かめる。 */
    private static JsonNode normalized(JsonNode definition, JsonNode template) {
        ObjectNode copy = definition.deepCopy();
        copy.remove("_offlineAcceptanceNotes");
        for (String field : List.of("family", "executionRoleArn", "taskRoleArn")) {
            if (copy.has(field)) {
                assertThat(copy.path(field).asText()).isNotBlank();
                copy.put(field, SITE);
            }
        }
        for (JsonNode node : copy.path("containerDefinitions")) {
            ObjectNode container = (ObjectNode) node;
            container.put("image", container.path("image").asText().replaceFirst(".*@sha256:.+", SITE));
            JsonNode original = container(template, container.path("name").asText());
            for (JsonNode setting : container.path("environment")) {
                String name = setting.path("name").asText();
                String templateValue = environmentOf(original, name);
                if (templateValue != null && templateValue.contains("PLACEHOLDER")) {
                    assertThat(setting.path("value").asText()).as(name).isNotBlank();
                    ((ObjectNode) setting).put("value", SITE);
                }
            }
            container.path("secrets").forEach(secret -> ((ObjectNode) secret).put("valueFrom", SITE));
            ObjectNode log = (ObjectNode) container.path("logConfiguration").path("options");
            assertThat(log.path("awslogs-group").asText()).startsWith("/ecs/");
            log.put("awslogs-group", SITE).put("awslogs-region", SITE);
        }
        for (JsonNode volume : copy.path("volumes")) {
            if (volume.has("efsVolumeConfiguration")) {
                ObjectNode efs = (ObjectNode) volume.path("efsVolumeConfiguration");
                assertThat(efs.path("fileSystemId").asText()).startsWith("fs-");
                assertThat(efs.path("authorizationConfig").path("accessPointId").asText()).startsWith("fsap-");
                efs.put("fileSystemId", SITE);
                ((ObjectNode) efs.path("authorizationConfig")).put("accessPointId", SITE);
            }
        }
        return copy;
    }

    private static JsonNode withoutSettings(JsonNode definition) {
        ObjectNode copy = definition.deepCopy();
        copy.remove(List.of("cpu", "memory"));
        copy.path("containerDefinitions").forEach(container -> ((ObjectNode) container).remove(List.of("environment", "secrets", "cpu", "memory")));
        return copy;
    }

    private static Map<String, String> sizes(JsonNode definition) {
        Map<String, String> sizes = new LinkedHashMap<>();
        sizes.put("task", definition.path("cpu").asText() + "/" + definition.path("memory").asText());
        definition.path("containerDefinitions").forEach(container -> sizes.put(container.path("name").asText(),
                container.path("cpu").asText() + "/" + container.path("memory").asText()));
        return sizes;
    }

    private static JsonNode container(JsonNode definition, String name) {
        for (JsonNode container : definition.path("containerDefinitions")) {
            if (name.equals(container.path("name").asText())) {
                return container;
            }
        }
        throw new AssertionError("container " + name + " がありません");
    }

    private static JsonNode volume(JsonNode definition, String name) {
        for (JsonNode volume : definition.path("volumes")) {
            if (name.equals(volume.path("name").asText())) {
                return volume.path("efsVolumeConfiguration").path("authorizationConfig");
            }
        }
        throw new AssertionError("volume " + name + " がありません");
    }

    private static Map<String, String> environments(JsonNode definition) {
        Map<String, String> values = new LinkedHashMap<>();
        definition.path("containerDefinitions").get(0).path("environment")
                .forEach(entry -> assertThat(values.put(entry.path("name").asText(), entry.path("value").asText())).isNull());
        return values;
    }

    private static Map<String, String> secrets(JsonNode definition) {
        Map<String, String> values = new LinkedHashMap<>();
        definition.path("containerDefinitions").get(0).path("secrets")
                .forEach(entry -> assertThat(values.put(entry.path("name").asText(), entry.path("valueFrom").asText())).isNull());
        return values;
    }

    private static String environment(JsonNode definition, String name) {
        return environmentOf(definition.path("containerDefinitions").get(0), name);
    }

    private static String environmentOf(JsonNode container, String name) {
        for (JsonNode entry : container.path("environment")) {
            if (name.equals(entry.path("name").asText())) {
                return entry.path("value").asText();
            }
        }
        return null;
    }

    /** runbook §1.0 の表の番号と環境変数の名前（{@code 6〜10} の行は 5 件）。 */
    private static Map<Integer, String> requiredSettings() throws IOException {
        Map<Integer, String> rows = new TreeMap<>();
        String text = Files.readString(RUNBOOK, StandardCharsets.UTF_8);
        String section = text.substring(text.indexOf("### 1.0 "), text.indexOf("### 1.1 "));
        Matcher row = Pattern.compile("(?m)^\\| ([0-9]+)(?:〜([0-9]+))? \\| ([^|]+) \\|").matcher(section);
        while (row.find()) {
            List<String> names = new ArrayList<>();
            Matcher name = Pattern.compile("`([A-Z][A-Z0-9_]+(?:<VERSION>)?)`").matcher(row.group(3));
            while (name.find()) {
                names.add(name.group(1));
            }
            int first = Integer.parseInt(row.group(1));
            int last = row.group(2) == null ? first : Integer.parseInt(row.group(2));
            assertThat(names).as("%d 番の行の環境変数の数", first).hasSize(last - first + 1);
            for (int number = first; number <= last; number++) {
                rows.put(number, names.get(number - first));
            }
        }
        return rows;
    }

    private static JsonNode read(Path path) throws IOException {
        return EcsTaskDefinitionJson.JSON.readTree(Files.readString(path, StandardCharsets.UTF_8));
    }

    private static JsonNode read(String json) throws IOException {
        return EcsTaskDefinitionJson.JSON.readTree(json);
    }

    private static void write(String file, JsonNode json) throws IOException {
        Files.writeString(OUTPUT.resolve(file), EcsTaskDefinitionJson.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(json) + "\n",
                StandardCharsets.UTF_8);
    }
}
