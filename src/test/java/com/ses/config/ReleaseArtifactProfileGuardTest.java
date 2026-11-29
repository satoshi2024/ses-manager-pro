package com.ses.config;

import com.ses.featureenablement.nf05.IntegrationHubEnablementBootResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 納品する JAR（MANIFEST に {@code SES-Release-Artifact: true} を持つ）は {@code dev}・{@code test} profile でも、{@code prod} の無い
 * profile でも起動しない。企業が誤って {@code SPRING_PROFILES_ACTIVE=dev} にした時に平文の password（{@code NoOpPasswordEncoder}）で
 * 動き出すことと、設定し忘れ・綴りの誤りで DB に触れてから止まることを防ぐ。
 */
class ReleaseArtifactProfileGuardTest {

    @TempDir
    Path directory;

    private final ReleaseArtifactProfileGuard guard = new ReleaseArtifactProfileGuard();

    @ParameterizedTest
    @ValueSource(strings = {"dev", "test", "prod,dev", "dev,prod", "test,staging", "staging", "production", "Prod", "",
            "prod,staging", "staging,prod"})
    void releaseのJARはprodだけの起動でなければ拒む(String profiles) throws IOException {
        try (URLClassLoader release = release("true")) {
            assertThatThrownBy(() -> guard.postProcessEnvironment(environment(profiles), running(release)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("SPRING_PROFILES_ACTIVE=prod").hasMessageContaining("dev");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "prod,prod"})
    void releaseのJARはprodだけなら止めない(String profiles) throws IOException {
        try (URLClassLoader release = release("true")) {
            assertThatCode(() -> guard.postProcessEnvironment(environment(profiles), running(release))).doesNotThrowAnyException();
        }
    }

    /**
     * {@code SPRING_PROFILES_DEFAULT} は、有効な profile が無い時に {@code @Profile} を成立させる。{@code dev} はもちろん、{@code prod} でも
     * 拒む（{@code getActiveProfiles()} が空のため、後の検査は prod と見なさず、{@code PasswordEncoderConfig} が DB に触れた後で止める）。
     */
    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void releaseのJARは既定のprofileだけの起動を拒む(String defaults) throws IOException {
        MockEnvironment environment = new MockEnvironment();
        environment.setDefaultProfiles(defaults);
        try (URLClassLoader release = release("true")) {
            assertThatThrownBy(() -> guard.postProcessEnvironment(environment, running(release)))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "test", "prod", "staging", ""})
    void 印の無い開発と試験のbuildには影響しない(String profiles) throws IOException {
        assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(getClass().getClassLoader()))
                .as("target/classes と試験の classpath には印が無い").isFalse();
        assertThatCode(() -> guard.postProcessEnvironment(environment(profiles), running(getClass().getClassLoader())))
                .doesNotThrowAnyException();
        try (URLClassLoader other = release("false")) {
            assertThatCode(() -> guard.postProcessEnvironment(environment(profiles), running(other))).doesNotThrowAnyException();
        }
    }

    /** MANIFEST の attribute 名は大文字小文字を区別しない。値は true だけ（前後の空白は除く）。 */
    @Test
    void 印はMANIFESTのmain_attributeで判定する() throws IOException {
        try (URLClassLoader release = release("true");
             URLClassLoader spaced = release("TRUE ");
             URLClassLoader other = release("yes")) {
            assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(release)).isTrue();
            assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(spaced)).isTrue();
            assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(other)).isFalse();
        }
        assertThat(ReleaseArtifactProfileGuard.MARKER).isEqualTo("SES-Release-Artifact");
    }

    /** MANIFEST を探せない時は、release の JAR ではないと決め付けない（安全側 = 起動を拒む）。 */
    @Test
    void MANIFESTを探せなければprod以外を拒む() {
        ClassLoader broken = new ClassLoader(null) {
            @Override
            public java.util.Enumeration<URL> getResources(String name) throws IOException {
                throw new IOException("読めない");
            }
        };
        assertThatThrownBy(() -> guard.postProcessEnvironment(environment("dev"), running(broken)))
                .isInstanceOf(IllegalStateException.class);
        assertThatCode(() -> guard.postProcessEnvironment(environment("prod"), running(broken))).doesNotThrowAnyException();
    }

    /** 壊れた MANIFEST を持つ依存 library があっても、印の判定は残りの MANIFEST で続ける。 */
    @Test
    void 壊れたMANIFESTは読み飛ばす() throws IOException {
        Path broken = Files.createTempDirectory(directory, "broken");
        Files.createDirectories(broken.resolve("META-INF"));
        Files.writeString(broken.resolve("META-INF").resolve("MANIFEST.MF"), "no colon in this line\n", StandardCharsets.UTF_8);
        try (URLClassLoader development = new URLClassLoader(new URL[]{broken.toUri().toURL()}, getClass().getClassLoader());
             URLClassLoader release = release("true");
             URLClassLoader both = new URLClassLoader(new URL[]{broken.toUri().toURL()}, release)) {
            assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(development)).isFalse();
            assertThat(ReleaseArtifactProfileGuard.isReleaseArtifact(both)).isTrue();
        }
    }

    @Test
    void 設定の読込みの後でNF05のDBの読取りより前に動く() {
        assertThat(guard.getOrder()).isGreaterThan(ConfigDataEnvironmentPostProcessor.ORDER)
                .isLessThan(IntegrationHubEnablementBootResolver.ORDER);
    }

    /** 実際の起動の順序で止まる（{@code spring.factories} に登録されている）: context を作る前に失敗する。 */
    @Test
    void SpringApplicationの起動でcontextを作る前に止まる() throws IOException {
        Marker.created = false;
        try (URLClassLoader release = release("true")) {
            SpringApplication application = application(release);
            assertThatThrownBy(() -> application.run("--spring.profiles.active=dev"))
                    .hasMessageContaining("SPRING_PROFILES_ACTIVE=prod");
            assertThat(Marker.created).as("設定 class は作られない").isFalse();
        }
        // 同じ起動でも印が無ければ止まらない（検査が profile だけで止めていないことの対照）
        try (ConfigurableApplicationContext context =
                     application(getClass().getClassLoader()).run("--spring.profiles.active=dev")) {
            assertThat(context.isActive()).isTrue();
            assertThat(Marker.created).isTrue();
        }
    }

    /** 検査が読むのは起動の class loader だけ。 */
    private static SpringApplication running(ClassLoader classLoader) {
        SpringApplication application = mock(SpringApplication.class);
        when(application.getClassLoader()).thenReturn(classLoader);
        return application;
    }

    private static SpringApplication application(ClassLoader classLoader) {
        SpringApplication application = new SpringApplication(new DefaultResourceLoader(classLoader), Marker.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        application.setRegisterShutdownHook(false);
        return application;
    }

    private static MockEnvironment environment(String profiles) {
        MockEnvironment environment = new MockEnvironment();
        if (!profiles.isEmpty()) {
            environment.setActiveProfiles(profiles.split(","));
        }
        return environment;
    }

    /** 試験の classpath の前に、印の値だけを変えた MANIFEST を持つ directory を足した class loader。 */
    private URLClassLoader release(String value) throws IOException {
        Path root = Files.createTempDirectory(directory, "release");
        Path manifest = root.resolve("META-INF").resolve("MANIFEST.MF");
        Files.createDirectories(manifest.getParent());
        Files.writeString(manifest, "Manifest-Version: 1.0\nses-release-artifact: " + value + "\n", StandardCharsets.UTF_8);
        return new URLClassLoader(new URL[]{root.toUri().toURL()}, getClass().getClassLoader());
    }

    /** 起動の元にする class（annotation を付けない: 他の試験の component scan に拾わせない）。 */
    static class Marker {
        static boolean created;

        Marker() {
            created = true;
        }
    }
}
