package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 *   <li>{@code verify-oci-images-test.sh}: 納品する image（OCI layout）を docker に読み込んで確かめる script（偽の docker。load の出力の
 *   各形（runner の引けない名前を含む）・manifest と設定の digest で引く・digest の image が無い・別の ID・platform）</li>
 *   <li>{@code verify-delivery-test.sh}: 署名と、企業の確認の script（bash 版）</li>
 *   <li>{@code verify-delivery.ps1}: 企業の確認の script（PowerShell 版）を、使える PowerShell（Windows PowerShell 5.1・PowerShell 7）の全てで。
 *   否定の場合は、bash 版の試験が書き出す表（cases.tsv）と場合ごとの一式をそのまま流す（同じ一式を同じに判定する）</li>
 * </ul>
 * bash（Windows では Git Bash）・Python（delivery-test.sh は 3.11 以上、他は 3.8 以上）・OpenSSL 3・PowerShell が無い環境では、試験をせずに成功にせず、理由を出して失敗する。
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
    void 納品するimageを読み込んで確かめるscriptの自己試験が通る() throws Exception {
        assertThat(assertSelfTest("verify-oci-images-test.sh", "verify-oci-images self-test: "))
                .as("docker load の出力の各形・manifest と設定の digest で引く・digest の image が無い・別の ID・platform の違いなどの場合を全て試す")
                .isGreaterThanOrEqualTo(50);
    }

    @Test
    void 署名と確認のscriptの自己試験が通りPowerShell版も同じ表の一式を同じに判定する() throws Exception {
        Path kept = directory.resolve("kept");
        assertSelfTest("verify-delivery-test.sh", "verify-delivery self-test: ", kept.toAbsolutePath().toString());
        List<String> fingerprints = Files.readAllLines(kept.resolve("fingerprints.txt"), StandardCharsets.US_ASCII);
        assertThat(fingerprints.get(0)).matches("[0-9a-f]{64}");
        // bash 版が確かめた場合の表（場所・名前・終了 code・PowerShell 版の出力に要る文・引数の記号）。bash 版と同じ一式を流す
        List<String[]> cases = Files.readAllLines(kept.resolve("cases.tsv"), StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isEmpty()).map(line -> line.split("\t", -1)).toList();
        assertThat(cases).as("bash 版の場合の表").hasSizeGreaterThanOrEqualTo(30).allSatisfy(row -> assertThat(row).hasSize(5));
        assertThat(cases.stream().map(row -> row[2]).distinct().sorted().toList()).as("表に 0・1・2 の全ての終了 code がある")
                .containsExactly("0", "1", "2");

        List<String> powerShells = powerShells();
        assertThat(powerShells).as("PowerShell（Windows PowerShell 5.1 か PowerShell 7 の pwsh）が無い。企業の確認の道具を試さずに成功にしない")
                .isNotEmpty();
        for (String powerShell : powerShells) {
            Path batchDir = Files.createTempDirectory(directory, "ps-batch-");
            List<BatchCase> batchCases = new ArrayList<>();
            int caseIndex = 0;
            for (String[] row : cases) {
                List<String> arguments = new ArrayList<>();
                for (String token : row[4].isBlank() ? new String[0] : row[4].trim().split(" ")) {
                    arguments.addAll(powerShellArguments(token, kept, fingerprints));
                }
                caseIndex++;
                batchCases.add(new BatchCase(
                        row[1],
                        row[4],
                        kept.resolve("cases").resolve(row[0]).resolve("package"),
                        arguments,
                        row[3],
                        row[2],
                        batchDir.resolve(caseIndex + ".out"),
                        batchDir.resolve(caseIndex + ".rc")));
            }
            BatchCase linkCase = prepareSymbolicLinkCase(powerShell, kept, fingerprints.get(0), batchDir, ++caseIndex);
            if (linkCase != null) {
                batchCases.add(linkCase);
            }
            runBatch(powerShell, kept, batchDir, batchCases);
            for (BatchCase batchCase : batchCases) {
                String actual = readBatchCaseResult(batchCase);
                assertThat(actual)
                        .as("%s: %s（%s）", powerShell, batchCase.name(), batchCase.tokens())
                        .contains(batchCase.expectedText())
                        .endsWith("rc=" + batchCase.expectedExit());
            }
        }
    }

    /** 表の引数の記号を、PowerShell 版の引数にする（verify-delivery-test.sh の vcase と同じ意味）。 */
    private static List<String> powerShellArguments(String token, Path kept, List<String> fingerprints) {
        String fingerprint = fingerprints.get(0);
        return switch (token) {
            case "KEY" -> List.of("-PublicKey", kept.resolve("public.txt").toString());
            case "RELKEY" -> List.of("-PublicKey", "public.txt");
            case "OTHERKEY" -> List.of("-PublicKey", kept.resolve("other-public.txt").toString());
            case "NOKEYFILE" -> List.of("-PublicKey", kept.resolve("none").toString());
            case "BADKEY" -> List.of("-PublicKey", kept.resolve("not-a-key.txt").toString());
            case "FP" -> List.of("-PublicKeySha256", fingerprint);
            case "UPPERFP" -> List.of("-PublicKeySha256", fingerprint.toUpperCase(Locale.ROOT));
            case "OTHERFP" -> List.of("-PublicKeySha256", fingerprints.get(1));
            case "ZEROFP" -> List.of("-PublicKeySha256", "0".repeat(64));
            case "SHORTFP" -> List.of("-PublicKeySha256", "abc");
            case "TRIAL" -> List.of("-AllowUnsignedTrial");
            case "UNKNOWN" -> List.of("-Force");
            case "OLDSSL" -> List.of("-OpenSsl", kept.resolve(WINDOWS ? "old-openssl.cmd" : "old-openssl").toString());
            case "LIBRESSL" -> List.of("-OpenSsl", kept.resolve(WINDOWS ? "libressl.cmd" : "libressl").toString());
            default -> fail("表に知らない引数の記号がある: " + token);
        };
    }

    /** symbolic link のある一式。Windows で link を作る権限が無い時だけ、理由を出して飛ばす（Linux の pwsh では必ず確かめる）。 */
    private BatchCase prepareSymbolicLinkCase(String powerShell, Path kept, String fingerprint, Path batchDir, int caseIndex) throws Exception {
        Path linked = copy(kept.resolve("package"), "link");
        try {
            Files.createSymbolicLink(linked.resolve("images").resolve("link"), kept.resolve("public.txt").toAbsolutePath());
        } catch (IOException | UnsupportedOperationException refused) {
            if (WINDOWS) {
                System.out.println("SKIP " + powerShell + " symbolic link: Windows で link を作れない（開発者 mode か権限が要る）: " + refused);
                return null;
            }
            throw refused;
        }
        return new BatchCase(
                "symbolic link",
                "KEY FP",
                linked,
                List.of("-PublicKey", kept.resolve("public.txt").toString(), "-PublicKeySha256", fingerprint),
                "There is a link: link",
                "1",
                batchDir.resolve(caseIndex + ".out"),
                batchDir.resolve(caseIndex + ".rc"));
    }

    private record BatchCase(
            String name,
            String tokens,
            Path packageDirectory,
            List<String> arguments,
            String expectedText,
            String expectedExit,
            Path outFile,
            Path rcFile) {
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

    /** 自己試験を動かし、全ての場合が通ったことを確かめて、場合の数を返す。 */
    private int assertSelfTest(String script, String summary, String... arguments) throws Exception {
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
        java.util.regex.Matcher counted = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(summary) + "([1-9][0-9]*) cases, 0 mismatched")
                .matcher(output);
        assertThat(counted.find()).as("%s の要約（%s<件数> cases, 0 mismatched）。出力の末尾:%n%s", script, summary, tail(output)).isTrue();
        assertThat(output.lines().filter(line -> line.startsWith("NG "))).as(script).isEmpty();
        return Integer.parseInt(counted.group(1));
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

    /** 1 つの PowerShell 起動で全ケースを順に実行し、冷起動コストを削減する。配列 splat は位置引数に誤結合されるためリテラル呼び出しを書き出す。 */
    private void runBatch(String powerShell, Path workingDirectory, Path batchDir, List<BatchCase> batchCases) throws Exception {
        StringBuilder script = new StringBuilder();
        script.append("$ErrorActionPreference = 'Continue'\n");
        script.append("function Invoke-VerifyCase([string]$OutFile, [string]$RcFile, [scriptblock]$Call) {\n");
        script.append("  $ErrorActionPreference = 'Continue'\n");
        script.append("  $global:LASTEXITCODE = 0\n");
        script.append("  $out = @()\n");
        script.append("  try {\n");
        script.append("    $out = @(& $Call *>&1)\n");
        script.append("    $rc = $LASTEXITCODE\n");
        script.append("  } catch {\n");
        script.append("    $out += $_.Exception.Message\n");
        script.append("    $rc = if ($LASTEXITCODE -ne 0) { $LASTEXITCODE } else { 1 }\n");
        script.append("  }\n");
        script.append("  $utf8 = New-Object System.Text.UTF8Encoding($false)\n");
        script.append("  $text = (($out | ForEach-Object { $_.ToString() }) -join \"`n\")\n");
        script.append("  [System.IO.File]::WriteAllText($OutFile, $text, $utf8)\n");
        script.append("  [System.IO.File]::WriteAllText($RcFile, \"$rc\", $utf8)\n");
        script.append("}\n");
        for (BatchCase batchCase : batchCases) {
            Path verifyScript = batchCase.packageDirectory().resolve("verify-delivery.ps1").toAbsolutePath();
            script.append("Invoke-VerifyCase ")
                    .append(psQuote(batchCase.outFile().toAbsolutePath().toString()))
                    .append(' ')
                    .append(psQuote(batchCase.rcFile().toAbsolutePath().toString()))
                    .append(" { & ")
                    .append(psQuote(verifyScript.toString()));
            for (String argument : batchCase.arguments()) {
                script.append(' ').append(formatPowerShellArg(argument));
            }
            script.append(" }\n");
        }
        Path batchScript = batchDir.resolve("run-batch.ps1");
        // Windows PowerShell 5.1 で非 ASCII パスを正しく読むため UTF-8 BOM 付きで書き出す（verify-delivery.ps1 本体は ASCII のまま変更しない）。
        Files.writeString(batchScript, "\uFEFF" + script, StandardCharsets.UTF_8);

        List<String> command = new ArrayList<>(List.of(powerShell, "-NoProfile"));
        if (powerShell.equals("powershell.exe")) {
            command.addAll(List.of("-ExecutionPolicy", "Bypass"));
        }
        command.addAll(List.of("-File", batchScript.toAbsolutePath().toString()));
        Path log = batchDir.resolve("batch.log");
        Process process = new ProcessBuilder(command).directory(workingDirectory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        process.getOutputStream().close();
        boolean finished = process.waitFor(5, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
        }
        String runnerOutput = Files.readString(log, StandardCharsets.UTF_8);
        assertThat(finished).as("%s の batch 実行が 5 分で終わる", powerShell).isTrue();
        assertThat(process.exitValue()).as("%s の batch 実行が成功する。出力:%n%s", powerShell, tail(runnerOutput)).isZero();
    }

    private static String readBatchCaseResult(BatchCase batchCase) throws IOException {
        assertThat(batchCase.outFile()).as("case output exists: %s", batchCase.name()).exists();
        assertThat(batchCase.rcFile()).as("case exit code exists: %s", batchCase.name()).exists();
        String output = Files.readString(batchCase.outFile(), StandardCharsets.UTF_8)
                .replaceAll("\u001B\\[[0-9;]*m", "").replaceAll("\\s*\\r?\\n\\s*\\|?\\s*", " ");
        String rc = Files.readString(batchCase.rcFile(), StandardCharsets.UTF_8).strip();
        return output.strip() + " rc=" + rc;
    }

    private static String formatPowerShellArg(String argument) {
        if (argument.matches("-[A-Za-z0-9]+")) {
            return argument;
        }
        return psQuote(argument);
    }

    private static String psQuote(String value) {
        return "'" + value.replace("'", "''") + "'";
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

    private static String tail(String output) {
        List<String> lines = output.lines().toList();
        return String.join(System.lineSeparator(), lines.subList(Math.max(0, lines.size() - 40), lines.size()));
    }
}
