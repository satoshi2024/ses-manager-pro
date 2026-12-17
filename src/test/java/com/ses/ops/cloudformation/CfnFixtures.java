package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/** 4 つの stack を、README の順番のとおりに（前の stack の出力を次の stack が読む形で）展開するための値。 */
public final class CfnFixtures {

    public static final String NETWORK = "ses-prod-network";
    public static final String DATA = "ses-prod-data";
    public static final String JOURNAL = "ses-prod-journal";
    public static final String REGISTRY = "ses-prod-registry";
    public static final String APP = "ses-prod-app";

    static final String VPC = "vpc-0aaaaaaaaaaaaaaaa";
    static final String ALB_A = "subnet-0a1b00000000000a1";
    static final String ALB_B = "subnet-0a1b00000000000b2";
    static final String APP_A = "subnet-0a2b00000000000a1";
    static final String APP_B = "subnet-0a2b00000000000b2";
    static final String DB_A = "subnet-0a3b00000000000a1";
    static final String DB_B = "subnet-0a3b00000000000b2";
    private static final Map<String, String> ZONES = Map.of(ALB_A, "ap-northeast-1a", ALB_B, "ap-northeast-1c",
            APP_A, "ap-northeast-1a", APP_B, "ap-northeast-1c", DB_A, "ap-northeast-1a", DB_B, "ap-northeast-1c");

    private CfnFixtures() {
    }

    static CfnStack network(Map<String, String> overrides) {
        return new CfnStack(CfnTemplate.load("00-network"), NETWORK, overrides, Map.of());
    }

    public static CfnStack data(Map<String, String> overrides) {
        Map<String, String> parameters = new LinkedHashMap<>(Map.of("VpcId", VPC, "AppSubnetA", APP_A, "AppSubnetB", APP_B,
                "DbSubnetA", DB_A, "DbSubnetB", DB_B));
        parameters.putAll(overrides);
        return withSubnets(new CfnStack(CfnTemplate.load("10-data"), DATA, parameters, Map.of()));
    }

    /** 保全の記録の DB（使う時だけ作る stack）。 */
    public static CfnStack journal(Map<String, String> overrides) {
        Map<String, String> parameters = new LinkedHashMap<>(Map.of("VpcId", VPC, "DbSubnetA", DB_A, "DbSubnetB", DB_B));
        parameters.putAll(overrides);
        return withSubnets(new CfnStack(CfnTemplate.load("15-hold-journal"), JOURNAL, parameters, Map.of()));
    }

    static CfnStack registry() {
        return new CfnStack(CfnTemplate.load("20-registry"), REGISTRY, Map.of(), Map.of());
    }

    /** 初回の準備の間（Bootstrap）の 30-app の parameter。 */
    public static Map<String, String> bootstrap() {
        Map<String, String> parameters = common();
        parameters.put("Phase", "Bootstrap");
        parameters.put("BootstrapClientCidr", "203.0.113.10/32");
        parameters.put("BootstrapExpiresAt", inHours(20));
        // SchedulerEnabled の既定は Steady 用の true。Bootstrap では false の明示が要る（template の Rules）
        parameters.put("SchedulerEnabled", "false");
        return parameters;
    }

    /** login の方式が OIDC の時だけ書く 30-app の parameter（LOCAL の時は全て空）。 */
    public static final List<String> OIDC_PARAMETERS = List.of("OidcIssuerUri", "OidcAuthorizationUri", "OidcTokenUri", "OidcJwkSetUri",
            "OidcUserInfoUri", "OidcAcceptedMfaAmr", "OidcAcceptedMfaAcr");

    /** 同じ組を、login の方式を LOCAL（パスワードと認証アプリ。IdP を使わない）にして作る。 */
    public static Map<String, String> local(Map<String, String> parameters) {
        Map<String, String> result = with(parameters, "LoginMode", "LOCAL");
        OIDC_PARAMETERS.forEach(result::remove);
        return result;
    }

    /**
     * 緊急の入口を開く 2 つの parameter。期限は今から 3 時間 50 分後（照合 script は、照合する時から 4 時間以内の未来だけを通す。
     * 展開した後に照合するため、その間の時間の分だけ短くする）。
     */
    public static String[] emergency() {
        return new String[]{"EmergencyAccessExpiresAt", inMinutes(230), "EmergencyAccessTicket", "CHG-1234"};
    }

    /** 通常の運用（Steady）の 30-app の parameter。 */
    public static Map<String, String> steady() {
        Map<String, String> parameters = common();
        parameters.put("Phase", "Steady");
        parameters.put("ClientCidr", "0.0.0.0/0");
        parameters.put("BreakGlassUsernames", "emergency1");
        return parameters;
    }

    public static CfnStack app(Map<String, String> parameters) {
        return withSubnets(new CfnStack(CfnTemplate.load("30-app"), APP, parameters, imports(parameters)));
    }

    /** 30-app の parameter に合わせて有効にした 10-data。使わない機能の出力は無い（既定の 30-app が読めば、展開に失敗する）。 */
    public static CfnStack dataFor(Map<String, String> parameters) {
        Map<String, String> options = new LinkedHashMap<>();
        copy(parameters, "EnableDataImport", options, "EnableDataImport");
        copy(parameters, "EnablePartnerInbound", options, "EnablePartnerIntegration");
        copy(parameters, "EnablePartnerOutbound", options, "EnablePartnerIntegration");
        copy(parameters, "EnableOperationsTask", options, "EnableOperationsTask");
        return data(options);
    }

    private static void copy(Map<String, String> from, String name, Map<String, String> to, String target) {
        if ("true".equals(from.get(name))) {
            to.put(target, "true");
        }
    }

    static Map<String, Object> imports(Map<String, String> parameters) {
        Map<String, Object> imports = new LinkedHashMap<>(dataFor(parameters).exports());
        imports.putAll(registry().exports());
        if (!parameters.getOrDefault("HoldJournalStackName", "").isEmpty()) {
            imports.putAll(journal(Map.of()).exports());
        }
        return imports;
    }

    /** 追加の機能の組（名前 → 30-app に足す parameter）。 */
    public static final String[] DATA_IMPORT = {"EnableDataImport", "true"};
    public static final String[] PARTNER_INBOUND = {"EnablePartnerInbound", "true", "PartnerCidr", "203.0.113.64/28", "PartnerCidr2",
            "198.51.100.32/28", "PartnerInboundProviders", "partner-a,partner-b"};
    public static final String[] PARTNER_OUTBOUND = {"EnablePartnerOutbound", "true", "PartnerDestinations",
            "api.partner.example.com:443,hook.example.com:443", "PartnerTruststoreFile", "/app/integration-trust/partners.p12"};
    public static final String[] HOLD_JOURNAL = {"HoldJournalStackName", JOURNAL};
    public static final String[] ADMIN_TASK = {"EnableDatabaseAdminTask", "true"};
    public static final String[] OPERATIONS_TASK = {"EnableOperationsTask", "true"};

    /**
     * 30-app の app の task definition の環境変数と、参照する secret の値（渡した物だけ）を持つ、prod の Environment。環境変数の短い名前を
     * property に結び付ける yml も読む（application.yml は prod の時も読まれ、application-prod.yml が優先する）。
     */
    public static StandardEnvironment appEnvironment(Map<String, String> parameters, Map<String, String> secretValues) {
        JsonNode container = EcsTaskDefinitionJson.render(app(parameters).properties("AppTaskDefinition")).path("containerDefinitions").get(0);
        Map<String, Object> variables = new LinkedHashMap<>();
        container.path("environment").forEach(entry -> variables.put(entry.path("name").asText(), entry.path("value").asText()));
        container.path("secrets").forEach(entry -> {
            String value = secretValues.get(entry.path("name").asText());
            if (value != null) {
                variables.put(entry.path("name").asText(), value);
            }
        });
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        environment.setActiveProfiles("prod");
        for (String yml : List.of("application-prod.yml", "application.yml")) {
            try {
                new YamlPropertySourceLoader().load(yml, new ClassPathResource(yml)).stream()
                        .filter(source -> source.getProperty("spring.config.activate.on-profile") == null)
                        .forEach(environment.getPropertySources()::addLast);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        assertThat(Set.of(environment.getActiveProfiles())).containsExactly("prod");
        return environment;
    }

    /** 10-data（使う時だけの物を含む）の自動で作る secret を規則どおりに作った値（JSON の key ＝ 環境変数の名前 → 値）。 */
    public static Map<String, String> generatedAppSecrets(Random random) {
        CfnStack data = data(Map.of());
        Map<String, String> values = new LinkedHashMap<>();
        for (String id : data.template().ofType("AWS::SecretsManager::Secret")) {
            Object generate = data.properties(id).get("GenerateSecretString");
            if (String.valueOf(data.properties(id).get("Name")).startsWith(DATA + "/app/") && generate != null) {
                values.put(String.valueOf(asMap(generate).get("GenerateStringKey")), generate(data, id, random));
            }
        }
        return values;
    }

    /** 追加の機能を全て使う組。 */
    public static Map<String, String> everything(Map<String, String> parameters) {
        Map<String, String> result = parameters;
        for (String[] pairs : java.util.List.of(DATA_IMPORT, PARTNER_INBOUND, PARTNER_OUTBOUND, HOLD_JOURNAL, ADMIN_TASK, OPERATIONS_TASK)) {
            result = with(result, pairs);
        }
        return result;
    }

    static String inHours(int hours) {
        return inMinutes(hours * 60);
    }

    static String inMinutes(int minutes) {
        return OffsetDateTime.now(ZoneOffset.ofHours(9)).plusMinutes(minutes).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"));
    }

    static String digest(char hex) {
        return "sha256:" + String.valueOf(hex).repeat(64);
    }

    public static Map<String, String> with(Map<String, String> parameters, String... pairs) {
        Map<String, String> result = new LinkedHashMap<>(parameters);
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(pairs[i], pairs[i + 1]);
        }
        return result;
    }

    /** {@code GenerateSecretString} の規則どおりの値（英数字だけ。既定で大文字・小文字・数字を1つ以上含む）。 */
    public static String generate(CfnStack stack, String secret, Random random) {
        Map<String, Object> rule = asMap(stack.properties(secret).get("GenerateSecretString"));
        assertThat(rule).as(secret).containsEntry("ExcludePunctuation", true)
                .doesNotContainKeys("ExcludeUppercase", "ExcludeLowercase", "ExcludeNumbers", "IncludeSpace", "RequireEachIncludedType", "ExcludeCharacters");
        int length = (Integer) rule.get("PasswordLength");
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        while (true) {
            StringBuilder value = new StringBuilder();
            for (int i = 0; i < length; i++) {
                value.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            if (value.toString().matches("(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9]).*")) {
                return value.toString();
            }
        }
    }

    private static Map<String, String> common() {
        return new LinkedHashMap<>(Map.ofEntries(
                Map.entry("DataStackName", DATA), Map.entry("RegistryStackName", REGISTRY), Map.entry("VpcId", VPC),
                Map.entry("AlbSubnetA", ALB_A), Map.entry("AlbSubnetB", ALB_B),
                Map.entry("AppSubnetA", APP_A), Map.entry("AppSubnetB", APP_B),
                Map.entry("AlbSubnetCidrs", "10.80.0.0/24,10.80.1.0/24"),
                Map.entry("PublicHostName", "ses.example.com"),
                Map.entry("CertificateArn", "arn:aws:acm:ap-northeast-1:123456789012:certificate/00000000-0000-0000-0000-000000000000"),
                Map.entry("AppImageDigest", digest('a')), Map.entry("MigratorImageDigest", digest('b')),
                Map.entry("ClamavImageDigest", digest('c')), Map.entry("LoginMode", "OIDC"),
                Map.entry("OidcIssuerUri", "https://login.example.com/tenant/v2.0"),
                Map.entry("OidcAuthorizationUri", "https://login.example.com/tenant/oauth2/v2.0/authorize"),
                Map.entry("OidcTokenUri", "https://login.example.com/tenant/oauth2/v2.0/token"),
                Map.entry("OidcJwkSetUri", "https://login.example.com/tenant/discovery/v2.0/keys"),
                Map.entry("OidcUserInfoUri", "https://graph.example.com/oidc/userinfo")));
    }

    private static CfnStack withSubnets(CfnStack stack) {
        ZONES.forEach((subnet, zone) -> {
            stack.awsAttribute(subnet, "VpcId", VPC);
            stack.awsAttribute(subnet, "AvailabilityZone", zone);
        });
        return stack;
    }
}
