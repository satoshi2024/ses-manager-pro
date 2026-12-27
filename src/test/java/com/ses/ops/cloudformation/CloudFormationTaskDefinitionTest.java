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
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnFixtures.DATA_IMPORT;
import static com.ses.ops.cloudformation.CfnFixtures.HOLD_JOURNAL;
import static com.ses.ops.cloudformation.CfnFixtures.PARTNER_INBOUND;
import static com.ses.ops.cloudformation.CfnFixtures.PARTNER_OUTBOUND;
import static com.ses.ops.cloudformation.CfnFixtures.bootstrap;
import static com.ses.ops.cloudformation.CfnFixtures.everything;
import static com.ses.ops.cloudformation.CfnFixtures.digest;
import static com.ses.ops.cloudformation.CfnFixtures.emergency;
import static com.ses.ops.cloudformation.CfnFixtures.local;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 30-app の task definition を parameter の組で展開し、登録する JSON の雛形（login の方式ごとに {@code infra/ecs/task-definition.prod.json}（OIDC）・
 * {@code task-definition.prod.local-login.json}（LOCAL）、{@code task-definition.migrator.json}）と 1 対 1 で一致することの静的検査（AWS・Docker 不要）。
 *
 * <p>展開した JSON は {@code target/cloudformation-rendered} に書き出す（LOCAL の方式と緊急の入口を開く組は
 * {@code target/cloudformation-rendered-login}。照合 script の自己試験が、既定の directory の組の数を固定で確かめるため）。既存の照合 script
 * （{@code validate-task-definition.ps1}・{@code validate-migrator-task-definition.ps1}）に通すのは
 * {@code scripts/release/validate-rendered-task-definitions.ps1}（CI の job {@code cloudformation-guard}。fast-test が書き出した
 * JSON を artifact で受け取る）で、この試験は script を動かさない。移行用の image の task（業務の DB・DB の管理者・点検・保全の記録の DB）は、
 * どれも移行用の照合 script に、目的（{@code -Purpose}）と、分けるべき role（app・移行用・DB の管理者）の ARN を付けて渡す。</p>
 */
class CloudFormationTaskDefinitionTest {

    private static final Path OUTPUT = Path.of("target", "cloudformation-rendered");
    private static final Path LOGIN_OUTPUT = Path.of("target", "cloudformation-rendered-login");
    private static final Path APP_TEMPLATE = Path.of("infra", "ecs", "task-definition.prod.json");
    private static final Path LOCAL_TEMPLATE = Path.of("infra", "ecs", "task-definition.prod.local-login.json");
    private static final Path MIGRATOR_TEMPLATE = Path.of("infra", "ecs", "task-definition.migrator.json");
    private static final Path RUNBOOK = Path.of(".kiro", "specs", "production-launch", "deploy-runbook.md");
    private static final String SITE = "<site>";

    /** 展開して照合 script に通す組。 */
    record Scenario(String file, String kind, String phase, String scheduler, Map<String, String> parameters) {

        /** LOCAL の方式と緊急の入口を開く組は、別の directory に書き出す（CI は同じ照合 script に {@code -Directory} で渡す）。 */
        Path output() {
            return file.contains("-local") || file.contains("-emergency") ? LOGIN_OUTPUT : OUTPUT;
        }
    }

    /** 種類ごとの task definition と、照合 script に渡す「分けるべき role」（移行用・DB の管理者）。app の role は全ての種類に渡す。 */
    private record Kind(String resource, String migratorRole, String adminRole) {
    }

    private static final Map<String, Kind> KINDS = Map.of(
            "app", new Kind("AppTaskDefinition", "", ""),
            "migrator", new Kind("MigratorTaskDefinition", "", "AdminExecutionRole"),
            "journal", new Kind("JournalMigratorTaskDefinition", "", "JournalAdminExecutionRole"),
            "admin", new Kind("MigratorAdminTaskDefinition", "MigratorExecutionRole", ""),
            "journal-admin", new Kind("JournalAdminTaskDefinition", "JournalMigratorExecutionRole", ""),
            "ops", new Kind("MigratorOpsTaskDefinition", "MigratorExecutionRole", "AdminExecutionRole"));

    static List<Scenario> scenarios() {
        String[] network = {"ClamavPrivateMirror", "mirror.example.com", "ClamavProxyServer", "http://proxy.example.com", "ClamavProxyPort",
                "3128", "ClamavMaxSignatureAgeHours", "168", "AlbSubnetCidrs", "172.20.0.0/26,172.20.0.64/26", "TaskSize", "Large",
                "AlbScheme", "internal", "MetricsScraperCidr", "198.51.100.8/32"};
        String[] optional = {"MailEnabled", "true", "SmtpHost", "smtp.example.com", "SmtpPort", "465", "MailFrom", "ses@example.com",
                "FreeeEnabled", "true", "FreeeClientId", "client-1", "FreeeRedirectUri", "https://ses.example.com/freee/callback",
                "CalendarGoogleEnabled", "true", "CalendarGoogleClientId", "google-client-1",
                "CalendarGoogleRedirectUri", "https://ses.example.com/integrations/calendar/google/callback",
                "CalendarMicrosoftEnabled", "true", "CalendarMicrosoftClientId", "microsoft-client-1",
                "CalendarMicrosoftRedirectUri", "https://ses.example.com/integrations/calendar/microsoft/callback",
                "CalendarMicrosoftTenant", "tenant.example.com",
                "PrivacyTrustAnchorFile", "/app/privacy-trust/trust.json", "PrivacyTrustMaxDocumentAge", "7d", "QuiesceDisabledTicket", "CHG-1234",
                "ResumeLedgerCopyAlignmentEnabled", "true"};
        // IdP の二段階認証の値は OIDC の時だけ書ける
        String[] mfa = {"OidcAcceptedMfaAmr", "mfa,hwk", "OidcAcceptedMfaAcr", "urn:example:acr:2"};
        return List.of(
                new Scenario("app-initial.json", "app", "Initial", "Disabled", bootstrap()),
                new Scenario("app-initial-running-network.json", "app", "Initial", "Disabled", with(with(bootstrap(), network), "DesiredCount", "1")),
                new Scenario("app-steady-scheduler-off.json", "app", "Steady", "Disabled", with(steady(), "SchedulerEnabled", "false")),
                new Scenario("app-steady-scheduler-on.json", "app", "Steady", "Enabled", with(steady(), "SchedulerEnabled", "true", "DesiredCount", "1")),
                new Scenario("app-steady-network.json", "app", "Steady", "Enabled", with(with(steady(), network), "SchedulerEnabled", "true")),
                new Scenario("app-steady-optional.json", "app", "Steady", "Disabled", with(with(with(steady(), optional), mfa), "SchedulerEnabled", "false")),
                new Scenario("app-steady-optional-network.json", "app", "Steady", "Enabled",
                        with(with(with(with(steady(), optional), mfa), network), "SchedulerEnabled", "true")),
                // 追加の機能（1 つずつと、全部）
                new Scenario("app-steady-data-import.json", "app", "Steady", "Disabled", with(with(steady(), DATA_IMPORT), "SchedulerEnabled", "false")),
                new Scenario("app-steady-partner-inbound.json", "app", "Steady", "Disabled", with(with(steady(), PARTNER_INBOUND), "SchedulerEnabled", "false")),
                new Scenario("app-steady-partner-outbound.json", "app", "Steady", "Disabled", with(with(steady(), PARTNER_OUTBOUND), "SchedulerEnabled", "false")),
                new Scenario("app-steady-hold-journal.json", "app", "Steady", "Disabled", with(with(steady(), HOLD_JOURNAL), "SchedulerEnabled", "false")),
                new Scenario("app-initial-everything.json", "app", "Initial", "Disabled", with(with(with(bootstrap(), DATA_IMPORT), PARTNER_OUTBOUND), HOLD_JOURNAL)),
                new Scenario("app-steady-everything.json", "app", "Steady", "Enabled",
                        with(with(with(everything(steady()), optional), mfa), "SchedulerEnabled", "true")),
                // login の方式が LOCAL（IdP の項目と client の secret を渡さない）
                new Scenario("app-initial-local.json", "app", "Initial", "Disabled", local(bootstrap())),
                new Scenario("app-steady-local.json", "app", "Steady", "Enabled", with(local(steady()), "SchedulerEnabled", "true", "DesiredCount", "1")),
                new Scenario("app-steady-local-optional-network.json", "app", "Steady", "Disabled", with(with(with(local(steady()), optional), network), "SchedulerEnabled", "false")),
                new Scenario("app-initial-local-everything.json", "app", "Initial", "Disabled",
                        with(with(with(local(bootstrap()), DATA_IMPORT), PARTNER_OUTBOUND), HOLD_JOURNAL)),
                new Scenario("app-steady-local-everything.json", "app", "Steady", "Enabled",
                        with(with(everything(local(steady())), optional), "SchedulerEnabled", "true")),
                // 緊急の入口を開く（どちらの方式でも同じ 2 つだけを足す）
                new Scenario("app-steady-emergency.json", "app", "Steady", "Enabled", with(with(steady(), emergency()), "SchedulerEnabled", "true")),
                new Scenario("app-steady-local-emergency.json", "app", "Steady", "Disabled", with(with(local(steady()), emergency()), "SchedulerEnabled", "false")),
                new Scenario("migrator-first.json", "migrator", "", "", bootstrap()),
                new Scenario("migrator-later.json", "migrator", "", "", with(steady(), "IncludeInitialAdminPassword", "false")),
                new Scenario("migrator-everything.json", "migrator", "", "", everything(steady())),
                // DB の管理者・点検・保全の記録の DB の task（使う間だけ作る物）
                new Scenario("migrator-admin.json", "admin", "", "", with(bootstrap(), "EnableDatabaseAdminTask", "true")),
                new Scenario("migrator-admin-rotate-app.json", "admin", "", "", with(everything(steady()), "DatabaseAdminRotate", "app")),
                new Scenario("migrator-admin-rotate-migrator.json", "admin", "", "", with(everything(steady()), "DatabaseAdminRotate", "migrator")),
                new Scenario("migrator-ops.json", "ops", "", "", with(bootstrap(), "EnableOperationsTask", "true")),
                new Scenario("journal-migrator.json", "journal", "", "", with(steady(), HOLD_JOURNAL)),
                new Scenario("journal-admin.json", "journal-admin", "", "", everything(steady())));
    }

    @Test
    void 展開したtask_definitionを照合scriptに渡すfileとして書き出す() throws IOException {
        Map<Path, ArrayNode> indexes = new LinkedHashMap<>();
        for (Path output : List.of(OUTPUT, LOGIN_OUTPUT)) {
            Files.createDirectories(output);
            // 前の実行の file が残ると、照合 script が index と合わないとして拒む
            try (Stream<Path> old = Files.list(output)) {
                for (Path file : old.filter(path -> path.toString().endsWith(".json")).toList()) {
                    Files.delete(file);
                }
            }
            indexes.put(output, EcsTaskDefinitionJson.JSON.createArrayNode());
        }
        for (Scenario scenario : scenarios()) {
            CfnStack stack = CfnFixtures.app(scenario.parameters());
            assertThat(stack.parameterProblems()).as(scenario.file()).isEmpty();
            assertThat(stack.ruleViolations()).as(scenario.file()).isEmpty();
            Kind kind = KINDS.get(scenario.kind());
            write(scenario.output().resolve(scenario.file()), taskDefinition(stack, kind.resource()));
            ObjectNode entry = indexes.get(scenario.output()).addObject();
            entry.put("file", scenario.file());
            entry.put("kind", scenario.kind());
            entry.put("phase", scenario.phase());
            entry.put("scheduler", scenario.scheduler());
            entry.put("appExecutionRoleArn", roleArn(scenario.parameters(), "AppExecutionRole"));
            entry.put("migratorExecutionRoleArn", roleArn(scenario.parameters(), kind.migratorRole()));
            entry.put("adminExecutionRoleArn", roleArn(scenario.parameters(), kind.adminRole()));
        }
        for (Map.Entry<Path, ArrayNode> index : indexes.entrySet()) {
            write(index.getKey().resolve("index.json"), index.getValue());
        }
        // 既定の directory は照合 script の自己試験が数を固定で確かめる 22 組（app 13）。LOCAL の方式と緊急の入口は別の 7 組（全て app）
        assertThat(indexes.get(OUTPUT)).hasSize(22);
        assertThat(indexes.get(LOGIN_OUTPUT)).hasSize(7).allMatch(entry -> entry.get("kind").asText().equals("app"));
    }

    /**
     * 照合 script に渡す role の ARN。DB の管理者の task を作っていない組では、作った時の role（同じ stack の同じ論理 ID）を渡す（その role と
     * 同じでないことを確かめるため）。
     */
    private static String roleArn(Map<String, String> parameters, String role) {
        if (role.isEmpty()) {
            return "";
        }
        CfnStack stack = CfnFixtures.app(with(parameters, "EnableDatabaseAdminTask", "true"));
        return String.valueOf(stack.resolve(Map.of("Fn::GetAtt", List.of(role, "Arn"))));
    }

    /** 種類ごとに、移行用の image の雛形（infra/ecs）と同じ形になる（置き換えるべき場所と、使う時だけの値の他）。 */
    @Test
    void DBの管理者と点検のtask_definitionは移行用のimageの雛形と1対1で一致する() throws IOException {
        for (String[] pair : new String[][]{{"MigratorAdminTaskDefinition", "task-definition.migrator-admin.json"},
                {"MigratorOpsTaskDefinition", "task-definition.migrator-ops.json"}}) {
            ObjectNode template = read(Path.of("infra", "ecs", pair[1])).deepCopy();
            template.remove(List.of("_usage", "_commandExamples"));
            JsonNode rendered = taskDefinition(CfnFixtures.app(everything(steady())), pair[0]);
            assertThat(normalized(rendered, template)).as(pair[0]).isEqualTo(normalized(template, template));
        }
        // 保全の記録の DB の task は、業務の DB の雛形を写し、接続先と secret を替え、初期管理者・app の password を外した物
        JsonNode journal = taskDefinition(CfnFixtures.app(everything(steady())), "JournalMigratorTaskDefinition");
        assertThat(secrets(journal).keySet()).containsExactly("FLYWAY_USER", "FLYWAY_PASSWORD");
        assertThat(environment(journal, "FLYWAY_URL")).isEqualTo("jdbc:mysql://ses-prod-journal-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/"
                + "privacy_journal?" + TRUST + "&serverTimezone=Asia/Tokyo");
        // DB の管理者の task は、app の利用者（ses_journal_appender）も作るため、その secret の username（--app-user と照合する）と
        // password を、同じ secret の今の値で読む
        JsonNode journalAdmin = taskDefinition(CfnFixtures.app(everything(steady())), "JournalAdminTaskDefinition");
        assertThat(secrets(journalAdmin).keySet()).containsExactly("DB_MASTER_USERNAME", "DB_MASTER_PASSWORD", "MIGRATOR_DB_PASSWORD", "APP_DB_USERNAME",
                "APP_DB_PASSWORD");
        assertThat(secrets(journalAdmin).get("APP_DB_PASSWORD")).matches("arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-journal/journal-app-"
                + "[A-Za-z0-9]{6}:password::");
        assertThat(secrets(journalAdmin).get("APP_DB_USERNAME")).isEqualTo(secrets(journalAdmin).get("APP_DB_PASSWORD").replace(":password::", ":username::"));
        assertThat(environment(journalAdmin, "FLYWAY_URL")).isEqualTo(environment(journal, "FLYWAY_URL"));
    }

    /** DB の証明書の確かめ方（RDS の認証局の一覧）。JVM の既定の一覧には無いため、どの接続にも要る。 */
    private static final String TRUST = "sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12"
            + "&trustCertificateKeyStorePassword=changeit";

    /** 全ての DB の接続（app・移行用・DB の管理者・点検・保全の記録の DB）が、host 1 つで、証明書の検証と RDS の認証局の一覧を持つ。 */
    @Test
    void 全てのDBの接続は証明書を検証しRDSの認証局の一覧を使う() throws IOException {
        CfnStack stack = CfnFixtures.app(everything(steady()));
        Map<String, String> urls = new LinkedHashMap<>();
        urls.put("DB_URL", read(String.valueOf(CfnFixtures.dataFor(everything(steady())).properties("AppDatabaseUrlSecret").get("SecretString"))).path("url").asText());
        urls.put("PRIVACY_JOURNAL_DATASOURCE_URL", environment(taskDefinition(stack, "AppTaskDefinition"), "PRIVACY_JOURNAL_DATASOURCE_URL"));
        for (Kind kind : KINDS.values()) {
            if (!kind.resource().equals("AppTaskDefinition")) {
                urls.put(kind.resource(), environment(taskDefinition(stack, kind.resource()), "FLYWAY_URL"));
            }
        }
        assertThat(urls).hasSize(7);
        urls.forEach((name, url) -> {
            assertThat(url).as(name).startsWith("jdbc:mysql://").contains("?" + TRUST);
            assertThat(ConnectorJUrl.inspect(url, new Properties())).as(name).isEqualTo(ConnectorJUrl.SINGLE_HOST);
            ConnectorJUrl.Effective effective = ConnectorJUrl.effectiveProperties(url, new Properties());
            assertThat(effective.properties()).as(name).containsEntry("sslMode", "VERIFY_IDENTITY")
                    .containsEntry("trustCertificateKeyStoreUrl", "file:/app/rds-ca/rds-ca.p12").containsEntry("trustCertificateKeyStoreType", "PKCS12");
        });
        // 雛形（infra/ecs）の 3 つの移行用の task definition とも同じ
        for (String file : List.of("task-definition.migrator.json", "task-definition.migrator-admin.json", "task-definition.migrator-ops.json")) {
            assertThat(environment(read(Path.of("infra", "ecs", file)), "FLYWAY_URL")).as(file).contains("?" + TRUST);
        }
    }

    /** 初回の準備の間の既定の parameter では、login の方式ごとの雛形そのものになる（置き換えるべき場所だけが違う）。 */
    @Test
    void 初回の準備の間は雛形のtask_definitionと1対1で一致する() throws IOException {
        JsonNode rendered = taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition");
        JsonNode template = read(APP_TEMPLATE);

        assertThat(normalized(rendered, template)).isEqualTo(normalized(template, template));
        // LOCAL の方式は、LOCAL の雛形と 1 対 1（IdP の 5 項目と client の 2 つの secret が無く、LOGIN_MODE だけが違う）
        JsonNode local = taskDefinition(CfnFixtures.app(local(bootstrap())), "AppTaskDefinition");
        JsonNode localTemplate = read(LOCAL_TEMPLATE);
        assertThat(normalized(local, localTemplate)).isEqualTo(normalized(localTemplate, localTemplate));
        assertThat(environment(local, "LOGIN_MODE")).isEqualTo("LOCAL");
        assertThat(environments(local).keySet()).noneMatch(name -> name.startsWith("OIDC_") && !name.equals("OIDC_TENANT_ID"));
        assertThat(secrets(local).keySet()).noneMatch(name -> name.startsWith("OIDC_"));
        assertThat(rendered.path("containerDefinitions").get(0).path("image").asText())
                .isEqualTo("123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-prod-registry/app@" + digest('a'));
        assertThat(rendered.path("containerDefinitions").get(1).path("image").asText())
                .isEqualTo("123456789012.dkr.ecr.ap-northeast-1.amazonaws.com/ses-prod-registry/clamav@" + digest('c'));
        assertThat(environment(rendered, "TRUSTED_PROXIES")).isEqualTo("10.80.0.0/24,10.80.1.0/24");
        assertThat(environment(rendered, "OIDC_ISSUER_URI")).isEqualTo("https://login.example.com/tenant/v2.0");
        assertThat(volume(rendered, "uploads").path("accessPointId")).isNotEqualTo(volume(rendered, "privacy-trust").path("accessPointId"));
    }

    /** SchedulerEnabled の既定は Steady 用の true（2026-12-17 利用者決定）。Bootstrap は false の明示が要り、app へも false が渡る。 */
    @Test
    void schedulerはSteadyの既定で有効でBootstrapでは止まる() throws IOException {
        assertThat(environment(taskDefinition(CfnFixtures.app(steady()), "AppTaskDefinition"), "APP_SCHEDULING_ENABLED"))
                .as("Steady で SchedulerEnabled を書かなければ既定の true").isEqualTo("true");
        assertThat(environment(taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition"), "APP_SCHEDULING_ENABLED"))
                .as("Bootstrap では false").isEqualTo("false");
        // Bootstrap で既定（true）のまま・true の明示は、作成・更新の前の Rules で拒む
        Map<String, String> omitted = bootstrap();
        omitted.remove("SchedulerEnabled");
        assertThat(CfnFixtures.app(omitted).ruleViolations()).anyMatch(text -> text.contains("SchedulerEnabled を false"));
        assertThat(CfnFixtures.app(with(bootstrap(), "SchedulerEnabled", "true")).ruleViolations())
                .anyMatch(text -> text.contains("SchedulerEnabled を false"));
        // Steady で明示的に止めることもできる（DB を戻した直後の確認・drain）
        assertThat(environment(taskDefinition(CfnFixtures.app(with(steady(), "SchedulerEnabled", "false")),
                "AppTaskDefinition"), "APP_SCHEDULING_ENABLED")).isEqualTo("false");
    }

    @Test
    void secretの参照はJSONの鍵まで雛形と一致しそれぞれの役割のsecretだけを指す() throws IOException {
        for (boolean localLogin : List.of(false, true)) {
            JsonNode template = read(localLogin ? LOCAL_TEMPLATE : APP_TEMPLATE);
            JsonNode rendered = taskDefinition(CfnFixtures.app(localLogin ? local(bootstrap()) : bootstrap()), "AppTaskDefinition");
            Map<String, String> actual = secrets(rendered);

            assertThat(actual.keySet()).containsExactlyElementsOf(secrets(template).keySet());
            secrets(template).forEach((name, reference) -> {
                assertThat(reference).as(name).startsWith("arn:aws:secretsmanager:");
                String key = reference.split(":")[7];
                assertThat(actual.get(name)).as(name).matches("arn:aws:secretsmanager:ap-northeast-1:123456789012:secret:ses-prod-data/"
                        + "[A-Za-z0-9_/-]+-[A-Za-z0-9]{6}:" + Pattern.quote(key) + "::");
            });
        }
        // secret の JSON の中に、参照した key がある（自動で作る値の key か、利用者名などの固定の値）
        Map<String, Set<String>> keys = new LinkedHashMap<>();
        for (CfnStack data : List.of(CfnFixtures.data(Map.of()), CfnFixtures.journal(Map.of())))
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
        // DB の管理者（master）の secret は RDS が作り、username と password を持つ
        for (CfnStack data : List.of(CfnFixtures.data(Map.of()), CfnFixtures.journal(Map.of()))) {
            String master = String.valueOf(data.resolve(Map.of("Fn::GetAtt", List.of("Db", "MasterUserSecret.SecretArn")))).split(":")[6];
            keys.put(master.replaceAll("-[A-Za-z0-9]{6}$", ""), Set.of("username", "password"));
        }
        for (Scenario scenario : scenarios()) {
            String resource = KINDS.get(scenario.kind()).resource();
            secrets(taskDefinition(CfnFixtures.app(scenario.parameters()), resource)).forEach((name, reference) -> {
                String[] parts = reference.split(":");
                String secret = parts[6].replaceAll("-[A-Za-z0-9]{6}$", "");
                assertThat(keys).as(name).containsKey(secret);
                assertThat(keys.get(secret)).as("%s の %s", secret, name).contains(parts[7]);
                // 版の ID を指さない。版の label も指さない（いつも今の値）。例外は、DB の管理者の task で替える password の新しい版だけ
                assertThat(reference).as("%s: %s", scenario.file(), name).endsWith(scenario.kind().equals("admin") && scenario.file().contains("rotate")
                        && name.equals(scenario.file().contains("rotate-app") ? "APP_DB_PASSWORD" : "MIGRATOR_DB_PASSWORD") ? ":password:AWSPENDING:" : ":" + parts[7] + "::");
            });
        }
    }

    /** #1527: 覚えた端末の省略は app の既定で認め（何も渡さない）、会社が認めない時は parameter だけで止められる（どの段階でも false が渡る）。 */
    @Test
    void 確認コードの省略を認めるかはparameterで決める() throws IOException {
        for (Map<String, String> given : List.of(bootstrap(), steady(), local(bootstrap()), local(steady()))) {
            assertThat(environments(taskDefinition(CfnFixtures.app(given), "AppTaskDefinition"))).doesNotContainKey("REMEMBERED_DEVICE_ENABLED");
            Map<String, String> refused = new LinkedHashMap<>(given);
            refused.put("RememberedDeviceEnabled", "false");
            CfnStack stack = CfnFixtures.app(refused);
            assertThat(stack.ruleViolations()).isEmpty();
            assertThat(environment(taskDefinition(stack, "AppTaskDefinition"), "REMEMBERED_DEVICE_ENABLED")).isEqualTo("false");
        }
    }

    /** 段階・scheduler・任意の設定の差は、決めた環境変数だけに出る。他は雛形のまま。 */
    @Test
    void 段階や任意の設定の差は決めた設定だけに出る() throws IOException {
        JsonNode oidcInitial = taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition");
        JsonNode localInitial = taskDefinition(CfnFixtures.app(local(bootstrap())), "AppTaskDefinition");
        for (Scenario scenario : scenarios()) {
            if (!scenario.kind().equals("app")) {
                continue;
            }
            JsonNode rendered = taskDefinition(CfnFixtures.app(scenario.parameters()), "AppTaskDefinition");
            Map<String, String> given = scenario.parameters();
            // login の方式ごとの雛形と初回の形から比べる（方式による差は、雛形どうしの差だけ）
            boolean localLogin = given.get("LoginMode").equals("LOCAL");
            JsonNode template = read(localLogin ? LOCAL_TEMPLATE : APP_TEMPLATE);
            JsonNode initial = localLogin ? localInitial : oidcInitial;
            boolean steady = given.get("Phase").equals("Steady");
            Map<String, String> expected = new LinkedHashMap<>(environments(initial));
            expected.put("SECURITY_BOOTSTRAP_EXPIRES_AT", given.getOrDefault("BootstrapExpiresAt", ""));
            if (steady) {
                expected.remove("SECURITY_BOOTSTRAP_ENABLED");
                expected.remove("SECURITY_BOOTSTRAP_EXPIRES_AT");
                expected.put("BREAK_GLASS_USERNAMES", "emergency1");
                expected.put("APP_SCHEDULING_ENABLED", given.getOrDefault("SchedulerEnabled", "true"));
            }
            expected.put("TRUSTED_PROXIES", given.get("AlbSubnetCidrs"));
            Set<String> expectedSecrets = new LinkedHashSet<>(secrets(template).keySet());
            if (given.containsKey("MailEnabled")) {
                expected.putAll(Map.of("SMTP_HOST", "smtp.example.com", "SMTP_PORT", "465", "MAIL_FROM", "ses@example.com", "FREEE_ENABLED", "true",
                        "FREEE_CLIENT_ID", "client-1", "FREEE_REDIRECT_URI", "https://ses.example.com/freee/callback"));
                expected.putAll(Map.of("CALENDAR_GOOGLE_ENABLED", "true", "CALENDAR_GOOGLE_CLIENT_ID", "google-client-1",
                        "CALENDAR_GOOGLE_REDIRECT_URI", "https://ses.example.com/integrations/calendar/google/callback",
                        "CALENDAR_MICROSOFT_ENABLED", "true", "CALENDAR_MICROSOFT_CLIENT_ID", "microsoft-client-1",
                        "CALENDAR_MICROSOFT_REDIRECT_URI", "https://ses.example.com/integrations/calendar/microsoft/callback",
                        "CALENDAR_MICROSOFT_TENANT", "tenant.example.com"));
                expected.putAll(Map.of("PRIVACY_TRUST_KMS_ANCHOR_FILE", "/app/privacy-trust/trust.json", "PRIVACY_TRUST_KMS_MAX_DOCUMENT_AGE", "7d",
                        "BACKUP_QUIESCE_ENABLED", "false", "BACKUP_QUIESCE_DISABLED_TICKET", "CHG-1234",
                        "RESUME_LEDGER_COPY_ALIGNMENT_ENABLED", "true"));
                expectedSecrets.addAll(List.of("SMTP_USERNAME", "SMTP_PASSWORD", "FREEE_CLIENT_SECRET", "FREEE_TOKEN_ENCRYPTION_KEY",
                        "CALENDAR_GOOGLE_CLIENT_SECRET", "CALENDAR_MICROSOFT_CLIENT_SECRET", "CALENDAR_TOKEN_ENCRYPTION_KEY"));
            }
            if (given.containsKey("OidcAcceptedMfaAmr")) {
                expected.putAll(Map.of("OIDC_ACCEPTED_MFA_AMR", "mfa,hwk", "OIDC_ACCEPTED_MFA_ACR", "urn:example:acr:2"));
            }
            // 緊急の入口は、2 つの parameter の値をそのまま渡す（Steady の時だけ）
            if (!given.getOrDefault("EmergencyAccessTicket", "").isEmpty()) {
                assertThat(steady).as(scenario.file()).isTrue();
                expected.putAll(Map.of("EMERGENCY_ACCESS_EXPIRES_AT", given.get("EmergencyAccessExpiresAt"), "EMERGENCY_ACCESS_TICKET", "CHG-1234"));
            }
            // 追加の機能は、使う時だけ、決めた設定だけを足す
            boolean inbound = "true".equals(given.get("EnablePartnerInbound"));
            boolean outbound = "true".equals(given.get("EnablePartnerOutbound"));
            boolean journal = given.containsKey("HoldJournalStackName");
            if ("true".equals(given.get("EnableDataImport"))) {
                expectedSecrets.add("IMPORT_ROW_REFERENCE_HMAC_KEY");
            }
            if (inbound || outbound) {
                expected.put("INTEGRATION_HUB_CRYPTO_CURRENT_KEY_VERSION", "v1");
                expectedSecrets.addAll(List.of("INTEGRATION_HUB_PUBLIC_ID_KEY", "INTEGRATION_HUB_CRYPTO_KEYS_V1", "INTEGRATION_HUB_CRYPTO_CREDENTIAL_HASH_PEPPER"));
            }
            if (inbound) {
                expected.putAll(Map.of("INTEGRATION_HUB_PUBLICAPI_APPROVAL_ALLOWEDCLIENTCIDRS", "203.0.113.64/28,198.51.100.32/28",
                        "INTEGRATION_HUB_SECURITY_TRUSTEDPROXIES", given.get("AlbSubnetCidrs"),
                        "INTEGRATION_HUB_PROVIDER_APPROVEDINBOUNDPROVIDERS", "partner-a,partner-b"));
            }
            if (outbound) {
                expected.putAll(Map.of("INTEGRATION_HUB_PROVIDER_MODE", "HTTPS",
                        "INTEGRATION_HUB_EXTERNALTRANSPORT_APPROVAL_ALLOWEDDESTINATIONS", "api.partner.example.com:443,hook.example.com:443",
                        "INTEGRATION_HUB_TRUSTSTORE_PATH", "/app/integration-trust/partners.p12"));
                expectedSecrets.add("INTEGRATION_HUB_TRUSTSTORE_PASSWORD");
            }
            if (journal) {
                expected.putAll(Map.of("PRIVACY_JOURNAL_DATASOURCE_URL", "jdbc:mysql://ses-prod-journal-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/"
                        + "privacy_journal?" + TRUST, "PRIVACY_JOURNAL_JOURNALID", "ses-prod-journal"));
                expectedSecrets.addAll(List.of("PRIVACY_JOURNAL_DATASOURCE_USERNAME", "PRIVACY_JOURNAL_DATASOURCE_PASSWORD"));
            }
            // 外部システムへの送信の時だけ、証明書の file の置き場所を読むだけで mount する（app と別の access point）
            JsonNode trust = null;
            for (JsonNode volume : rendered.path("volumes")) {
                if (volume.path("name").asText().equals("integration-trust")) {
                    trust = volume;
                }
            }
            assertThat(trust != null).as(scenario.file()).isEqualTo(outbound);
            if (outbound) {
                assertThat(trust.path("efsVolumeConfiguration").path("transitEncryption").asText()).isEqualTo("ENABLED");
                assertThat(trust.path("efsVolumeConfiguration").path("authorizationConfig").path("iam").asText()).isEqualTo("ENABLED");
                assertThat(volume(rendered, "integration-trust").path("accessPointId").asText()).startsWith("fsap-")
                        .isNotEqualTo(volume(rendered, "uploads").path("accessPointId").asText())
                        .isNotEqualTo(volume(rendered, "privacy-trust").path("accessPointId").asText());
                assertThat(container(rendered, "ses-manager").path("mountPoints").toString())
                        .contains("{\"sourceVolume\":\"integration-trust\",\"containerPath\":\"/app/integration-trust\",\"readOnly\":true}");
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

    /** 移行用の task definition も雛形と 1 対 1（雛形の説明の項目だけを除く）。 */
    @Test
    void 移行用のtask_definitionは雛形と1対1で一致する() throws IOException {
        ObjectNode template = read(MIGRATOR_TEMPLATE).deepCopy();
        template.remove(List.of("_usage", "_commandExamples"));

        JsonNode rendered = taskDefinition(CfnFixtures.app(bootstrap()), "MigratorTaskDefinition");

        assertThat(normalized(rendered, template)).isEqualTo(normalized(template, template));
        assertThat(rendered.has("taskRoleArn")).as("移行用の task は AWS の API を使わない").isFalse();
        assertThat(environments(rendered).keySet()).containsExactly("FLYWAY_URL");
        assertThat(secrets(rendered)).hasSize(3).containsKeys("FLYWAY_USER", "FLYWAY_PASSWORD", "ADMIN_INITIAL_PASSWORD");
        assertThat(secrets(taskDefinition(CfnFixtures.app(with(bootstrap(), "IncludeInitialAdminPassword", "false")), "MigratorTaskDefinition")))
                .containsOnlyKeys("FLYWAY_USER", "FLYWAY_PASSWORD");
        assertThat(rendered.path("executionRoleArn")).isNotEqualTo(taskDefinition(CfnFixtures.app(bootstrap()), "AppTaskDefinition").path("executionRoleArn"));
        assertThat(environment(rendered, "FLYWAY_URL")).isEqualTo("jdbc:mysql://ses-prod-data-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/"
                + "ses_manager_db?" + TRUST + "&serverTimezone=Asia/Tokyo");
    }

    /**
     * runbook §1.0 の必須の設定（1〜26 と 43。freee を使う時は 30 まで。31 は明示する）が、どの段階でも task definition に現れる。
     * 6〜12（IdP の 5 項目と client）は OIDC の方式だけで、LOCAL の方式には現れない。44・45（緊急の入口）は、開く組の時だけ置く（ENT-AUTH-F1）。
     * 46〜48（OpenAI 互換 AI provider）は、CloudFormation が {@code AI_PROVIDER=rule} 固定（#724 AI-01）のため名前だけを空で持つ。
     * 49（カレンダー連携の暗号鍵）は Google / Microsoft カレンダーのどちらかを有効にする組だけ現れる（#1481）。
     */
    @Test
    void runbookの必須の設定は全てtask_definitionに現れる() throws IOException {
        Map<Integer, String> rows = requiredSettings();
        // 42（緊急の総スイッチ FEATURE_ENABLEMENT_ALLOWED）は画面「機能の開放」と共に撤去した欠番
        assertThat(rows).hasSize(48).doesNotContainKey(42);
        for (Scenario scenario : scenarios()) {
            if (!scenario.kind().equals("app")) {
                continue;
            }
            JsonNode rendered = taskDefinition(CfnFixtures.app(scenario.parameters()), "AppTaskDefinition");
            Set<String> names = new LinkedHashSet<>(environments(rendered).keySet());
            names.addAll(secrets(rendered).keySet());
            boolean freee = scenario.parameters().getOrDefault("FreeeEnabled", "false").equals("true");
            boolean calendar = scenario.parameters().getOrDefault("CalendarGoogleEnabled", "false").equals("true")
                    || scenario.parameters().getOrDefault("CalendarMicrosoftEnabled", "false").equals("true");
            boolean localLogin = scenario.parameters().get("LoginMode").equals("LOCAL");
            boolean emergencyOpen = !scenario.parameters().getOrDefault("EmergencyAccessTicket", "").isEmpty();
            rows.forEach((number, name) -> {
                boolean oidcOnly = number >= 6 && number <= 12;
                if ((number <= 26 || number <= 30 && freee || number == 31 || number == 43) && !(oidcOnly && localLogin)) {
                    assertThat(names).as("%s: %d 番の設定", scenario.file(), number).contains(name.replace("<VERSION>", "V1"));
                }
                if (oidcOnly && localLogin) {
                    assertThat(names).as("%s: %d 番の設定（OIDC の方式だけ）", scenario.file(), number).doesNotContain(name);
                }
            });
            assertThat(names).contains("TZ", "FILE_SCANNER_HOST", "METRICS_SCRAPER_PASSWORD");
            assertThat(names).doesNotContain("OIDC_ENABLED", "LOCAL_LOGIN_ENABLED");
            assertThat(names.contains(rows.get(44))).as(scenario.file()).isEqualTo(emergencyOpen);
            assertThat(names.contains(rows.get(45))).as(scenario.file()).isEqualTo(emergencyOpen);
            assertThat(names.contains(rows.get(49))).as("%s: 49 番の設定（カレンダー連携）", scenario.file()).isEqualTo(calendar);
            assertThat(environment(rendered, "AI_PROVIDER")).as(scenario.file()).isEqualTo("rule");
            for (int number = 46; number <= 48; number++) {
                assertThat(environment(rendered, rows.get(number)))
                        .as("%s: %d 番の設定は rule の間は空", scenario.file(), number).isEmpty();
                assertThat(secrets(rendered)).as(scenario.file()).doesNotContainKey(rows.get(number));
            }
            assertThat(names).as(scenario.file()).doesNotContain("AI_API_KEY");
            assertThat(environment(rendered, "LOGIN_MODE")).isEqualTo(localLogin ? "LOCAL" : "OIDC");
            assertThat(environment(rendered, "SECURITY_BOOTSTRAP_ENABLED")).isEqualTo(scenario.phase().equals("Initial") ? "true" : null);
        }
    }

    /** DB への接続は、driver の解析でも host が1つで、接続先の証明書を検証する。 */
    @Test
    void DBへの接続はhostが1つで証明書を検証する() throws IOException {
        CfnStack data = CfnFixtures.data(Map.of());
        String url = read(String.valueOf(data.properties("AppDatabaseUrlSecret").get("SecretString"))).path("url").asText();

        assertThat(url).isEqualTo("jdbc:mysql://ses-prod-data-db.abcdefghijkl.ap-northeast-1.rds.amazonaws.com:3306/ses_manager_db"
                + "?" + TRUST + "&useUnicode=true&characterEncoding=utf-8&serverTimezone=Asia/Tokyo");
        for (String each : List.of(url, environment(taskDefinition(CfnFixtures.app(bootstrap()), "MigratorTaskDefinition"), "FLYWAY_URL"))) {
            assertThat(ConnectorJUrl.inspect(each, new Properties())).isEqualTo(ConnectorJUrl.SINGLE_HOST);
            ConnectorJUrl.Effective effective = ConnectorJUrl.effectiveProperties(each, new Properties());
            assertThat(effective.connectorJ()).isTrue();
            assertThat(effective.properties().get("sslMode")).isEqualTo("VERIFY_IDENTITY");
            assertThat(each).doesNotContainIgnoringCase("autoReconnect").doesNotContain("@", "#", "readOnlyPropagatesToServer");
        }
    }

    // ---- 部品

    static JsonNode taskDefinition(CfnStack stack, String resource) {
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

    /** 設定（環境変数・secret・大きさ）と、外部システムの証明書の file の置き場所（使う時だけ）を除いた物。 */
    private static JsonNode withoutSettings(JsonNode definition) {
        ObjectNode copy = definition.deepCopy();
        copy.remove(List.of("cpu", "memory"));
        copy.path("containerDefinitions").forEach(container -> {
            ((ObjectNode) container).remove(List.of("environment", "secrets", "cpu", "memory"));
            ArrayNode mounts = (ArrayNode) container.path("mountPoints");
            for (int i = mounts.size() - 1; i >= 0; i--) {
                if (mounts.get(i).path("sourceVolume").asText().equals("integration-trust")) {
                    mounts.remove(i);
                }
            }
        });
        ArrayNode volumes = (ArrayNode) copy.path("volumes");
        for (int i = volumes.size() - 1; i >= 0; i--) {
            if (volumes.get(i).path("name").asText().equals("integration-trust")) {
                volumes.remove(i);
            }
        }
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

    static void write(Path file, JsonNode json) throws IOException {
        Files.writeString(file, EcsTaskDefinitionJson.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(json) + "\n",
                StandardCharsets.UTF_8);
    }
}
