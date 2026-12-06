package com.ses.config;

import com.ses.featureenablement.nf05.IntegrationHubEnablementBootResolver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionDatabaseConnectionGuardTest {

    private static final String HOST = "jdbc:mysql://ses-db.example:3306/ses_manager_db";
    private static final String SAFE = HOST + "?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo";

    private final ProductionDatabaseConnectionGuard guard = new ProductionDatabaseConnectionGuard();

    @Test
    void prodでは検証の無い接続を拒みURLを出さない() {
        for (String property : List.of("spring.datasource.url", "spring.datasource.hikari.jdbc-url",
                "spring.datasource.hikari.data-source-properties.url")) {
            MockEnvironment environment = prod().withProperty("spring.datasource.url", SAFE)
                    .withProperty(property, "jdbc:mysql://root:SecretValue1@ses-db.example:3306/ses_manager_db?sslMode=REQUIRED");
            assertThatThrownBy(() -> guard.postProcessEnvironment(environment, new SpringApplication()))
                    .as(property).isInstanceOf(IllegalStateException.class).hasMessageStartingWith("[database]")
                    .hasMessageContaining(property + "(").hasMessageContaining("sslMode").hasMessageContaining("DB へ接続せずに")
                    .hasMessageNotContaining("SecretValue1").hasMessageNotContaining("ses-db.example");
        }
        assertThatCode(() -> guard.postProcessEnvironment(prod().withProperty("spring.datasource.url", SAFE), new SpringApplication()))
                .doesNotThrowAnyException();
    }

    @Test
    void 後から重ねる属性で検証を弱める設定も拒む() {
        MockEnvironment environment = prod().withProperty("spring.datasource.url", SAFE)
                .withProperty("spring.datasource.hikari.data-source-properties.sslMode", "PREFERRED");
        assertThatThrownBy(() -> guard.postProcessEnvironment(environment, new SpringApplication())).isInstanceOf(IllegalStateException.class);
        // data-source-properties にだけ書いた検証では、URL だけで接続する処理（起動の前の読取り・backup の書込み静止）が検証しない
        assertThat(ProductionDatabaseConnectionGuard.violations(prod().withProperty("spring.datasource.url", HOST)
                .withProperty("spring.datasource.hikari.data-source-properties.sslMode", "VERIFY_IDENTITY")))
                .containsExactly("spring.datasource.url(sslMode)");
        // 利用者と password は、ここでは見ない（URL の規則の対象ではない）
        assertThat(ProductionDatabaseConnectionGuard.violations(prod().withProperty("spring.datasource.url", SAFE)
                .withProperty("spring.datasource.hikari.data-source-properties.user", "ses_app"))).isEmpty();
    }

    /** URL を検査しても、別の経路で接続できては意味が無い。 */
    @Test
    void URLを使わない接続と別のdriverを拒む() {
        for (String[] property : List.of(new String[]{"spring.datasource.jndi-name", "java:comp/env/jdbc/x"},
                new String[]{"spring.datasource.hikari.data-source-class-name", "com.mysql.cj.jdbc.MysqlDataSource"},
                new String[]{"spring.datasource.hikari.data-source-jndi", "java:comp/env/jdbc/x"},
                new String[]{"spring.datasource.type", "org.apache.commons.dbcp2.BasicDataSource"},
                new String[]{"spring.datasource.driver-class-name", "com.example.WrappingDriver"},
                new String[]{"spring.datasource.hikari.driver-class-name", "com.example.WrappingDriver"})) {
            MockEnvironment environment = prod().withProperty("spring.datasource.url", SAFE).withProperty(property[0], property[1]);
            assertThat(ProductionDatabaseConnectionGuard.violations(environment)).as(property[0]).containsExactly(property[0] + "(unsupported)");
        }
        assertThat(ProductionDatabaseConnectionGuard.violations(prod().withProperty("spring.datasource.url", SAFE)
                .withProperty("spring.datasource.driver-class-name", "com.mysql.cj.jdbc.Driver")
                .withProperty("spring.datasource.type", "com.zaxxer.hikari.HikariDataSource"))).isEmpty();
        // 環境変数の書き方（relaxed binding）でも迂回できない
        org.springframework.core.env.StandardEnvironment environment = new org.springframework.core.env.StandardEnvironment();
        environment.getPropertySources().replace(org.springframework.core.env.StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new org.springframework.core.env.SystemEnvironmentPropertySource(
                        org.springframework.core.env.StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, java.util.Map.of(
                        "SPRING_DATASOURCE_URL", SAFE, "SPRING_DATASOURCE_HIKARI_JDBCURL", HOST,
                        "SPRING_DATASOURCE_HIKARI_DATASOURCECLASSNAME", "com.mysql.cj.jdbc.MysqlDataSource",
                        "SPRING_DATASOURCE_HIKARI_DATASOURCEPROPERTIES_SSLMODE", "DISABLED")));
        assertThat(ProductionDatabaseConnectionGuard.violations(environment)).hasSizeGreaterThanOrEqualTo(3).anyMatch(text -> text.startsWith(
                "spring.datasource.hikari.jdbc-url(")).anyMatch(text -> text.startsWith("spring.datasource.hikari.data-source-class-name("));
    }

    @Test
    void prodでない時とMySQLでない時は何もしない() {
        assertThatCode(() -> guard.postProcessEnvironment(new MockEnvironment().withProperty("spring.datasource.url", HOST),
                new SpringApplication())).doesNotThrowAnyException();
        MockEnvironment test = new MockEnvironment().withProperty("spring.datasource.url", HOST);
        test.setActiveProfiles("test");
        assertThatCode(() -> guard.postProcessEnvironment(test, new SpringApplication())).doesNotThrowAnyException();
        assertThat(ProductionDatabaseConnectionGuard.violations(prod().withProperty("spring.datasource.url", "jdbc:h2:mem:x;MODE=MySQL"))).isEmpty();
    }

    /** {@code spring.profiles.active} の property ではなく、有効な profile で判定する。 */
    @Test
    void 有効なprofileで判定する() {
        MockEnvironment environment = new MockEnvironment().withProperty("spring.datasource.url", HOST);
        environment.setActiveProfiles("prod");
        assertThat(environment.getProperty("spring.profiles.active")).isNull();
        assertThatThrownBy(() -> guard.postProcessEnvironment(environment, new SpringApplication())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 納品版の検査の後でDBを読む処理より前に動く() {
        assertThat(guard.getOrder()).isGreaterThan(ReleaseArtifactProfileGuard.ORDER).isLessThan(IntegrationHubEnablementBootResolver.ORDER);
    }

    /** 実際の起動の順序で、context を作る前・DB へ接続する前に止まる（{@code spring.factories} に登録されている）。 */
    @Test
    void SpringApplicationの起動でDBへ接続する前に止まる() {
        Marker.created = false;
        assertThatThrownBy(() -> application().run("--spring.profiles.active=prod", "--spring.datasource.url=" + HOST))
                .hasMessageContaining("[database]");
        assertThat(Marker.created).isFalse();
        // 対照: prod でなければ、同じ URL で止まらない
        try (ConfigurableApplicationContext context = application().run("--spring.profiles.active=dev", "--spring.datasource.url=" + HOST)) {
            assertThat(context.isActive()).isTrue();
        }
    }

    /** 配備の手順書・雛形・同梱の検証用の構成が、拒まれない形を書いている。 */
    @Test
    void 手順書と雛形と検証用の構成は拒まれない形を書く() throws Exception {
        String form = "sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12"
                + "&trustCertificateKeyStorePassword=changeit";
        assertThat(Files.readString(Path.of(".kiro/specs/production-launch/deploy-runbook.md"))).contains(form)
                .contains("ProductionDatabaseConnectionGuard");
        assertThat(Files.readString(Path.of("infra/ecs/task-definition.prod.json"))).contains(form);
        String compose = Files.readString(Path.of("infra/ecs/offline/docker-compose.yml"));
        java.util.regex.Matcher url = java.util.regex.Pattern.compile("(?m)^ +DB_URL: (\\S+)$").matcher(compose);
        assertThat(url.find()).isTrue();
        assertThat(ProductionDatabaseConnectionGuard.violations(prod().withProperty("spring.datasource.url", url.group(1)))).isEmpty();
        assertThat(compose).contains("--ssl-cert=").contains("--require-secure-transport=ON");
    }

    private static MockEnvironment prod() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        return environment;
    }

    private static SpringApplication application() {
        SpringApplication application = new SpringApplication(Marker.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setLogStartupInfo(false);
        return application;
    }

    @Configuration
    static class Marker {
        static boolean created;

        Marker() {
            created = true;
        }
    }
}
