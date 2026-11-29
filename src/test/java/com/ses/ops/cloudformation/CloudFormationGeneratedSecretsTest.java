package com.ses.ops.cloudformation;

import com.fasterxml.jackson.databind.JsonNode;
import com.ses.config.ProductionSecurityConfigurationValidator;
import com.ses.service.certification.CertificationNumberKeyProviderImpl;
import com.ses.service.compliance.ComplianceGateCredentialKeyProviderImpl;
import com.ses.service.compliance.ComplianceReviewerFingerprintKeyProviderImpl;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Secrets Manager に自動で作らせる値の長さと文字が、app の起動時の検査を満たすこと。template の規則どおりに作った値を、task definition
 * の環境変数の名前で app の部品へ実際に渡して確かめる（原本は code の側）。DB・AWS は使わない。
 */
class CloudFormationGeneratedSecretsTest {

    private static final Random RANDOM = new SecureRandom();

    @Test
    void 自動で作る32文字以上の鍵はappの起動時の検査を通る() {
        Map<String, String> generated = generated();
        // 開発用の既定値の一致・32 文字未満を拒む検査（session・二段階認証の鍵）
        for (String name : List.of("SESSION_HASH_KEY", "MFA_ENCRYPTION_KEY")) {
            assertThat(secretProblems(generated.get(name))).as(name).isEmpty();
        }
        assertThat(secretProblems("x".repeat(31))).as("検査が働いている").isNotEmpty();
        // 先頭の 32 byte を鍵に使う（短いと 0 で埋まる）。開発用の値の目印で始まらない
        assertThat(generated.get("BP_BANK_ACCOUNT_ENCRYPTION_KEY")).matches("[A-Za-z0-9]{32,}");
        assertThat(generated.get("FREEE_TOKEN_ENCRYPTION_KEY")).matches("[A-Za-z0-9]{32,}");
        assertThat(generated.get("BATCH_TOKEN_SECRET")).matches("[A-Za-z0-9]{32,}");
        assertThat(generated.get("PWA_CONTEXT_SECRET")).matches("[A-Za-z0-9]{32,}");
        // Basic 認証の password。区切りの「:」や空白を含まない
        assertThat(generated.get("METRICS_SCRAPER_PASSWORD")).matches("[A-Za-z0-9]{24,}");
        assertThat(generated.values()).doesNotHaveDuplicates();
    }

    /** 32 byte の鍵（base64url、= なし）を、task definition の環境変数の名前で渡し、prod の部品がそのまま読む。 */
    @Test
    void 自動で作る暗号鍵はtask_definitionの環境変数の名前でprodの部品が読む() {
        for (int i = 0; i < 300; i++) {
            StandardEnvironment environment = environment(generated());

            CertificationNumberKeyProviderImpl certification = new CertificationNumberKeyProviderImpl(environment);
            certification.afterPropertiesSet();
            assertThat(certification.getCurrentKeyVersion()).isEqualTo("v1");
            assertThat(certification.getKey("v1")).hasSize(32);

            ComplianceGateCredentialKeyProviderImpl credential = new ComplianceGateCredentialKeyProviderImpl(environment);
            credential.afterPropertiesSet();
            assertThat(credential.getCurrentKeyVersion()).isEqualTo("v1");
            assertThat(credential.getKey("v1")).hasSize(32);

            ComplianceReviewerFingerprintKeyProviderImpl fingerprint = new ComplianceReviewerFingerprintKeyProviderImpl(environment);
            fingerprint.afterPropertiesSet();
            assertThat(fingerprint.getCurrentKeyVersion("default")).isEqualTo("v1");
            assertThat(fingerprint.getKey("default", "v1")).hasSize(32);
        }
        assertThat(new TreeMap<>(lengths())).isEqualTo(new TreeMap<>(Map.ofEntries(
                Map.entry("BATCH_TOKEN_SECRET", 64), Map.entry("SESSION_HASH_KEY", 64), Map.entry("MFA_ENCRYPTION_KEY", 64),
                Map.entry("PWA_CONTEXT_SECRET", 64), Map.entry("BP_BANK_ACCOUNT_ENCRYPTION_KEY", 64), Map.entry("FREEE_TOKEN_ENCRYPTION_KEY", 64),
                Map.entry("METRICS_SCRAPER_PASSWORD", 48), Map.entry("CERTIFICATION_NUMBER_CRYPTO_KEYS_V1", 43),
                Map.entry("COMPLIANCE_GATE_CREDENTIAL_CRYPTO_KEYS_V1", 43), Map.entry("COMPLIANCE_GATE_FINGERPRINT_KEYS_DEFAULT_KEYS_V1", 43))));
    }

    /** 自動で作る secret の名前は、stack の名前と環境変数の名前だけから決まり、重ならない。 */
    @Test
    void secretの名前はstackの名前から決まり重ならない() {
        CfnStack data = CfnFixtures.data(Map.of());
        List<String> names = data.template().ofType("AWS::SecretsManager::Secret").stream()
                .map(id -> String.valueOf(data.properties(id).get("Name"))).toList();

        assertThat(names).doesNotHaveDuplicates().allMatch(name -> name.matches("ses-prod-data/[A-Za-z0-9_/-]+"));
        assertThat(names).contains("ses-prod-data/oidc", "ses-prod-data/smtp", "ses-prod-data/freee", "ses-prod-data/db-app",
                "ses-prod-data/db-app-url", "ses-prod-data/db-migrator", "ses-prod-data/initial-admin");
    }

    /** app の secret（JSON の key = 環境変数の名前）を規則どおりに作る。 */
    private static Map<String, String> generated() {
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, String> values = new LinkedHashMap<>();
        appSecrets(data).forEach((name, id) -> values.put(name, CfnFixtures.generate(data, id, RANDOM)));
        return values;
    }

    private static Map<String, Integer> lengths() {
        CfnStack data = CfnFixtures.data(Map.of());
        Map<String, Integer> lengths = new LinkedHashMap<>();
        appSecrets(data).forEach((name, id) ->
                lengths.put(name, (Integer) asMap(data.properties(id).get("GenerateSecretString")).get("PasswordLength")));
        return lengths;
    }

    private static Map<String, String> appSecrets(CfnStack data) {
        Map<String, String> ids = new LinkedHashMap<>();
        for (String id : data.template().ofType("AWS::SecretsManager::Secret")) {
            String name = String.valueOf(data.properties(id).get("Name"));
            if (name.startsWith("ses-prod-data/app/")) {
                String key = String.valueOf(asMap(data.properties(id).get("GenerateSecretString")).get("GenerateStringKey"));
                assertThat(name).as("secret の名前の末尾は JSON の key と同じ").isEqualTo("ses-prod-data/app/" + key);
                ids.put(key, id);
            }
        }
        return ids;
    }

    /** task definition の環境変数と、参照する secret の値を持つ、prod の Environment。 */
    private static StandardEnvironment environment(Map<String, String> generated) {
        JsonNode container = EcsTaskDefinitionJson.render(CfnFixtures.app(CfnFixtures.steady()).properties("AppTaskDefinition"))
                .path("containerDefinitions").get(0);
        Map<String, Object> variables = new LinkedHashMap<>();
        container.path("environment").forEach(entry -> variables.put(entry.path("name").asText(), entry.path("value").asText()));
        container.path("secrets").forEach(entry -> {
            String value = generated.get(entry.path("name").asText());
            if (value != null) {
                variables.put(entry.path("name").asText(), value);
            }
        });
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        environment.setActiveProfiles("prod");
        // 環境変数の短い名前を property に結び付ける yml（application.yml は prod の時も読まれ、application-prod.yml が優先する）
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

    private static List<String> secretProblems(String value) {
        List<String> errors = new ArrayList<>();
        // validateSecret は field を使わないため、依存を持たない instance で呼ぶ
        ProductionSecurityConfigurationValidator validator = org.mockito.Mockito.mock(ProductionSecurityConfigurationValidator.class);
        ReflectionTestUtils.invokeMethod(validator, "validateSecret", errors, value, "dev-only-change-this-session-key", "key");
        return errors;
    }
}
