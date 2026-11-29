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
 * MFA assurance の許可値（{@code app.security.oidc.accepted-mfa-amr}・{@code accepted-mfa-acr}）の環境変数
 * {@code OIDC_ACCEPTED_MFA_AMR}・{@code OIDC_ACCEPTED_MFA_ACR} からの束縛。実物の {@code application.yml}（dev・test の土台）と
 * {@code application-prod.yml} を重ねた prod の両方で確かめる。
 */
class OidcAcceptedMfaClaimBindingTest {

    private static final String ACR_URI = "http://schemas.openid.net/pape/policies/2007/06/multi-factor";

    @Test
    void 指定しなければOidcSecurityPropertiesの既定と同じ値になる() throws IOException {
        OidcSecurityProperties defaults = new OidcSecurityProperties();
        for (List<String> yml : layers()) {
            OidcSecurityProperties bound = bind(yml, Map.of());
            assertThat(bound.getAcceptedMfaAmr()).as(yml.toString())
                    .containsExactlyInAnyOrderElementsOf(defaults.getAcceptedMfaAmr())
                    .containsExactlyInAnyOrder("mfa", "otp", "fido", "fido2");
            assertThat(bound.getAcceptedMfaAcr()).as(yml.toString()).isEqualTo(defaults.getAcceptedMfaAcr()).isEmpty();
        }
    }

    /** 既定に足すのではなく置き換わる（既定の otp 等が残ると、許可値を狭められない）。前後の空白は除く。 */
    @Test
    void カンマ区切りの値は前後の空白を除いて既定の値と置き換わる() throws IOException {
        for (List<String> yml : layers()) {
            OidcSecurityProperties bound = bind(yml, Map.of("OIDC_ACCEPTED_MFA_AMR", " mfa , hwk ",
                    "OIDC_ACCEPTED_MFA_ACR", " " + ACR_URI + " ,urn:example:acr:mfa"));
            assertThat(bound.getAcceptedMfaAmr()).as(yml.toString()).containsExactlyInAnyOrder("mfa", "hwk");
            assertThat(bound.getAcceptedMfaAcr()).as(yml.toString())
                    .containsExactlyInAnyOrder(ACR_URI, "urn:example:acr:mfa");
        }
    }

    @Test
    void 空の値は空の集合になる() throws IOException {
        for (List<String> yml : layers()) {
            OidcSecurityProperties bound = bind(yml, Map.of("OIDC_ACCEPTED_MFA_AMR", "", "OIDC_ACCEPTED_MFA_ACR", ""));
            assertThat(bound.getAcceptedMfaAmr()).as(yml.toString()).isEmpty();
            assertThat(bound.getAcceptedMfaAcr()).as(yml.toString()).isEmpty();
        }
    }

    /** 空白だけ・カンマだけの値は空の値の集合になる（prod の起動時検査と login の判定は、空の値を許可値と数えない）。 */
    @Test
    void 空白とカンマだけの値は空白以外の値を持たない() throws IOException {
        for (String blank : List.of(" ", ",", " , ")) {
            assertThat(bind(layers().get(1), Map.of("OIDC_ACCEPTED_MFA_AMR", blank)).getAcceptedMfaAmr()).as(blank)
                    .allSatisfy(value -> assertThat(value).isBlank());
        }
    }

    private static List<List<String>> layers() {
        return List.of(List.of("application.yml"), List.of("application-prod.yml", "application.yml"));
    }

    /** 優先の高い順（環境変数 → 渡した順の yml）の Environment から束縛する。 */
    private static OidcSecurityProperties bind(List<String> ymls, Map<String, String> env) throws IOException {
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
        return Binder.get(environment).bind("app.security.oidc", OidcSecurityProperties.class).get();
    }
}
