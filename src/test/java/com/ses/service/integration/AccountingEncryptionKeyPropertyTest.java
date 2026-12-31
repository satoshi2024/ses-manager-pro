package com.ses.service.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 会計専用鍵 {@code freee.accounting.token-encryption-key} の実 property 解決（#1717）。
 * application.yml の既定
 * {@code ${FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY:${freee.token-encryption-key}}} を
 * そのまま読み、環境変数相当の property source で専用鍵の有無を切り替える。
 */
class AccountingEncryptionKeyPropertyTest {

    private StandardEnvironment environmentWith(Map<String, Object> envVars) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        // 実環境の環境変数・システムプロパティに左右されないよう外す
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("testEnv", envVars));
        List<PropertySource<?>> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));
        for (PropertySource<?> source : yaml) {
            environment.getPropertySources().addLast(source);
        }
        return environment;
    }

    @Test
    @DisplayName("専用鍵が無ければ共通鍵を使い、旧キー名は残っていないこと")
    void dedicatedAbsent_usesCommonKey() throws IOException {
        StandardEnvironment environment = environmentWith(Map.of(
                "FREEE_TOKEN_ENCRYPTION_KEY", "common-key-0123456789abcdef0123456789"));
        assertThat(environment.getProperty("freee.accounting.token-encryption-key"))
                .isEqualTo("common-key-0123456789abcdef0123456789");
        assertThat(environment.getProperty("freee.token.encryption-key")).isNull();
    }

    @Test
    @DisplayName("専用鍵と共通鍵の両方があれば専用鍵を使うこと")
    void dedicatedPresent_usesDedicatedKey() throws IOException {
        StandardEnvironment environment = environmentWith(Map.of(
                "FREEE_TOKEN_ENCRYPTION_KEY", "common-key-0123456789abcdef0123456789",
                "FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY", "dedicated-key-0123456789abcdef0123"));
        assertThat(environment.getProperty("freee.accounting.token-encryption-key"))
                .isEqualTo("dedicated-key-0123456789abcdef0123");
    }

    @Test
    @DisplayName("専用鍵が空文字なら共通鍵へ戻らず空のままになること（暗号化前・起動時に止める前提）")
    void dedicatedEmpty_doesNotFallBackToCommonKey() throws IOException {
        StandardEnvironment environment = environmentWith(Map.of(
                "FREEE_TOKEN_ENCRYPTION_KEY", "common-key-0123456789abcdef0123456789",
                "FREEE_ACCOUNTING_TOKEN_ENCRYPTION_KEY", ""));
        assertThat(environment.getProperty("freee.accounting.token-encryption-key")).isEmpty();
    }
}
