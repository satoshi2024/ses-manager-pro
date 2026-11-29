package com.ses.ops.cloudformation;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/** 4 つの stack を、README の順番のとおりに（前の stack の出力を次の stack が読む形で）展開するための値。 */
public final class CfnFixtures {

    public static final String NETWORK = "ses-prod-network";
    public static final String DATA = "ses-prod-data";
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

    static CfnStack registry() {
        return new CfnStack(CfnTemplate.load("20-registry"), REGISTRY, Map.of(), Map.of());
    }

    /** 初回の準備の間（Bootstrap）の 30-app の parameter。 */
    public static Map<String, String> bootstrap() {
        Map<String, String> parameters = common();
        parameters.put("Phase", "Bootstrap");
        parameters.put("BootstrapClientCidr", "203.0.113.10/32");
        parameters.put("BootstrapExpiresAt", inHours(20));
        return parameters;
    }

    /** 通常の運用（Steady）の 30-app の parameter。 */
    public static Map<String, String> steady() {
        Map<String, String> parameters = common();
        parameters.put("Phase", "Steady");
        parameters.put("ClientCidr", "0.0.0.0/0");
        parameters.put("BreakGlassUsernames", "emergency1,emergency2");
        return parameters;
    }

    public static CfnStack app(Map<String, String> parameters) {
        return withSubnets(new CfnStack(CfnTemplate.load("30-app"), APP, parameters, imports()));
    }

    static Map<String, Object> imports() {
        Map<String, Object> imports = new LinkedHashMap<>(data(Map.of()).exports());
        imports.putAll(registry().exports());
        return imports;
    }

    static String inHours(int hours) {
        return OffsetDateTime.now(ZoneOffset.ofHours(9)).plusHours(hours).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"));
    }

    static String digest(char hex) {
        return "sha256:" + String.valueOf(hex).repeat(64);
    }

    static Map<String, String> with(Map<String, String> parameters, String... pairs) {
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
                Map.entry("ClamavImageDigest", digest('c')),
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
