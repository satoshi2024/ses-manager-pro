package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.ReleaseArtifactProfileGuard;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 試験から {@link MigratorMain} を別の process で動かす（JAR ではなく class から）。log の固定・出力の差替え・終了 code・停止の信号は
 * process の単位のものなので、試験の JVM の中では動かさない。
 */
final class MigratorProcess {

    static final String PRODUCT_VERSION = "9.9.9-test";
    static final String PRODUCT_COMMIT = "0123456789ab";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 終わった process の結果（stdout と stderr をまとめたもの）。 */
    record Result(int exitCode, String output) {

        /** 最後の1行の証拠の JSON。 */
        JsonNode evidence() {
            List<String> lines = output.lines().toList();
            if (lines.isEmpty() || !lines.get(lines.size() - 1).startsWith(MigratorEvidence.PREFIX)) {
                throw new AssertionError("最後の行が証拠の JSON ではありません:\n" + output);
            }
            try {
                return JSON.readTree(lines.get(lines.size() - 1).substring(MigratorEvidence.PREFIX.length()));
            } catch (IOException malformed) {
                throw new AssertionError("証拠の JSON を読めません:\n" + output);
            }
        }
    }

    /** 検査の行（1項目1行）。 */
    static List<JsonNode> checks(String output) {
        List<JsonNode> checks = new ArrayList<>();
        output.lines().filter(line -> line.startsWith(MigratorEvidence.CHECK_PREFIX)).forEach(line -> {
            try {
                checks.add(JSON.readTree(line.substring(MigratorEvidence.CHECK_PREFIX.length())));
            } catch (IOException malformed) {
                throw new AssertionError("検査の行を読めません: " + line);
            }
        });
        return checks;
    }

    private final Path work;
    private final Map<String, String> environment = new LinkedHashMap<>();
    private final List<String> jvmOptions = new ArrayList<>();
    private final List<Path> extraClassPath = new ArrayList<>();
    private String mainClass = MigratorMain.class.getName();
    private boolean marked = true;
    private long timeoutSeconds = 60;
    private Consumer<Process> started = process -> {
    };

    MigratorProcess(Path work) {
        this.work = work;
    }

    MigratorProcess env(String name, String value) {
        environment.put(name, value);
        return this;
    }

    MigratorProcess env(Map<String, String> values) {
        environment.putAll(values);
        return this;
    }

    MigratorProcess jvm(String option) {
        jvmOptions.add(option);
        return this;
    }

    MigratorProcess mainClass(Class<?> type) {
        mainClass = type.getName();
        return this;
    }

    /** class path の先頭に足す（試験用の location）。 */
    MigratorProcess classPath(Path directory) {
        extraClassPath.add(directory);
        return this;
    }

    /** 納品する JAR の印を付けない。 */
    MigratorProcess unmarked() {
        marked = false;
        return this;
    }

    MigratorProcess timeoutSeconds(long seconds) {
        timeoutSeconds = seconds;
        return this;
    }

    /** 起動した process を知らせる先（試験が失敗した時も、必ず終わらせるため）。 */
    MigratorProcess onStart(Consumer<Process> listener) {
        started = listener;
        return this;
    }

    Result run(String... args) throws IOException, InterruptedException {
        Process process = start(args);
        return await(process, read(process));
    }

    Process start(String... args) throws IOException {
        Files.createDirectories(work);
        List<String> classPath = new ArrayList<>();
        if (marked) {
            classPath.add(markerDirectory().toString());
        }
        extraClassPath.forEach(path -> classPath.add(path.toString()));
        // surefire は class path を manifest だけの JAR に入れて渡すため、実際の一覧は別の property にある
        classPath.add(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        Path argumentFile = work.resolve("java-arguments-" + System.nanoTime() + ".txt");
        List<String> lines = new ArrayList<>();
        lines.add("-Duser.timezone=Asia/Tokyo");
        lines.add("-Dfile.encoding=UTF-8");
        lines.addAll(jvmOptions.stream().map(MigratorProcess::quote).toList());
        lines.add("-cp");
        lines.add(quote(String.join(File.pathSeparator, classPath)));
        Files.write(argumentFile, lines, StandardCharsets.UTF_8);

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("@" + argumentFile);
        command.add(mainClass);
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).directory(work.toFile());
        Map<String, String> inherited = new LinkedHashMap<>(builder.environment());
        builder.environment().clear();
        for (String name : List.of("PATH", "Path", "SystemRoot", "TEMP", "TMP", "HOME", "USERPROFILE", "LANG")) {
            if (inherited.containsKey(name)) {
                builder.environment().put(name, inherited.get(name));
            }
        }
        builder.environment().putAll(environment);
        Process process = builder.start();
        started.accept(process);
        return process;
    }

    CompletableFuture<String> read(Process process) {
        return CompletableFuture.supplyAsync(() -> {
            try (InputStream in = process.getInputStream()) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException failure) {
                return "（出力を読めない: " + failure.getClass().getSimpleName() + "）";
            }
        });
    }

    Result await(Process process, CompletableFuture<String> output) throws InterruptedException {
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(30, TimeUnit.SECONDS);
            throw new AssertionError("migrator が " + timeoutSeconds + " 秒で終わりません:\n" + output.join());
        }
        return new Result(process.exitValue(), output.join());
    }

    private Path markerDirectory() throws IOException {
        Path metaInf = work.resolve("release-marker").resolve("META-INF");
        Files.createDirectories(metaInf);
        Files.writeString(metaInf.resolve("MANIFEST.MF"), "Manifest-Version: 1.0\n" + ReleaseArtifactProfileGuard.MARKER
                + ": true\nSES-Product-Version: " + PRODUCT_VERSION + "\nSES-Product-Commit: " + PRODUCT_COMMIT + "\n\n");
        return metaInf.getParent();
    }

    /** java の引数 file の中の書き方（「\」は escape なので2つ書く）。 */
    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
