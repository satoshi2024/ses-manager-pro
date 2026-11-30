package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 実際の process の {@code migrate} の終了 code（DB 不要の経路）。どの経路の出力にも、hash・平文・接続の password が、値・base64・
 * URL・16進のどの形でも出ない。
 */
class MigrateCommandTest {

    @TempDir
    Path work;

    private final String dbPassword = MigratorApplicationTest.secret();
    private final String plain = MigratorApplicationTest.secret();
    private final String hash = new BCryptPasswordEncoder().encode(plain);
    private int sequence;

    @Test
    void 引数と環境変数の誤りは2で終わる() throws Exception {
        assertExit(2, environment(), "migrate");
        assertExit(2, environment(), "migrate", "--mode=auto");
        assertExit(2, environment(), "migrate", "--mode=fresh", "--from-version=203");
        assertExit(2, environment(), "migrate", "--mode=upgrade");
        assertExit(2, environment(), "migrate", "--mode=upgrade", "--from-version=V203");
        assertExit(2, environment(), "migrate", "--mode=fresh", "--skip-verify=true");
        assertExit(2, with(environment(), "FLYWAY_BASELINE_ON_MIGRATE", "true"), "migrate", "--mode=fresh");
        assertExit(2, with(environment(), "JDK_JAVA_OPTIONS", "-Dx=y"), "migrate", "--mode=fresh");
        assertExit(2, with(environment(), "SPRING_PROFILES_ACTIVE", "prod"), "migrate", "--mode=fresh");
        assertExit(2, environment(), "migrate", "--mode=fresh", "--expect-host=db.example");
        assertExit(2, environment(), "migrate", "--mode=fresh", "--expect-schema=ses_manager_db");
        assertExit(2, with(environment(), "EXPECTED_DB_HOST", "db.example"), "migrate", "--mode=fresh");
        assertExit(2, with(environment(), MigratorEnvironment.PASSWORD, "short"), "migrate", "--mode=fresh");
        assertExit(2, with(environment(), MigratorEnvironment.URL, "jdbc:mysql://127.0.0.1:1/ses_manager_db"), "migrate", "--mode=fresh");
    }

    @Test
    void app用の利用者はpasswordと組で渡し変更に使う利用者と分ける() throws Exception {
        assertExit(2, environment(), "migrate", "--mode=fresh", "--app-user=ses_app");
        assertExit(2, with(environment(), MigratorEnvironment.APP_PASSWORD, dbPassword), "migrate", "--mode=fresh");
        assertExit(2, with(environment(), MigratorEnvironment.APP_PASSWORD, dbPassword), "verify", "--mode=fresh", "--app-user=ses_migrator");
        assertExit(2, with(environment(), MigratorEnvironment.APP_PASSWORD, dbPassword), "verify", "--mode=fresh", "--app-user=a b");
        assertExit(2, environment(), "verify", "--mode=upgrade", "--from-version=203");
        assertExit(2, environment(), "verify");
    }

    @Test
    void 印の無いclassからは実行しない() throws Exception {
        MigratorProcess.Result result = process(environment()).unmarked().run("migrate", "--mode=fresh",
                "--expect-host=db.example", "--expect-schema=ses_manager_db");

        assertThat(result.exitCode()).as(result.output()).isEqualTo(2);
        assertThat(result.evidence().path("message").asText()).contains("納品された製品の JAR ではありません");
        assertClean(result);
    }

    @Test
    void 接続先の取違えは接続の前に3で終わる() throws Exception {
        assertExit(3, environment(), "migrate", "--mode=fresh", "--expect-host=other.example", "--expect-schema=ses_manager_db");
        assertExit(3, environment(), "migrate", "--mode=fresh", "--expect-host=db.example:3307", "--expect-schema=ses_manager_db");
        assertExit(3, environment(), "migrate", "--mode=fresh", "--expect-host=db.example", "--expect-schema=other_db");
    }

    @Test
    void 初期管理者のpasswordの誤りは接続の前に4で終わる() throws Exception {
        assertExit(4, with(environment(), MigratorEnvironment.ADMIN_PASSWORD, plain), "migrate", "--mode=fresh");
        assertExit(4, without(environment(), MigratorEnvironment.ADMIN_HASH), "migrate", "--mode=fresh");
        assertExit(4, with(environment(), MigratorEnvironment.ADMIN_HASH, plain), "migrate", "--mode=fresh");
        assertExit(4, with(without(environment(), MigratorEnvironment.ADMIN_HASH), MigratorEnvironment.ADMIN_PASSWORD, "admin123"),
                "migrate", "--mode=fresh");
        assertExit(4, with(environment(), MigratorEnvironment.ADMIN_PASSWORD, plain), "migrate", "--mode=upgrade", "--from-version=203");
    }

    @Test
    void 接続できない時は8で終わり何も変えていないことを出す() throws Exception {
        int closed;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }
        Map<String, String> environment = with(environment(), MigratorEnvironment.URL,
                "jdbc:mysql://127.0.0.1:" + closed + "/ses_manager_db?sslMode=VERIFY_IDENTITY&connectTimeout=3000");
        String[] expect = {"--expect-host=127.0.0.1:" + closed, "--expect-schema=ses_manager_db"};
        MigratorProcess.Result result = assertExit(8, environment, "migrate", "--mode=fresh", expect[0], expect[1]);

        assertThat(result.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
        assertThat(result.evidence().path("message").asText()).contains("DB へ接続できません").doesNotContain("jdbc:");
        // 平文を渡した場合と、更新で何も渡さない場合も同じ
        assertExit(8, with(without(environment, MigratorEnvironment.ADMIN_HASH), MigratorEnvironment.ADMIN_PASSWORD, plain),
                "migrate", "--mode=fresh", expect[0], expect[1]);
        assertExit(8, without(environment, MigratorEnvironment.ADMIN_HASH), "migrate", "--mode=upgrade", "--from-version=203", expect[0], expect[1]);
        // 事後の確認も同じ（初期管理者の password は在っても無くてもよい）
        assertExit(8, environment, "verify", "--mode=fresh", expect[0], expect[1]);
        assertExit(8, without(environment, MigratorEnvironment.ADMIN_HASH), "verify", "--mode=upgrade", expect[0], expect[1]);
    }

    private Map<String, String> environment() {
        Map<String, String> environment = new LinkedHashMap<>();
        environment.put(MigratorEnvironment.URL, "jdbc:mysql://db.example/ses_manager_db?sslMode=VERIFY_IDENTITY");
        environment.put(MigratorEnvironment.USER, "ses_migrator");
        environment.put(MigratorEnvironment.PASSWORD, dbPassword);
        environment.put(MigratorEnvironment.ADMIN_HASH, hash);
        return environment;
    }

    private static Map<String, String> with(Map<String, String> environment, String name, String value) {
        Map<String, String> copy = new LinkedHashMap<>(environment);
        copy.put(name, value);
        return copy;
    }

    private static Map<String, String> without(Map<String, String> environment, String name) {
        Map<String, String> copy = new LinkedHashMap<>(environment);
        copy.remove(name);
        return copy;
    }

    private MigratorProcess process(Map<String, String> environment) {
        return new MigratorProcess(work.resolve("run-" + sequence++)).env(environment);
    }

    private MigratorProcess.Result assertExit(int expected, Map<String, String> environment, String... args)
            throws IOException, InterruptedException {
        // 接続するつもりの DB の引数は、試験が書いていなければ足す
        String[] full = Arrays.stream(args).anyMatch(argument -> argument.startsWith("--expect-")) ? args
                : Stream.concat(Arrays.stream(args), Stream.of("--expect-host=db.example", "--expect-schema=ses_manager_db")).toArray(String[]::new);
        MigratorProcess.Result result = process(environment).run(full);
        assertThat(result.exitCode()).as(String.join(" ", args) + "\n" + result.output()).isEqualTo(expected);
        assertThat(result.evidence().path("exitCode").asInt()).isEqualTo(expected);
        assertClean(result);
        return result;
    }

    private void assertClean(MigratorProcess.Result result) {
        MigratorApplicationTest.assertNoSecret(result.output(), dbPassword, plain, hash);
        assertThat(result.output()).doesNotContain(" DEBUG ", " TRACE ", "\tat ", "runbook", ".kiro");
    }
}
