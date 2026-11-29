package com.ses.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-A: MFA の鍵の輪番の鍵（{@code app.security.mfa.keyring.<version>}）を環境変数 {@code MFA_KEYRING_V2}・{@code MFA_KEYRING_V3}
 * から束縛できること。task definition の照合が {@code APP_SECURITY_*} の正規名を拒むため、短い名前だけが経路になる。実物の
 * {@code application.yml} と、{@code application-prod.yml} を重ねた prod の両方で確かめる。
 */
class MfaKeyringBindingTest {

    private static final String KEY_V2 = "keyring-v2-0123456789abcdef0123456789";
    private static final String KEY_V3 = "keyring-v3-0123456789abcdef0123456789";

    @Test
    void 環境変数の鍵がversionごとに束縛されcurrentの鍵はそのまま残る() throws IOException {
        for (List<String> yml : layers()) {
            MfaSecurityProperties bound = bind(yml, Map.of("MFA_ENCRYPTION_KEY", "encryption-key-v1-0123456789abcdef",
                    "MFA_KEYRING_V2", KEY_V2, "MFA_KEYRING_V3", KEY_V3, "MFA_CURRENT_KEY_VERSION", "v2"));
            assertThat(bound.getKeyring()).as(yml.toString()).containsEntry("v2", KEY_V2).containsEntry("v3", KEY_V3);
            assertThat(bound.getCurrentKeyVersion()).isEqualTo("v2");
            assertThat(bound.getEncryptionKey()).as("v1 の鍵は輪番の後も復号に要る")
                    .isEqualTo("encryption-key-v1-0123456789abcdef");
        }
    }

    @Test
    void 片方だけを与えればもう片方は空になる() throws IOException {
        for (List<String> yml : layers()) {
            MfaSecurityProperties bound = bind(yml, Map.of("MFA_KEYRING_V2", KEY_V2));
            assertThat(bound.getKeyring()).as(yml.toString()).containsEntry("v2", KEY_V2);
            assertThat(bound.getKeyring().get("v3")).as(yml.toString()).isNullOrEmpty();
        }
    }

    /** 指定しない時は、どの version も「無い」と同じ（空の値だけ）で、既定の現行 version は v1 のまま。 */
    @Test
    void 指定しなければ鍵は無く既定のv1のまま() throws IOException {
        for (List<String> yml : layers()) {
            MfaSecurityProperties bound = bind(yml, Map.of());
            assertThat(bound.getKeyring().values()).as(yml.toString()).allSatisfy(key -> assertThat(key).isBlank());
            assertThat(bound.getCurrentKeyVersion()).isEqualTo("v1");
        }
    }

    private static List<List<String>> layers() {
        return List.of(List.of("application.yml"), List.of("application-prod.yml", "application.yml"));
    }

    /** 優先の高い順（環境変数 → 渡した順の yml）の Environment から束縛する（OidcAcceptedMfaClaimBindingTest と同じ）。 */
    private static MfaSecurityProperties bind(List<String> ymls, Map<String, String> env) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new LinkedHashMap<>(env)));
        for (String yml : ymls) {
            for (PropertySource<?> source : new YamlPropertySourceLoader().load(yml, new ClassPathResource(yml))) {
                sources.addLast(source);
            }
        }
        return Binder.get(environment).bind("app.security.mfa", MfaSecurityProperties.class).get();
    }
}
