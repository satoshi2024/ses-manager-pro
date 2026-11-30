package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** migrator の引数と環境変数（DB 不要）。未知・重複・余分を全て終了 code 2 で拒み、message に値を出さない。 */
class MigratorInputTest {

    private static final Set<String> ACCEPTED = Set.of(MigratorEnvironment.URL, MigratorEnvironment.USER,
            MigratorEnvironment.PASSWORD, MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD);

    @Test
    void 命令と引数を読む() throws Exception {
        MigratorArguments arguments = MigratorArguments.parse(new String[]{"journal", "migrate", "--mode=fresh", "--app-user=a=b"});

        assertThat(arguments.command()).isEqualTo("journal migrate");
        assertThat(arguments.required("mode")).isEqualTo("fresh");
        assertThat(arguments.optional("app-user")).isEqualTo("a=b");
        assertThat(arguments.optional("from-version")).isNull();
        assertThat(MigratorArguments.parse(new String[]{"--help"}).command()).isEqualTo(MigratorApplication.HELP);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "--mode=fresh", "migrate|--mode", "migrate|--mode=", "migrate|-m=fresh", "migrate|--mode|fresh",
            "migrate|--mode=fresh|--mode=fresh", "migrate|--mode=fresh|--mode=upgrade", "migrate|--mode=fresh|extra",
            "MIGRATE", "migrate;", "migrate|--Mode=fresh", "migrate|--help", "--help|migrate", "-h", "migrate|--=x",
            "migrate|/mode=fresh"})
    void 形の違う引数は終了code2で拒む(String line) {
        String[] args = line.isEmpty() ? new String[0] : line.split("\\|");

        MigratorException failure = catchThrowableOfType(() -> MigratorArguments.parse(args), MigratorException.class);

        assertThat(failure).as(line).isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE);
    }

    @Test
    void 命令が受け付けない引数と必須の引数の欠落は終了code2で拒み値を出さない() throws Exception {
        MigratorArguments arguments = MigratorArguments.parse(new String[]{"migrate", "--skip-verify=secret-value"});

        MigratorException unknown = catchThrowableOfType(() -> arguments.allowOnly(Set.of("mode")), MigratorException.class);
        MigratorException missing = catchThrowableOfType(() -> arguments.required("mode"), MigratorException.class);

        assertThat(unknown.exit()).isEqualTo(MigratorExit.USAGE);
        assertThat(unknown.getMessage()).contains("--skip-verify").doesNotContain("secret-value");
        assertThat(missing.exit()).isEqualTo(MigratorExit.USAGE);
        assertThat(missing.getMessage()).contains("--mode");
    }

    @Test
    void 使う環境変数だけなら通る() throws Exception {
        MigratorEnvironment environment = MigratorEnvironment.checked(Map.of(MigratorEnvironment.URL, "u", "PATH", "/bin",
                "AWS_REGION", "ap-northeast-1", "JAVA_HOME", "/opt/java", "SES_MIGRATOR_IMAGE_DIGEST", "x",
                MigratorEnvironment.ADMIN_PASSWORD, " "), ACCEPTED);

        assertThat(environment.required(MigratorEnvironment.URL)).isEqualTo("u");
        assertThat(environment.optional(MigratorEnvironment.ADMIN_PASSWORD)).as("空白だけの値は無いものとして扱う").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "FLYWAY_LOCATIONS", "FLYWAY_BASELINE_ON_MIGRATE", "FLYWAY_PLACEHOLDERS_OTHER", "FLYWAY_CONFIG_FILES",
            "flyway_locations", "flyway.locations", "SPRING_PROFILES_ACTIVE", "SPRING_FLYWAY_ENABLED", "spring.profiles.active",
            "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH", "LOADER_PATH", "LOADER_MAIN", "loader.path",
            "loader_path", "EXPECTED_DB_HOST", "EXPECTED_SCHEMA", "LOGGING_LEVEL_ROOT", "LOGBACK_CONFIGURATIONFILE", "logging.level.root",
            // 知っている名前でも、この命令が使わないものは拒む
            "APP_DB_PASSWORD"})
    void 動きを変え得る環境変数は在るだけで終了code2で拒み値を出さない(String name) {
        MigratorException failure = catchThrowableOfType(
                () -> MigratorEnvironment.checked(Map.of(name, "secret-value"), ACCEPTED), MigratorException.class);

        assertThat(failure).as(name).isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE);
        assertThat(failure.getMessage()).contains(name).doesNotContain("secret-value");
    }

    /** 短い password は、出力から消す処理が証拠の行まで壊す。 */
    @Test
    void 接続のpasswordは12文字以上だけを受け付け値を出さない() throws Exception {
        String shortest = "Abcdef123456";
        assertThat(MigratorEnvironment.checked(Map.of(MigratorEnvironment.PASSWORD, shortest), ACCEPTED)
                .requiredPassword(MigratorEnvironment.PASSWORD)).isEqualTo(shortest);
        for (String value : new String[]{"ses", "Abcdef12345", ""}) {
            MigratorException failure = catchThrowableOfType(() -> MigratorEnvironment.checked(
                    Map.of(MigratorEnvironment.PASSWORD, value), ACCEPTED).requiredPassword(MigratorEnvironment.PASSWORD), MigratorException.class);
            assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE);
            assertThat(failure.getMessage()).contains(MigratorEnvironment.PASSWORD);
            assertThat(value.isEmpty() || !failure.getMessage().contains(value)).isTrue();
        }
    }

    @Test
    void 必須の環境変数の欠落と空と前後の空白を拒む() throws Exception {
        MigratorEnvironment environment = MigratorEnvironment.checked(
                Map.of(MigratorEnvironment.URL, "", MigratorEnvironment.USER, "name\n"), ACCEPTED);

        for (String name : new String[]{MigratorEnvironment.URL, MigratorEnvironment.PASSWORD, MigratorEnvironment.USER}) {
            MigratorException failure = catchThrowableOfType(() -> environment.required(name), MigratorException.class);
            assertThat(failure).as(name).isNotNull();
            assertThat(failure.exit()).isEqualTo(MigratorExit.USAGE);
            assertThat(failure.getMessage()).contains(name);
        }
    }
}
