package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * 企業へ渡す納品物を作る道具・企業が使う道具の自己試験を動かす（ENT-AWS-P8）。docker・network・AWS・本物の署名の鍵は使わない
 * （鍵は {@code verify-delivery-test.sh} が試験の中で作る使い捨てで、file に残さない）。
 * <ul>
 *   <li>{@code delivery-test.sh}: SBOM・一式の組立て・zip・検査（Python の標準 library）</li>
 *   <li>{@code push-image-test.sh}: image を ECR へ写す script（偽の aws）</li>
 *   <li>{@code release-job-test.sh}: release の job の入口（版・commit・CI の check。偽の gh）</li>
 *   <li>{@code verify-delivery-test.sh}: 署名と、企業の確認の script（bash 版）</li>
 *   <li>{@code verify-delivery.ps1}: 企業の確認の script（PowerShell 版）を、使える PowerShell（Windows PowerShell 5.1・PowerShell 7）の全てで</li>
 * </ul>
 * bash（Windows では Git Bash）・Python 3.8 以上・OpenSSL 3・PowerShell が無い環境では、試験をせずに成功にせず、理由を出して失敗する。
 * Windows の {@code bash} は WSL を指すことがあるため使わず、Git for Windows の bash を探す（環境変数 {@code SES_TEST_BASH} で指定できる）。
 */
class DeliveryToolScriptTest {

    private static final Path RELEASE = Path.of("scripts", "release");
    private static final Path VERIFY_PS1 = RELEASE.resolve("delivery").resolve("verify-delivery.ps1");
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

    @TempDir
    Path directory;

    private int copies;

    @Test
    void 納品物の道具の自己試験が通る() throws Exception {
        assertSelfTest("delivery-test.sh", "delivery self-test: ");
    }

    @Test
    void imageをECRへ写すscriptの自己試験が通る() throws Exception {
        assertSelfTest("push-image-test.sh", "push-image self-test: ");
    }

    @Test
    void releaseのjobの入口の自己試験が通る() throws Exception {
        assertSelfTest("release-job-test.sh", "release job self-test: ");
    }

    @Test
    void 署名と確認のscriptの自己試験が通りPowerShell版も同じ一式を同じに判定する() throws Exception {
        Path kept = directory.resolve("kept");
        assertSelfTest("verify-delivery-test.sh", "verify-delivery self-test: ", kept.toAbsolutePath().toString());
        Path signed = kept.resolve("package");
        Path key = kept.resolve("public.txt");
        Path other = kept.resolve("other-public.txt");
        List<String> fingerprints = Files.readAllLines(kept.resolve("fingerprints.txt"), StandardCharsets.US_ASCII);
        String fingerprint = fingerprints.get(0);
        String otherFingerprint = fingerprints.get(1);
        assertThat(fingerprint).matches("[0-9a-f]{64}");

        List<String> powerShells = powerShells();
        assertThat(powerShells).as("PowerShell（Windows PowerShell 5.1 か PowerShell 7 の pwsh）が無い。企業の確認の道具を試さずに成功にしない")
                .isNotEmpty();
        for (String powerShell : powerShells) {
            assertThat(verify(powerShell, copy(signed, "ok"), "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as(powerShell).contains("OK signature").contains("Done. This package is unchanged").endsWith("rc=0");
            assertThat(verify(powerShell, copy(signed, "upper"), "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint.toUpperCase(Locale.ROOT)))
                    .as("%s 指紋の大文字", powerShell).endsWith("rc=0");
            assertThat(verify(powerShell, copy(signed, "wrong-fp"), "-PublicKey", key.toString(), "-PublicKeySha256", otherFingerprint))
                    .as("%s 指紋が鍵と違う", powerShell).contains("fingerprint of the public key differs").endsWith("rc=2");
            assertThat(verify(powerShell, copy(signed, "other-key"), "-PublicKey", other.toString(), "-PublicKeySha256", otherFingerprint))
                    .as("%s 別の鍵", powerShell).contains("signature is not valid").contains("Do not use this package").endsWith("rc=1");
            assertThat(verify(powerShell, copy(signed, "no-key")))
                    .as("%s 公開鍵の指定なし", powerShell).contains("Give both -PublicKey and -PublicKeySha256").endsWith("rc=2");
            assertThat(verify(powerShell, copy(signed, "short-fp"), "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint.substring(1)))
                    .as("%s 指紋の形", powerShell).contains("64 hexadecimal digits").endsWith("rc=2");
            assertThat(verify(powerShell, copy(signed, "signed-trial"), "-AllowUnsignedTrial"))
                    .as("%s 署名のある一式を試しとして確かめない", powerShell).contains("This package is signed").endsWith("rc=2");

            Path tampered = copy(signed, "tampered");
            Files.write(tampered.resolve("images").resolve("app.oci.tar"), new byte[] {'x'}, java.nio.file.StandardOpenOption.APPEND);
            assertThat(verify(powerShell, tampered, "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as("%s 変わった file", powerShell).contains("A file differs from the list: images/app.oci.tar").endsWith("rc=1");
            Path extra = copy(signed, "extra");
            Files.writeString(extra.resolve("sbom").resolve("added.json"), "{}\n");
            assertThat(verify(powerShell, extra, "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as("%s 一覧に無い file", powerShell).contains("A file is not in the list: sbom/added.json").endsWith("rc=1");
            Path missing = copy(signed, "missing");
            Files.delete(missing.resolve("sbom").resolve("application.cdx.json"));
            assertThat(verify(powerShell, missing, "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as("%s 一覧にある file が無い", powerShell).contains("A file of the list is missing").endsWith("rc=1");
            Path unsigned = copy(signed, "unsigned");
            Files.delete(unsigned.resolve("SHA256SUMS.sig"));
            assertThat(verify(powerShell, unsigned, "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as("%s 署名が無い", powerShell).contains("The signature (SHA256SUMS.sig) is missing").endsWith("rc=1");
            assertThat(verify(powerShell, unsigned, "-AllowUnsignedTrial"))
                    .as("%s 署名の無い正式の一式を試しとして通さない", powerShell).contains("formal delivery").endsWith("rc=1");

            Path trial = trial(signed, "trial");
            assertThat(verify(powerShell, trial, "-AllowUnsignedTrial"))
                    .as("%s 試し", powerShell).contains("unsigned trial package").contains("Done (trial").endsWith("rc=0");
            assertThat(verify(powerShell, trial, "-PublicKey", key.toString(), "-PublicKeySha256", fingerprint))
                    .as("%s 試しを正式として通さない", powerShell).contains("The signature (SHA256SUMS.sig) is missing").endsWith("rc=1");
        }
    }

    @Test
    void PowerShell版はASCIIで書きbash版と同じ終了codeの約束を持つ() throws IOException {
        byte[] bytes = Files.readAllBytes(VERIFY_PS1);
        for (byte b : bytes) {
            assertThat(b).as("Windows PowerShell 5.1 は BOM の無い file を ANSI で読む").isNotNegative();
        }
        assertThat(new String(bytes, StandardCharsets.US_ASCII)).contains("#Requires -Version 5.1").contains("-rawin")
                .contains("0 = unchanged, 1 = changed (do not use it), 2 = wrong arguments or tools (not checked)");
        assertThat(Files.readString(RELEASE.resolve("delivery").resolve("verify-delivery.sh"), StandardCharsets.UTF_8))
                .contains("終了 code: 0=一致した、1=一致しない（使わない）、2=指定か道具の誤り（確かめていない）");
    }

    private void assertSelfTest(String script, String summary, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(bash(), unix(RELEASE.resolve(script).toAbsolutePath())));
        for (String argument : arguments) {
            command.add(unix(Path.of(argument)));
        }
        Path log = Files.createTempFile(directory, "self-test", ".txt");
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
        Process process = builder.start();
        process.getOutputStream().close();
        boolean finished = process.waitFor(15, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
        }
        String output = Files.readString(log, StandardCharsets.UTF_8);
        assertThat(finished).as("%s が 15 分で終わる", script).isTrue();
        assertThat(process.exitValue()).as("%s が成功する。出力の末尾:%n%s", script, tail(output)).isZero();
        assertThat(output).as(script).containsPattern(java.util.regex.Pattern.quote(summary) + "[1-9][0-9]* cases, 0 mismatched");
        assertThat(output.lines().filter(line -> line.startsWith("NG "))).as(script).isEmpty();
    }

    /** bash（Windows では Git for Windows の bash。WSL の bash は使わない）。 */
    private static String bash() {
        String given = System.getenv("SES_TEST_BASH");
        if (given != null && !given.isBlank()) {
            return given;
        }
        if (!WINDOWS) {
            return "bash";
        }
        List<Path> candidates = new ArrayList<>();
        for (String variable : List.of("ProgramFiles", "ProgramW6432", "ProgramFiles(x86)", "LOCALAPPDATA")) {
            String base = System.getenv(variable);
            if (base != null && !base.isBlank()) {
                candidates.add(Path.of(base, "Git", "bin", "bash.exe"));
                candidates.add(Path.of(base, "Programs", "Git", "bin", "bash.exe"));
            }
        }
        String path = System.getenv("PATH");
        for (String entry : path == null ? new String[0] : path.split(java.io.File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            Path git = Path.of(entry.trim()).resolve("git.exe");
            if (Files.isRegularFile(git) && git.getParent().getParent() != null) {
                candidates.add(git.getParent().getParent().resolve("bin").resolve("bash.exe"));
            }
        }
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        return fail("Git for Windows の bash が見つからない（環境変数 SES_TEST_BASH に bash.exe の path を書ける）。納品物の道具を試さずに成功にしない");
    }

    /** bash に渡す path（Windows の区切りを / にする。Git Bash は C:/… を読める）。 */
    private static String unix(Path path) {
        return path.toString().replace('\\', '/');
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

    /** 一式の中の verify-delivery.ps1 を動かし、出力の末尾に終了 code を付けて返す。折返しと色を除いて照合する。 */
    private String verify(String powerShell, Path packageDirectory, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(powerShell, "-NoProfile"));
        if (powerShell.equals("powershell.exe")) {
            command.addAll(List.of("-ExecutionPolicy", "Bypass"));
        }
        command.addAll(List.of("-File", packageDirectory.resolve("verify-delivery.ps1").toAbsolutePath().toString()));
        command.addAll(List.of(arguments));
        Path log = Files.createTempFile(directory, "ps", ".txt");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        process.getOutputStream().close();
        assertThat(process.waitFor(180, TimeUnit.SECONDS)).as("%s が終わる", command).isTrue();
        String output = new String(Files.readAllBytes(log), StandardCharsets.ISO_8859_1)
                .replaceAll("\u001B\\[[0-9;]*m", "").replaceAll("\\s*\\r?\\n\\s*\\|?\\s*", " ");
        return output.strip() + " rc=" + process.exitValue();
    }

    /** 署名した一式の写し（PowerShell ごと・場合ごとに別の directory。名前に空白を入れる）。 */
    private Path copy(Path source, String name) throws IOException {
        copies++;
        Path target = directory.resolve("packages").resolve(copies + " " + name + " dir").resolve("package");
        try (Stream<Path> files = Files.walk(source)) {
            for (Path file : files.toList()) {
                Path destination = target.resolve(source.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(destination);
                } else {
                    Files.copy(file, destination);
                }
            }
        }
        return target;
    }

    /** 署名した一式から、署名の無い試しを作る（一覧を作り直す）。 */
    private Path trial(Path signed, String name) throws Exception {
        Path trial = copy(signed, name);
        Files.delete(trial.resolve("SHA256SUMS.sig"));
        Path manifest = trial.resolve("release-manifest.json");
        Files.writeString(manifest, Files.readString(manifest, StandardCharsets.UTF_8).replace("\"trial\": false", "\"trial\": true"), StandardCharsets.UTF_8);
        TreeMap<String, String> sums = new TreeMap<>();
        try (Stream<Path> files = Files.walk(trial)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String relative = trial.relativize(file).toString().replace('\\', '/');
                if (!relative.equals("SHA256SUMS")) {
                    sums.put(relative, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
                }
            }
        }
        StringBuilder text = new StringBuilder();
        sums.forEach((relative, digest) -> text.append(digest).append("  ").append(relative).append('\n'));
        Files.writeString(trial.resolve("SHA256SUMS"), text.toString(), StandardCharsets.US_ASCII);
        return trial;
    }

    private static String tail(String output) {
        List<String> lines = output.lines().toList();
        return String.join(System.lineSeparator(), lines.subList(Math.max(0, lines.size() - 40), lines.size()));
    }
}
