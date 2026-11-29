package com.ses.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.jar.Manifest;

/**
 * 納品する JAR（{@code mvn -Prelease package}）を {@code prod} 以外の profile と、{@code dev}・{@code test} を含む profile で起動させない
 * （ENT-AWS-P01）。
 *
 * <p>{@code dev}・{@code test} では {@link PasswordEncoderConfig} が平文の password（{@code NoOpPasswordEncoder}）を使い、本番の起動時検査
 * （{@code @Profile("prod")}）も動かない。企業が誤って {@code SPRING_PROFILES_ACTIVE=dev} にした時に、そのまま動き出すのを防ぐ。
 * profile が無い・未知の profile は {@link PasswordEncoderConfig} も止めるが、それは bean を作る時で、その前に DB へ接続し始める
 * （{@code application.yml} の既定は起動時の Flyway が有効）。納品版では DB に触れる前に止める。{@code prod} と他の併用は従来どおり
 * {@link PasswordEncoderConfig} が止める。</p>
 *
 * <ul>
 *   <li>対象: MANIFEST の main attribute {@value #MARKER} が {@code true} の JAR から起動した時だけ（{@code pom.xml} の profile
 *       {@code release} が付ける）。開発の {@code spring-boot:run}・試験・既定の package には印が無く、何もしない。</li>
 *   <li>時期: context を作る前。有効な profile（{@code SPRING_PROFILES_ACTIVE}・group・include・既定の profile）が確定した後
 *       （{@code ConfigDataEnvironmentPostProcessor} の後）で、DB を読む {@code IntegrationHubEnablementBootResolver} より前。</li>
 *   <li>MANIFEST を探せない時は拒む（安全側）。{@code prod} だけの起動は、印の有無を調べずに通す。</li>
 * </ul>
 */
public class ReleaseArtifactProfileGuard implements EnvironmentPostProcessor, Ordered {

    /** release の JAR の印（MANIFEST の main attribute）。 */
    public static final String MARKER = "SES-Release-Artifact";
    /** {@code ConfigDataEnvironmentPostProcessor} の直後（NF05 の起動前の DB の読取りより前）。 */
    public static final int ORDER = ConfigDataEnvironmentPostProcessor.ORDER + 1;

    private static final Profiles PRODUCTION = Profiles.of(PasswordEncoderConfig.PROFILE_PROD);
    private static final Profiles DEVELOPMENT =
            Profiles.of(PasswordEncoderConfig.PROFILE_DEV, PasswordEncoderConfig.PROFILE_TEST);

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        boolean production = environment.acceptsProfiles(PRODUCTION) && !environment.acceptsProfiles(DEVELOPMENT);
        if (production || !isReleaseArtifact(application.getClassLoader())) {
            return;
        }
        throw new IllegalStateException("[release] 納品版は prod profile だけで起動します（dev・test は平文の password を使い、prod 以外では"
                + "本番の起動時検査が動かないため）。SPRING_PROFILES_ACTIVE=prod だけを設定してください。"
                + " active profiles=" + Arrays.toString(environment.getActiveProfiles())
                + " default profiles=" + Arrays.toString(environment.getDefaultProfiles()));
    }

    /**
     * class path のどれかの MANIFEST に印があるか。実行可能 JAR では、外側の JAR（system class loader の class path）の MANIFEST が
     * 親の class loader を通して見える。依存 library の MANIFEST はこの attribute を持たない。
     */
    static boolean isReleaseArtifact(ClassLoader classLoader) {
        Enumeration<URL> manifests;
        try {
            manifests = classLoader.getResources("META-INF/MANIFEST.MF");
        } catch (IOException unreadable) {
            // 印の有無を確かめられない。呼出しは prod だけの起動でない時だけなので、拒む側に倒す
            return true;
        }
        while (manifests.hasMoreElements()) {
            if (marked(manifests.nextElement())) {
                return true;
            }
        }
        return false;
    }

    private static boolean marked(URL manifest) {
        try {
            URLConnection connection = manifest.openConnection();
            connection.setUseCaches(false);
            try (InputStream in = connection.getInputStream()) {
                String value = new Manifest(in).getMainAttributes().getValue(MARKER);
                return value != null && "true".equalsIgnoreCase(value.strip());
            }
        } catch (IOException malformed) {
            // 壊れた依存 library の MANIFEST で開発・試験を止めない。外側の JAR の MANIFEST が壊れていれば java -jar が始まらない
            return false;
        }
    }
}
