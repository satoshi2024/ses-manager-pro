package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code infra/ecs/assert-release-jar.ps1}（image を作る前に、release の JAR であることを確かめる）の試験。使える PowerShell（Windows
 * PowerShell 5.1・PowerShell 7）の全てで動かす。どちらも無い環境では、検査の項目が script にあることだけを見る（skip にしない）。
 */
class ReleaseJarAssertionScriptTest {

    private static final Path SCRIPT = Path.of("infra", "ecs", "assert-release-jar.ps1");
    private static final String MANIFEST = "Manifest-Version: 1.0\r\nSES-Release-Artifact: true\r\n"
            + "SES-Product-Version: 1.0.0\r\nSES-Product-Commit: 0123456789ab\r\n\r\n";

    @TempDir
    Path directory;

    @Test
    void 印と期待したcommitを持つJARだけを通す() throws Exception {
        Path release = jar("release.jar", MANIFEST);
        Path inner = jar("inner.jar", "Manifest-Version: 1.0\r\n\r\nName: a/b\r\nSES-Release-Artifact: true\r\n\r\n");
        for (String powerShell : powerShells()) {
            assertThat(run(powerShell, release, "0123456789ab")).as(powerShell).contains("release JAR OK").endsWith("rc=0");
            assertThat(run(powerShell, release, "")).as("%s commit を指定しない", powerShell).endsWith("rc=0");
            assertThat(run(powerShell, release, "fedcba987654")).as("%s 別の commit", powerShell)
                    .contains("another commit").doesNotContain("release JAR OK").endsWith("rc=1");
            assertThat(run(powerShell, jar("plain.jar", "Manifest-Version: 1.0\r\n\r\n"), "")).as("%s 既定の package", powerShell)
                    .contains("not a release JAR").endsWith("rc=1");
            assertThat(run(powerShell, jar("false.jar", MANIFEST.replace("Artifact: true", "Artifact: false")), ""))
                    .as("%s 印が false", powerShell).endsWith("rc=1");
            assertThat(run(powerShell, inner, "")).as("%s 印が main attribute でない", powerShell).endsWith("rc=1");
            assertThat(run(powerShell, jar("none.jar", null), "")).as("%s MANIFEST が無い", powerShell).endsWith("rc=1");
            assertThat(run(powerShell, directory.resolve("missing.jar"), "")).as("%s JAR が無い", powerShell).endsWith("rc=1");
            for (String development : List.of("BOOT-INF/classes/db/migration-dev/V100__seed.sql", "BOOT-INF/classes/application-dev.yml",
                    "BOOT-INF/lib/h2-2.2.224.jar", "META-INF/maven/com.ses/pom.xml")) {
                assertThat(run(powerShell, jar("dev.jar", MANIFEST, development), "")).as("%s %s", powerShell, development)
                        .contains("development assets").endsWith("rc=1");
            }
            assertThat(run(powerShell, jar("http2.jar", MANIFEST, "BOOT-INF/lib/httpcore5-h2-5.2.5.jar"), ""))
                    .as("%s HTTP/2 の library は H2 ではない", powerShell).endsWith("rc=0");
        }
    }

    @Test
    void scriptはASCIIで書き検査の項目を持つ() throws IOException {
        byte[] bytes = Files.readAllBytes(SCRIPT);
        for (byte b : bytes) {
            assertThat(b).as("Windows PowerShell 5.1 は BOM の無い file を ANSI で読む").isNotNegative();
        }
        assertThat(new String(bytes, StandardCharsets.US_ASCII)).contains("SES-Release-Artifact").contains("SES-Product-Commit")
                .contains("db/migration-dev/").contains("application-dev").contains("h2-").contains("META-INF/maven/");
    }

    private Path jar(String name, String manifest, String... entries) throws IOException {
        Path jar = directory.resolve(name);
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            if (manifest != null) {
                zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                zip.write(manifest.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.closeEntry();
            }
        }
        return jar;
    }

    private static List<String> powerShells() {
        List<String> available = new ArrayList<>();
        for (String name : List.of("powershell.exe", "pwsh")) {
            try {
                Process process = new ProcessBuilder(name, "-NoProfile", "-Command", "exit 0").redirectErrorStream(true).start();
                process.getOutputStream().close();
                process.getInputStream().readAllBytes();
                if (process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    available.add(name);
                }
            } catch (IOException absent) {
                // この環境には無い
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return available;
    }

    /** 出力の末尾に終了 code を付けて返す（PowerShell は throw を終了 code 1 にする）。折返しと色を除いて照合する。 */
    private String run(String powerShell, Path jar, String commit) throws Exception {
        List<String> command = new ArrayList<>(List.of(powerShell, "-NoProfile"));
        if (powerShell.equals("powershell.exe")) {
            command.addAll(List.of("-ExecutionPolicy", "Bypass"));
        }
        command.addAll(List.of("-File", SCRIPT.toAbsolutePath().toString(), "-Path", jar.toString()));
        if (!commit.isEmpty()) {
            command.addAll(List.of("-ExpectedCommit", commit));
        }
        Path log = Files.createTempFile(directory, "out", ".txt");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        process.getOutputStream().close();
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("%s が終わる", command).isTrue();
        String output = new String(Files.readAllBytes(log), StandardCharsets.ISO_8859_1)
                .replaceAll("\u001B\\[[0-9;]*m", "").replaceAll("\\s*\\r?\\n\\s*\\|?\\s*", " ");
        return output.strip() + " rc=" + process.exitValue();
    }
}
