package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.ReleaseArtifactProfileGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** migrator の枠（終了 code・証拠の1行・秘密の除去・停止の信号）。DB 不要。 */
class MigratorApplicationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    @TempDir
    Path work;

    // ---- 終了 code と証拠

    @Test
    void 終了codeは決めた8つで変わらない() {
        assertThat(MigratorExit.values()).extracting(MigratorExit::code).containsExactly(0, 2, 3, 4, 5, 6, 7, 8);
        assertThat(MigratorExit.values()).allSatisfy(exit -> assertThat(exit.label()).isNotBlank());
    }

    @Test
    void 成功は0で最後の1行に証拠のJSONを出す() throws Exception {
        String digest = "sha256:" + "a".repeat(64);
        Run run = run(true, Map.of(MigratorEnvironment.IMAGE_DIGEST, digest), command(context -> {
            context.evidence().mode("fresh");
            context.evidence().server("version", "8.4.13");
            context.evidence().schema("latestVersion", "203");
            context.evidence().check("DB の設定", "版が 8.4 系列", true, "8.4.13");
            context.evidence().observe("DB の設定", "時刻の設定", "Asia/Tokyo");
            return "終わりました";
        }), "probe", "--mode=fresh");

        assertThat(run.exit).isEqualTo(MigratorExit.SUCCESS);
        JsonNode evidence = run.evidence();
        assertThat(evidence.path("format").asText()).isEqualTo("ses-migrator-result/1");
        assertThat(evidence.path("command").asText()).isEqualTo("probe");
        assertThat(evidence.path("mode").asText()).isEqualTo("fresh");
        assertThat(evidence.path("exitCode").asInt()).isZero();
        assertThat(evidence.path("result").asText()).isEqualTo("SUCCESS");
        assertThat(evidence.path("product").path("version").asText()).isEqualTo("9.9.9-test");
        assertThat(evidence.path("product").path("commit").asText()).isEqualTo("0123456789ab");
        assertThat(evidence.path("product").path("releaseArtifact").asBoolean()).isTrue();
        assertThat(evidence.path("image").path("digest").asText()).isEqualTo(digest);
        assertThat(evidence.path("image").path("verified").asBoolean(true)).as("環境変数の写しは検証できない値と明記する").isFalse();
        assertThat(evidence.path("image").path("note").asText()).contains("確かめられない");
        assertThat(evidence.path("startedAt").asText()).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d.*\\+09:00");
        assertThat(evidence.path("finishedAt").asText()).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d.*\\+09:00");
        assertThat(evidence.path("server").path("version").asText()).isEqualTo("8.4.13");
        assertThat(evidence.path("schema").path("latestVersion").asText()).isEqualTo("203");
        assertThat(evidence.path("checks")).hasSize(2);
        assertThat(evidence.path("checks").get(0).path("ok").asBoolean()).isTrue();
        assertThat(evidence.path("checks").get(1).path("ok").isNull()).as("記録だけの項目は合否を持たない").isTrue();
        assertThat(evidence.has("recovery")).isFalse();
    }

    @Test
    void 失敗は決めたcodeで終わり証拠に次の行動を出す() throws Exception {
        for (MigratorExit exit : MigratorExit.values()) {
            if (exit == MigratorExit.SUCCESS) {
                continue;
            }
            Run run = run(true, Map.of(), command(context -> {
                throw new MigratorException(exit, "試験の失敗");
            }), "probe");

            assertThat(run.exit).isEqualTo(exit);
            assertThat(run.evidence().path("exitCode").asInt()).isEqualTo(exit.code());
            assertThat(run.evidence().path("result").asText()).isEqualTo("FAILED");
            assertThat(run.evidence().path("message").asText()).isEqualTo("試験の失敗");
            assertThat(run.evidence().path("recovery").path("changedByThisRun").asBoolean(true)).isFalse();
            assertThat(run.evidence().path("recovery").path("next").asText()).contains("変えていません");
        }
    }

    @Test
    void 変更を始めた後の想定外の失敗では変えていないと書かず再実行もさせない() throws Exception {
        for (String mode : List.of("fresh", "upgrade")) {
            Run run = run(true, Map.of(), command(context -> {
                context.evidence().mode(mode);
                context.shutdown().beginChanges();
                throw new OutOfMemoryError("試験の失敗");
            }), "probe");

            assertThat(run.exit).isEqualTo(MigratorExit.MIGRATION_FAILED);
            JsonNode recovery = run.evidence().path("recovery");
            assertThat(recovery.path("changedByThisRun").isNull()).as("確かめられない").isTrue();
            assertThat(recovery.path("recreateSchema").asBoolean()).isEqualTo(mode.equals("fresh"));
            assertThat(recovery.path("rerunAsIs").asBoolean(true)).isFalse();
            assertThat(recovery.path("next").asText()).contains("snapshot から DB を戻し").doesNotContain("変えていません");
        }
    }

    /** 失敗の後の判断。どこまで変わったか分からない時は、変わったものとして扱う。 */
    @Test
    void 失敗の後の判断は変わったかどうかとschemaの状態で決まる() {
        MigrationRun.History none = new MigrationRun.History(true, false, 0, 0, 0, null);
        MigrationRun.History emptyTable = new MigrationRun.History(true, true, 0, 0, 0, null);
        MigrationRun.History partly = new MigrationRun.History(true, true, 10, 0, 1, "10");
        MigrationRun.History current = new MigrationRun.History(true, true, 202, 3, 0, "203");
        MigrationRun.History failed = new MigrationRun.History(true, true, 202, 3, 1, "203");
        MigrationRun.History next = new MigrationRun.History(true, true, 203, 3, 1, "204");
        MigrationRun.History unknown = MigrationRun.History.UNKNOWN;

        assertRecovery(MigrationMode.FRESH, none, none, false, false, true);
        assertRecovery(MigrationMode.FRESH, none, emptyTable, false, true, false);
        assertRecovery(MigrationMode.FRESH, none, partly, true, true, false);
        assertRecovery(MigrationMode.FRESH, none, unknown, null, true, false);
        assertRecovery(MigrationMode.UPGRADE, current, current, false, false, true);
        assertRecovery(MigrationMode.UPGRADE, current, failed, true, false, false);
        assertRecovery(MigrationMode.UPGRADE, current, next, true, false, false);
        assertRecovery(MigrationMode.UPGRADE, current, unknown, null, false, false);
        // lock で止まった時は、記録が増えていても（同時に動いた別の作業の変更）作り直しを勧めない
        for (MigrationRun.History after : List.of(none, emptyTable, partly, unknown)) {
            MigrationRun.Recovery locked = MigrationRun.Recovery.decide(MigrationMode.FRESH, none, after, true);
            assertThat(locked.locked()).isTrue();
            assertThat(locked.changed()).isFalse();
            assertThat(locked.recreateSchema()).isFalse();
            assertThat(locked.next()).contains("schema を削除しないでください");
        }
    }

    private static void assertRecovery(MigrationMode mode, MigrationRun.History before, MigrationRun.History after,
                                       Boolean changed, boolean recreate, boolean rerun) {
        MigrationRun.Recovery recovery = MigrationRun.Recovery.decide(mode, before, after, false);
        assertThat(recovery.changed()).isEqualTo(changed);
        assertThat(recovery.recreateSchema()).isEqualTo(recreate);
        assertThat(recovery.rerunAsIs()).isEqualTo(rerun);
        assertThat(recovery.locked()).isFalse();
        assertThat(recovery.next()).contains(recreate ? "schema を削除し" : rerun ? "1件も適用していません" : "snapshot から DB を戻し");
    }

    @Test
    void 印の無いJARと知らない命令と環境変数の誤りとdigestの誤りは命令を実行せずに2で終わる() throws Exception {
        MigratorCommand never = command(context -> {
            throw new AssertionError("実行してはいけない");
        });

        Run unmarked = run(false, Map.of(), never, "probe");
        assertThat(unmarked.exit).isEqualTo(MigratorExit.USAGE);
        assertThat(unmarked.evidence().path("message").asText()).contains("納品された製品の JAR ではありません");
        assertThat(unmarked.evidence().path("product").path("releaseArtifact").asBoolean(true)).isFalse();
        assertThat(run(true, Map.of(), never, "unknown").exit).isEqualTo(MigratorExit.USAGE);
        assertThat(run(true, Map.of(), never).exit).isEqualTo(MigratorExit.USAGE);
        assertThat(run(true, Map.of(), never, "probe", "--other=1").exit).isEqualTo(MigratorExit.USAGE);
        assertThat(run(true, Map.of("LOADER_PATH", "/tmp/x"), never, "probe").exit).isEqualTo(MigratorExit.USAGE);
        Run digest = run(true, Map.of(MigratorEnvironment.IMAGE_DIGEST, "latest"), never, "probe");
        assertThat(digest.exit).isEqualTo(MigratorExit.USAGE);
        assertThat(digest.output).doesNotContain("latest\"");
    }

    @Test
    void 壊れたMANIFESTは印が無いものとして拒む() throws Exception {
        Path broken = work.resolve("broken/META-INF");
        Files.createDirectories(broken);
        Files.writeString(broken.resolve("MANIFEST.MF"), "壊れた MANIFEST\n" + ReleaseArtifactProfileGuard.MARKER + "=true");
        Path off = work.resolve("off/META-INF");
        Files.createDirectories(off);
        Files.writeString(off.resolve("MANIFEST.MF"),
                "Manifest-Version: 1.0\n" + ReleaseArtifactProfileGuard.MARKER + ": false\n\n");

        for (Path metaInf : List.of(broken, off)) {
            try (URLClassLoader loader = new URLClassLoader(new URL[]{metaInf.getParent().toUri().toURL()},
                    MigratorApplicationTest.class.getClassLoader())) {
                assertThat(MigratorBuild.detect(loader).release()).as(metaInf.toString()).isFalse();
            }
        }
    }

    @Test
    void helpは0で命令と終了codeの表を出し内部の文書や番号を出さない() throws Exception {
        for (String word : List.of("help", "--help")) {
            Run run = run(false, Map.of(), command(context -> "x"), word);

            assertThat(run.exit).isEqualTo(MigratorExit.SUCCESS);
            assertThat(run.output).contains("probe --mode=<値>");
            for (MigratorExit exit : MigratorExit.values()) {
                assertThat(run.output).contains("  " + exit.code() + "  " + exit.label());
            }
            assertThat(run.output).doesNotContain(".kiro", "runbook", "mvn", "§");
            assertThat(run.evidence().path("command").asText()).isEqualTo("help");
        }
    }

    @Test
    void 終了はmainの1か所だけで行う() throws IOException {
        List<String> exits = new ArrayList<>();
        Pattern exit = Pattern.compile("System\\.exit\\(|Runtime\\.getRuntime\\(\\)\\.exit\\(");
        try (var files = Files.walk(Path.of("src/main/java/com/ses/migrator"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                exit.matcher(Files.readString(file)).results()
                        .forEach(match -> exits.add(file.getFileName().toString()));
            }
        }
        assertThat(exits).containsExactly("MigratorMain.java");
    }

    @Test
    void mainの最初の文はlogの固定である() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/ses/migrator/MigratorMain.java"));

        assertThat(source.substring(source.indexOf("public static void main")).lines().skip(1)
                .map(String::strip).filter(line -> !line.startsWith("//")).findFirst())
                .contains("MigratorLogging.pin();");
    }

    // ---- 秘密の除去

    @Test
    void 想定外の例外のmessageにある秘密をどの形でも出さない() throws Exception {
        String password = secret();
        String plain = secret() + "\"'\\ +";
        String hash = new BCryptPasswordEncoder().encode(plain);
        Map<String, String> environment = Map.of(MigratorEnvironment.PASSWORD, password,
                MigratorEnvironment.ADMIN_PASSWORD, plain);

        Run run = run(true, environment, command(context -> {
            throw new IllegalStateException("password=" + password + " plain=" + plain,
                    new SQLException("UPDATE sys_user SET password = '" + hash + "'", "42000", 1064));
        }), "probe");

        assertThat(run.exit).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(run.evidence().path("message").asText()).contains("IllegalStateException").contains("SQLSTATE 42000、code 1064")
                .doesNotContain("UPDATE");
        assertNoSecret(run.output, password, plain, hash);
    }

    @Test
    void 登録した値とBCryptの形は符号化した形と分けた書込みでも消す() throws IOException {
        String secret = secret() + "/+\"";
        SecretRedactor redactor = new SecretRedactor();
        redactor.register(secret);
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (RedactingOutputStream out = new RedactingOutputStream(raw, redactor)) {
            for (String form : forms(secret)) {
                byte[] bytes = ("前 " + form + " 後\n").getBytes(StandardCharsets.UTF_8);
                // 途中で flush しても、行が揃うまで書かない
                out.write(bytes, 0, bytes.length / 2);
                out.flush();
                out.write(bytes, bytes.length / 2, bytes.length - bytes.length / 2);
            }
            out.write("hash $2a$10$abcdefghijklmnopqrstuv 途中で切れた形\n".getBytes(StandardCharsets.UTF_8));
            out.write(("改行の無い終わり " + secret).getBytes(StandardCharsets.UTF_8));
            out.finish();
        }
        String text = raw.toString(StandardCharsets.UTF_8);
        assertNoSecret(text, secret);
        assertThat(text).doesNotContain("$2a$").contains("前 *** 後").contains("途中で切れた形").contains("改行の無い終わり ***");
    }

    @Test
    void 名前から秘密と分かる他の環境変数も消し短い値と普通の値は残す() {
        String token = secret();
        SecretRedactor redactor = SecretRedactor.of(Map.of("SOME_API_TOKEN", token, "AWS_REGION", "ap-northeast-1",
                "X_PASSWORD_ENABLED", "true"));

        assertThat(redactor.redact("a " + token + " b ap-northeast-1 true")).isEqualTo("a *** b ap-northeast-1 true");
        SecretRedactor exact = SecretRedactor.of(Map.of(MigratorEnvironment.PASSWORD, "ab1"));
        assertThat(exact.redact("xab1x")).as("接続の password は短くても消す").isEqualTo("x***x");
    }

    // ---- 停止の信号

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void 変更の途中の停止の信号は処理の終わりを待ちその終了codeで終わる() throws Exception {
        MigratorShutdown shutdown = new MigratorShutdown();
        shutdown.beginChanges();

        CompletableFuture<Integer> signal = CompletableFuture.supplyAsync(shutdown::awaitFinish);
        Thread.sleep(200);
        assertThat(signal).as("変更の途中では終わらない").isNotDone();
        shutdown.finish(MigratorExit.SUCCESS.code());

        assertThat(signal.get(10, TimeUnit.SECONDS)).isZero();
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void 変更の前の停止の信号は変更を始めさせない() throws Exception {
        MigratorShutdown shutdown = new MigratorShutdown();
        CompletableFuture<Integer> signal = CompletableFuture.supplyAsync(shutdown::awaitFinish);
        MigratorException refused = null;
        for (int attempt = 0; attempt < 100 && refused == null; attempt++) {
            Thread.sleep(20);
            refused = catchThrowableOfType(shutdown::beginChanges, MigratorException.class);
        }

        assertThat(refused).isNotNull();
        assertThat(refused.exit()).isEqualTo(MigratorExit.MIGRATION_FAILED);
        assertThat(refused.getMessage()).contains("何も変えていません");
        shutdown.finish(refused.exit().code());
        assertThat(signal.get(10, TimeUnit.SECONDS)).isEqualTo(6);
    }

    // ---- process（log の固定）

    @Test
    void 実際のprocessは渡された設定によらずINFOだけをstdoutへ1つの出力で出す() throws Exception {
        Path debugConfig = work.resolve("debug.xml");
        Files.writeString(debugConfig, "<configuration><appender name=\"E\" class=\"ch.qos.logback.core.ConsoleAppender\">"
                + "<target>System.err</target><encoder><pattern>CUSTOM %msg%n</pattern></encoder></appender>"
                + "<root level=\"TRACE\"><appender-ref ref=\"E\"/></root></configuration>");
        String secret = secret();
        MigratorProcess.Result result = new MigratorProcess(work.resolve("probe")).mainClass(MigratorLogProbe.class)
                .env(MigratorEnvironment.PASSWORD, secret)
                .jvm("-Dlogback.configurationFile=" + debugConfig.toUri())
                .jvm("-Dlogging.level.root=TRACE").jvm("-Dlogging.level.org.flywaydb=TRACE")
                .jvm("-Dorg.slf4j.simpleLogger.defaultLogLevel=trace")
                .env("LOGGING_LEVEL_ROOT", "TRACE").env("LOGGING_LEVEL_ORG_FLYWAYDB", "TRACE").run();

        assertThat(result.exitCode()).as(result.output()).isZero();
        assertThat(result.output()).contains("INFO  probe-info").contains("probe-flyway-info").contains("probe-error")
                .doesNotContain("probe-debug", "probe-trace", "CUSTOM", "probe-stack-message", "\tat ")
                .contains("probe-log-secret *** end", "probe-out-secret *** end", "probe-err-secret *** end");
        assertNoSecret(result.output(), secret);
    }

    @Test
    void 実際のprocessの終了codeと最後の行() throws Exception {
        MigratorProcess.Result help = new MigratorProcess(work.resolve("help")).run("help");
        assertThat(help.exitCode()).as(help.output()).isZero();
        assertThat(help.evidence().path("product").path("version").asText()).isEqualTo(MigratorProcess.PRODUCT_VERSION);

        String secret = secret();
        MigratorProcess.Result unknown = new MigratorProcess(work.resolve("unknown")).env(MigratorEnvironment.PASSWORD, secret)
                .run("no-such-command", "--x=" + secret);
        assertThat(unknown.exitCode()).as(unknown.output()).isEqualTo(2);
        assertThat(unknown.evidence().path("exitCode").asInt()).isEqualTo(2);
        assertNoSecret(unknown.output(), secret);
    }

    // ---- 部品

    interface Body {
        String execute(MigratorContext context) throws MigratorException;
    }

    private static MigratorCommand command(Body body) {
        return new MigratorCommand() {
            @Override
            public String name() {
                return "probe";
            }

            @Override
            public Set<String> options() {
                return Set.of("mode");
            }

            @Override
            public Set<String> environment() {
                return Set.of(MigratorEnvironment.PASSWORD, MigratorEnvironment.ADMIN_PASSWORD);
            }

            @Override
            public String usage() {
                return "probe --mode=<値>";
            }

            @Override
            public String execute(MigratorContext context) throws MigratorException {
                return body.execute(context);
            }
        };
    }

    private record Run(MigratorExit exit, String output) {
        JsonNode evidence() {
            return new MigratorProcess.Result(exit.code(), output).evidence();
        }
    }

    private Run run(boolean marked, Map<String, String> environment, MigratorCommand command, String... args) throws Exception {
        Path metaInf = work.resolve("marker/META-INF");
        Files.createDirectories(metaInf);
        Files.writeString(metaInf.resolve("MANIFEST.MF"), "Manifest-Version: 1.0\n" + ReleaseArtifactProfileGuard.MARKER
                + ": true\nSES-Product-Version: 9.9.9-test\nSES-Product-Commit: 0123456789ab\n\n");
        URL[] urls = marked ? new URL[]{metaInf.getParent().toUri().toURL()} : new URL[0];
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        SecretRedactor redactor = SecretRedactor.of(environment);
        try (URLClassLoader loader = new URLClassLoader(urls, MigratorApplicationTest.class.getClassLoader())) {
            MigratorExit exit = new MigratorApplication(List.of(command), new MigratorConsole(raw, redactor), redactor,
                    new MigratorShutdown(), loader, Clock.systemUTC()).run(args, environment);
            return new Run(exit, raw.toString(StandardCharsets.UTF_8));
        }
    }

    static String secret() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return "Zq9" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static List<String> forms(String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        return List.of(secret, Base64.getEncoder().encodeToString(bytes), Base64.getUrlEncoder().encodeToString(bytes),
                Base64.getEncoder().withoutPadding().encodeToString(bytes), URLEncoder.encode(secret, StandardCharsets.UTF_8),
                HexFormat.of().formatHex(bytes), HexFormat.of().withUpperCase().formatHex(bytes));
    }

    static void assertNoSecret(String output, String... secrets) {
        for (String secret : secrets) {
            for (String form : forms(secret)) {
                assertThat(output.contains(form)).as("出力に秘密の値（またはその符号化の形）がある").isFalse();
            }
        }
    }

    @Test
    void 使い方の一覧は実際のJSONとして読める() throws Exception {
        assertThat(JSON.readTree(new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(false, null, null, null), null)
                .line(MigratorExit.USAGE, "改行\nと\"引用符\"").substring(MigratorEvidence.PREFIX.length()))
                .path("message").asText()).isEqualTo("改行\nと\"引用符\"");
    }
}
