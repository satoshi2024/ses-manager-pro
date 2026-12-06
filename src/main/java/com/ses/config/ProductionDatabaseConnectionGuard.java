package com.ses.config;

import com.ses.common.jdbc.MySqlConnectionRules;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * prod では、業務の DB への通信を暗号化し、接続先の証明書を検証する設定（{@code sslMode=VERIFY_IDENTITY}）でなければ起動しない（ENT-AWS-P34）。
 * 規則は {@link MySqlConnectionRules}。
 *
 * <ul>
 *   <li>時期: context を作る前で、<b>最初に DB へ接続する前</b>（NF05 の起動前の読取り {@code IntegrationHubEnablementBootResolver} は
 *       context の前に接続する）。検査が接続の後では、利用者名と password を検証していない相手へ送り終えている。</li>
 *   <li>対象: {@code spring.datasource.url}・{@code spring.datasource.hikari.jdbc-url}・data-source-properties の {@code url}。
 *       data-source-properties は driver が URL の後に重ねるため、重ねた後の属性で判定する。URL を使わない接続（JNDI・DataSource の class・
 *       Hikari でない pool）と、MySQL の URL に別の driver を使う設定も、判定できないため拒む。</li>
 *   <li>prod の判定は {@code Environment.acceptsProfiles}。MySQL の URL でなければ対象外（試験の H2。納品する JAR は MySQL の driver しか
 *       持たない）。</li>
 * </ul>
 * 例外の文言には property 名と違反の種類だけを出し、URL（認証情報を含み得る）は出さない。
 */
public class ProductionDatabaseConnectionGuard implements EnvironmentPostProcessor, Ordered {

    /** 納品版の profile の検査の直後（DB を読む処理より前）。 */
    public static final int ORDER = ReleaseArtifactProfileGuard.ORDER + 1;

    private static final String DATA_SOURCE_PROPERTIES = "spring.datasource.hikari.data-source-properties";
    private static final List<String> URL_PROPERTIES = List.of("spring.datasource.url", "spring.datasource.hikari.jdbc-url");
    /** URL を使わない接続の設定（在れば拒む）。 */
    private static final List<String> WITHOUT_URL = List.of("spring.datasource.jndi-name", "spring.datasource.hikari.data-source-jndi",
            "spring.datasource.hikari.data-source-class-name");
    private static final String POOL = "com.zaxxer.hikari.HikariDataSource";
    private static final List<String> DRIVERS = List.of("spring.datasource.driver-class-name", "spring.datasource.hikari.driver-class-name");
    private static final String DRIVER = "com.mysql.cj.jdbc.Driver";

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.acceptsProfiles(Profiles.of(PasswordEncoderConfig.PROFILE_PROD))) {
            return;
        }
        List<String> violations = violations(environment);
        if (!violations.isEmpty()) {
            throw new IllegalStateException("[database] DB への通信の暗号化と接続先の証明書の検証が確かめられないため、DB へ接続せずに起動を中止します: "
                    + String.join("、", violations) + "。DB_URL は jdbc:mysql://<host>:3306/<schema>?sslMode=VERIFY_IDENTITY&"
                    + "trustCertificateKeyStoreUrl=file:/app/rds-ca/rds-ca.p12&trustCertificateKeyStoreType=PKCS12&"
                    + "trustCertificateKeyStorePassword=changeit&... の形で書きます（deploy-runbook §1.0 の 1）");
        }
    }

    /** {@code property 名(違反の種類,…)} の一覧（空なら適合）。 */
    static List<String> violations(Environment environment) {
        Binder binder = Binder.get(environment);
        Map<String, String> dataSourceProperties = binder
                .bind(DATA_SOURCE_PROPERTIES, Bindable.mapOf(String.class, String.class)).orElse(Map.of());
        Properties driverInfo = new Properties();
        Map<String, String> urls = new LinkedHashMap<>();
        dataSourceProperties.forEach((name, value) -> {
            if (name == null || value == null) {
                return;
            }
            if ("url".equalsIgnoreCase(name)) {
                urls.put(DATA_SOURCE_PROPERTIES + ".url", value);
            } else if (!"user".equalsIgnoreCase(name) && !"password".equalsIgnoreCase(name)) {
                driverInfo.setProperty(name, value);
            }
        });
        for (String property : URL_PROPERTIES) {
            String url = value(binder, property);
            if (url != null) {
                urls.put(property, url);
            }
        }
        List<String> violations = new ArrayList<>();
        boolean mysql = false;
        for (Map.Entry<String, String> entry : urls.entrySet()) {
            List<String> found = MySqlConnectionRules.violations(entry.getValue(), driverInfo);
            boolean other = found.equals(List.of(MySqlConnectionRules.NOT_MYSQL));
            mysql |= !other;
            if (!found.isEmpty() && !other) {
                violations.add(entry.getKey() + "(" + String.join(",", found) + ")");
            }
        }
        for (String property : WITHOUT_URL) {
            if (value(binder, property) != null) {
                violations.add(property + "(unsupported)");
            }
        }
        String pool = value(binder, "spring.datasource.type");
        if (pool != null && !pool.equals(POOL)) {
            violations.add("spring.datasource.type(unsupported)");
        }
        for (String property : DRIVERS) {
            String driver = value(binder, property);
            if (mysql && driver != null && !driver.equals(DRIVER)) {
                violations.add(property + "(unsupported)");
            }
        }
        return violations;
    }

    private static String value(Binder binder, String property) {
        String value = binder.bind(property, String.class).orElse(null);
        return value == null || value.isBlank() ? null : value.strip();
    }
}
