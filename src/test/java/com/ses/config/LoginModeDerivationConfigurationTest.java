package com.ses.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-F1 裁定1: {@code application-prod.yml} は {@code app.security.oidc.enabled}・{@code local-login-enabled} を
 * {@code LOGIN_MODE} だけから導く（配備の設定で別に与えない）。{@code OIDC}・{@code LOCAL} が一方を開き、未設定・未知の値は両方を閉じる
 * （起動時検査が方式の誤りとして拒む）。試験の {@code application-test.yml} は使わない（本番の設定の file そのものを読む）。
 */
class LoginModeDerivationConfigurationTest {

    @Test
    void 本番の設定は方式からOIDCと通常のlocal_loginの2つを導く() throws IOException {
        assertDerived("OIDC", true, false);
        assertDerived("LOCAL", false, true);
        // 表記の違い（小文字・空白）は ProductionLoginModeValidatorTest が起動の拒否で確かめる（Spring Boot の緩い名前の照合に頼らない）
        for (String other : new String[]{null, "", "BOTH"}) {
            assertDerived(other, false, false);
        }
    }

    @Test
    void 本番の設定はLOGIN_MODEの環境変数だけを読み導く値の環境変数を持たない() throws IOException {
        StandardEnvironment environment = productionEnvironment(Map.of("LOGIN_MODE", "LOCAL"));
        assertThat(environment.getProperty("app.security.login-mode")).isEqualTo("LOCAL");
        String raw = new String(new ClassPathResource("application-prod.yml").getInputStream().readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain("${OIDC_ENABLED").doesNotContain("${LOCAL_LOGIN_ENABLED");
    }

    private static void assertDerived(String mode, boolean oidc, boolean local) throws IOException {
        Map<String, Object> variables = new HashMap<>();
        if (mode != null) {
            variables.put("LOGIN_MODE", mode);
        }
        StandardEnvironment environment = productionEnvironment(variables);
        assertThat(environment.getProperty("app.security.oidc.enabled", Boolean.class)).as("%s oidc", mode).isEqualTo(oidc);
        assertThat(environment.getProperty("app.security.oidc.local-login-enabled", Boolean.class)).as("%s local", mode)
                .isEqualTo(local);
    }

    private static StandardEnvironment productionEnvironment(Map<String, Object> variables) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        List<PropertySource<?>> production = new YamlPropertySourceLoader().load("application-prod.yml",
                new ClassPathResource("application-prod.yml"));
        production.forEach(environment.getPropertySources()::addLast);
        return environment;
    }
}
