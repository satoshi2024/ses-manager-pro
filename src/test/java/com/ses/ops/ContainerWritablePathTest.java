package com.ses.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 読取り専用の root filesystem で動く container が、書込み先の volume へ書けることの静的検査（Docker・AWS 不要。ENT-AWS-P01）。
 *
 * <p>Fargate の bind volume は既定で root 所有・0755 で、image の {@code Dockerfile} が同じ絶対 path を {@code VOLUME} で宣言し、
 * 宣言の前に owner を付けている時だけ、その owner の volume になる（AWS の文書 bind-mounts。2026-11-29 に確認）。offline の
 * compose は {@code tmpfs} に uid を付けているため、この差に気付けない。実 container での確認は
 * {@code scripts/release/verify-release-image.sh}（CI の {@code release-artifact-guard}）が行う。
 */
class ContainerWritablePathTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path TEMPLATE = Path.of("infra", "ecs", "task-definition.prod.json");
    private static final Path APP_DOCKERFILE = Path.of("Dockerfile");
    private static final Path CLAMAV = Path.of("infra", "ecs", "clamav");

    // ---- app の image

    @Test
    void appのDockerfileはtmpだけをVOLUMEにしownerとmodeを宣言の前に付ける() throws IOException {
        List<String> instructions = stage(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8), "app");

        assertThat(volumes(instructions)).as("/app/uploads・/app/privacy-trust は EFS の mount なので VOLUME にしない")
                .containsExactly("/tmp");
        assertThat(writableProblems(instructions, "ses:ses", Set.of("/tmp"))).isEmpty();
        assertThat(instructions).anyMatch(line -> line.contains("groupadd --gid 10001 ses"))
                .anyMatch(line -> line.contains("useradd --uid 10001 --gid ses")).contains("USER ses:ses");
    }

    @Test
    void 雛形のappの書込み先はDockerfileのVOLUMEとEFSだけでuidを上書きしない() throws IOException {
        JsonNode app = container("ses-manager");

        assertThat(app.path("user").isMissingNode()).as("image の uid 10001 のまま動かす（VOLUME の owner と揃える）").isTrue();
        assertThat(app.path("readonlyRootFilesystem").asBoolean()).isTrue();
        assertThat(bindMountPaths(app)).as("EFS でない書込み先は image が VOLUME で宣言し owner を付けた path だけ")
                .isEqualTo(new TreeSet<>(volumes(stage(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8), "app"))));
    }

    // ---- 移行用の image（同じ Dockerfile の migrator の段）

    @Test
    void 移行用のimageもtmpだけをVOLUMEにし非rootで動く() throws IOException {
        List<String> instructions = stage(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8), "migrator");

        assertThat(volumes(instructions)).containsExactly("/tmp");
        assertThat(writableProblems(instructions, "ses:ses", Set.of("/tmp"))).isEmpty();
        assertThat(instructions).anyMatch(line -> line.contains("groupadd --gid 10001 ses"))
                .anyMatch(line -> line.contains("useradd --uid 10001 --gid ses")).contains("USER ses:ses");
    }

    @Test
    void Dockerfileの段は証明書とmigratorとappだけで既定のtargetはappである() throws IOException {
        List<String> all = instructions(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8));

        assertThat(all.stream().filter(line -> line.startsWith("FROM "))).as("最後の段が既定の target")
                .containsExactly("FROM ${JRE_BASE} AS rds-ca", "FROM ${JRE_BASE} AS migrator", "FROM ${JRE_BASE} AS app");
        assertThat(all.stream().filter(line -> line.contains("--from=")).distinct()).as("app と migrator の間で file を渡さない（証明書だけ）")
                .containsExactly("COPY --from=rds-ca /work/rds-ca.p12 /app/rds-ca/rds-ca.p12");
    }

    // ---- ClamAV の派生 image

    @Test
    void ClamAVの派生imageは4つの書込み先のownerを付けて非rootで動く() throws IOException {
        List<String> instructions = instructions(Files.readString(CLAMAV.resolve("Dockerfile"), StandardCharsets.UTF_8));
        Set<String> expected = new TreeSet<>(List.of("/var/lib/clamav", "/run/clamav", "/var/log/clamav", "/tmp"));

        assertThat(new TreeSet<>(volumes(instructions))).isEqualTo(expected);
        assertThat(writableProblems(instructions, "clamav:clamav", expected)).isEmpty();
        assertThat(instructions).contains("USER clamav:clamav");
        assertThat(bindMountPaths(container("clamav"))).as("雛形の書込み先と一致").isEqualTo(expected);
        assertThat(container("clamav").path("user").isMissingNode()).isTrue();
    }

    /**
     * base は署名を含まない公式の tag（末尾が _base）を digest で固定し、digest の無い値では build を失敗させる。tag だけの指定は、上流の
     * 付け替えで別の build になる。署名は配布物に含めず、起動のたびに取る（含まれていれば generate_sbom.py が試行・正式とも失敗にする）。
     */
    @Test
    void ClamAVの派生imageのbaseは署名の無いtagをdigestで固定し無ければbuildを失敗させる() throws IOException {
        List<String> instructions = instructions(Files.readString(CLAMAV.resolve("Dockerfile"), StandardCharsets.UTF_8));

        // 署名を含まない tag（末尾が _base）。公式の build 番号の付いた tag（1.4.7-2_base 等）も許す
        assertThat(instructions.get(0))
                .matches("ARG CLAMAV_BASE=clamav/clamav:[0-9]+(?:\\.[0-9]+)+(?:-[0-9]+)?_base@sha256:[0-9a-f]{64}");
        assertThat(instructions.subList(1, 3)).as("FROM の後で ARG を宣言し直さないと値が見えない")
                .containsExactly("FROM ${CLAMAV_BASE}", "ARG CLAMAV_BASE");
        assertThat(instructions.get(3)).startsWith("RUN printf '%s' \"${CLAMAV_BASE}\" | grep -Eq '@sha256:[0-9a-f]{64}$'")
                .contains("exit 1");
        assertThat(instructions.stream().filter(line -> line.startsWith("FROM "))).hasSize(1);
    }

    /**
     * 入口は freshclam の終了 code ではなく署名の鮮度で clamd を起こすかを決める（配布元に届かない・bytecode だけの失敗で止めず、429・
     * cool-down の「成功」を成功と数えない）。判定の挙動は {@code scripts/release/clamav-entrypoint-test.sh} が stub で確かめる。
     */
    @Test
    void ClamAVの入口は署名の鮮度だけで起動を決める() throws IOException {
        String entrypoint = Files.readString(CLAMAV.resolve("ses-clamav-entrypoint.sh"), StandardCharsets.UTF_8);

        assertThat(entrypoint).contains("if signatures_fresh; then").contains("cut -d: -f9")
                .contains("\"$age\" -gt $((max_age_hours * 3600))").contains("'^[1-9][0-9]{0,2}$'").contains("-gt 168")
                .doesNotContain("until update_signatures").doesNotContain("if update_signatures");
        // 打ち切った取得の残り、裏の process、公式の配布元の指定
        assertThat(entrypoint).contains("rm -rf /var/lib/clamav/tmp.*").contains("stop_background").contains("grep -Fiq '.clamav.net'");
        // 打ち切ったかは経過時間で決める（打ち切った時の終了 code は timeout の作りで違い、Alpine の busybox は 124 でなく 143 か 137）
        List<String> code = entrypoint.lines().map(String::strip).filter(line -> !line.startsWith("#")).toList();
        assertThat(code).contains("update_started=$(date +%s)")
                .contains("if [ \"$update_code\" -ne 0 ] && [ $(($(date +%s) - update_started)) -ge \"$limit\" ]; then")
                .noneMatch(line -> line.matches(".*\"\\$update_code\" -eq (124|137|143).*"));
        assertThat(Path.of("scripts", "release", "clamav-entrypoint-test.sh")).exists();
    }

    /**
     * 公式 image の入口（{@code /init}）は root で動き {@code /run/lock} と {@code /var/lock} を作る（読取り専用の root では失敗する）うえ、
     * 最後に {@code tail -f /dev/null} になるため、clamd が落ちても container が終わらず restartPolicy が働かない（2026-11-29 に
     * clamav-docker の source で確認）。派生 image は自前の入口で clamd の終了を container の終了にする。
     */
    @Test
    void ClamAVの派生imageの入口はclamdの終了をcontainerの終了にする() throws IOException {
        List<String> instructions = instructions(Files.readString(CLAMAV.resolve("Dockerfile"), StandardCharsets.UTF_8));
        String entrypoint = Files.readString(CLAMAV.resolve("ses-clamav-entrypoint.sh"), StandardCharsets.UTF_8);
        List<String> code = entrypoint.lines().map(String::strip).filter(line -> !line.startsWith("#")).toList();

        assertThat(instructions).contains("ENTRYPOINT [\"/usr/local/bin/ses-clamav-entrypoint.sh\"]");
        assertThat(entrypoint).startsWith("#!/bin/sh\n").doesNotContain("\r");
        assertThat(code).noneMatch(line -> line.contains("tail -f")).anyMatch(line -> line.contains("wait \"$clamd_pid\""))
                .anyMatch(line -> line.startsWith("trap "));
        // restartAttemptPeriod（60 秒）より早く終わると ECS は起こし直さないため、それより長く動いてから終わる
        Matcher minimum = Pattern.compile("(?m)^min_run_seconds=(\\d+)$").matcher(entrypoint);
        assertThat(minimum.find()).isTrue();
        assertThat(Integer.parseInt(minimum.group(1))).as("照合が許す restartAttemptPeriod の上限（89）より長い").isEqualTo(90)
                .isGreaterThan(container("clamav").path("restartPolicy").path("restartAttemptPeriod").asInt());
        for (String field : List.of("command", "entryPoint", "workingDirectory", "environment")) {
            assertThat(container("clamav").path(field).isMissingNode()).as("雛形は入口と既定の設定を変えない: %s", field).isTrue();
        }
        // 書込み先は 4 つの volume だけ（root filesystem は読取り専用）
        for (String path : List.of("/var/lib/clamav", "/run/clamav", "/var/log/clamav", "/tmp")) {
            assertThat(entrypoint).contains(path);
        }
    }

    @Test
    void ClamAVの設定はloopbackだけで受け書込み先をvolumeに置く() throws IOException {
        List<String> clamd = settings("clamd.conf");
        List<String> freshclam = settings("freshclam.conf");

        assertThat(clamd).contains("TCPSocket 3310", "TCPAddr 127.0.0.1", "LocalSocket /run/clamav/clamd.sock",
                "PidFile /run/clamav/clamd.pid", "TemporaryDirectory /tmp", "DatabaseDirectory /var/lib/clamav");
        assertThat(clamd.stream().filter(line -> line.startsWith("TCPAddr"))).containsExactly("TCPAddr 127.0.0.1");
        assertThat(freshclam).contains("DatabaseDirectory /var/lib/clamav", "PidFile /run/clamav/freshclam.pid",
                "NotifyClamd /etc/clamav/clamd.conf");
        // mirror・proxy は入口が environment から足す（image の設定には置かない）
        assertThat(freshclam).noneMatch(line -> line.startsWith("PrivateMirror") || line.startsWith("HTTPProxy"));
        assertThat(clamd).noneMatch(line -> line.startsWith("Example"));
        assertThat(freshclam).noneMatch(line -> line.startsWith("Example"));
        // health の command は雛形と同じ名前で、loopback の 127.0.0.1 へ送る（localhost の名前解決に頼らない）
        String check = Files.readString(CLAMAV.resolve("clamdcheck.sh"), StandardCharsets.UTF_8);
        assertThat(check).startsWith("#!/bin/sh\n").contains("127.0.0.1").contains("3310").contains("PONG").doesNotContain("\r");
        assertThat(container("clamav").path("healthCheck").path("command").path(1).asText()).startsWith("clamdcheck.sh");
    }

    /** Windows の checkout（autocrlf）で build しても、設定と script が CRLF にならない。 */
    @Test
    void ClamAVの設定はcheckoutの環境によらずLFである() throws IOException {
        assertThat(Files.readString(Path.of(".gitattributes"), StandardCharsets.UTF_8).lines().map(String::strip))
                .contains("infra/ecs/clamav/*.conf text eol=lf", "*.sh text eol=lf", "Dockerfile text eol=lf");
        for (String name : List.of("clamd.conf", "freshclam.conf")) {
            assertThat(Files.readString(CLAMAV.resolve(name), StandardCharsets.UTF_8)).as(name).doesNotContain("\r");
        }
    }

    // ---- 検査そのものが欠陥を拾うこと

    @Test
    void 検査はVOLUMEが無いことownerの欠落と宣言の後のownerの変更を拾う() {
        String ok = """
                RUN chown ses:ses /tmp && chmod 1777 /tmp
                VOLUME ["/tmp"]
                USER ses:ses
                """;
        assertThat(writableProblems(instructions(ok), "ses:ses", Set.of("/tmp"))).isEmpty();
        for (String bad : List.of(
                "USER ses:ses\n",
                "VOLUME [\"/tmp\"]\nUSER ses:ses\n",
                "VOLUME [\"/tmp\"]\nRUN chown ses:ses /tmp && chmod 1777 /tmp\nUSER ses:ses\n",
                "RUN chown ses:ses /tmp\nVOLUME [\"/tmp\"]\nUSER ses:ses\n",
                "RUN chown root:root /tmp && chmod 1777 /tmp\nVOLUME [\"/tmp\"]\nUSER ses:ses\n",
                "RUN chown ses:ses /tmp && chmod 1777 /tmp\nVOLUME [\"/tmp\"]\nUSER root\n",
                "RUN chown ses:ses /tmp && chmod 1777 /tmp\nVOLUME [\"/tmp\"]\n",
                "RUN chown ses:ses /tmp && chmod 1777 /tmp\nVOLUME [\"/tmp\"]\nUSER ses:ses\nUSER root\n",
                "USER ses:ses\nRUN chown ses:ses /tmp && chmod 1777 /tmp\nVOLUME [\"/tmp\"]\n",
                "# VOLUME [\"/tmp\"]\nRUN chown ses:ses /tmp && chmod 1777 /tmp\nUSER ses:ses\n")) {
            assertThat(writableProblems(instructions(bad), "ses:ses", Set.of("/tmp"))).as(bad).isNotEmpty();
        }
    }

    /**
     * 書込み先の path ごとに、(1) VOLUME の宣言があり、(2) 宣言より前の RUN（root で動く = USER より前）が owner を付け、(3) /tmp は
     * 1777、それ以外は所有者が書ける mode を付け、(4) 宣言の後の RUN・COPY が触らず（触った変更は volume に残らない）、
     * (5) 最後の USER が owner と同じであること。
     */
    static List<String> writableProblems(List<String> instructions, String owner, Set<String> paths) {
        List<String> problems = new ArrayList<>();
        int volumeAt = -1;
        int userAt = -1;
        for (int i = 0; i < instructions.size(); i++) {
            if (instructions.get(i).startsWith("VOLUME ")) {
                volumeAt = i;
            } else if (userAt < 0 && instructions.get(i).startsWith("USER ")) {
                userAt = i;
            }
        }
        if (volumeAt < 0) {
            return List.of("VOLUME が無い");
        }
        List<String> declared = volumes(instructions);
        List<String> before = instructions.subList(0, userAt < 0 ? volumeAt : Math.min(volumeAt, userAt)).stream()
                .filter(line -> line.startsWith("RUN ")).toList();
        List<String> after = instructions.subList(volumeAt + 1, instructions.size()).stream()
                .filter(line -> line.startsWith("RUN ") || line.startsWith("COPY ") || line.startsWith("ADD ")).toList();
        for (String path : paths) {
            Pattern target = Pattern.compile("(?<![\\w./-])" + Pattern.quote(path) + "(?![\\w./-])");
            if (!declared.contains(path)) {
                problems.add(path + " の VOLUME が無い");
            }
            if (before.stream().flatMap(line -> List.of(line.split("&&")).stream())
                    .noneMatch(command -> command.contains("chown ") && command.contains(" " + owner + " ")
                            && target.matcher(command).find())) {
                problems.add(path + " の owner を VOLUME の宣言の前に " + owner + " にしていない");
            }
            boolean moded = before.stream().flatMap(line -> List.of(line.split("&&")).stream())
                    .anyMatch(command -> target.matcher(command).find()
                            && (path.equals("/tmp") ? command.contains("chmod 1777") : command.contains("install -d") || command.contains("chmod ")));
            if (!moded) {
                problems.add(path + " の mode を VOLUME の宣言の前に付けていない");
            }
            if (after.stream().anyMatch(line -> target.matcher(line).find())) {
                problems.add(path + " を VOLUME の宣言の後で変えている");
            }
        }
        List<String> users = instructions.stream().filter(line -> line.startsWith("USER ")).toList();
        if (users.isEmpty() || !users.get(users.size() - 1).equals("USER " + owner)) {
            problems.add("最後の USER が " + owner + " でない");
        }
        return problems;
    }

    /** {@code FROM … AS <name>} から次の {@code FROM} の前までの命令（{@code FROM} を除く）。 */
    static List<String> stage(String dockerfile, String name) {
        List<String> instructions = instructions(dockerfile);
        int from = -1;
        int to = instructions.size();
        for (int index = 0; index < instructions.size(); index++) {
            if (instructions.get(index).startsWith("FROM ")) {
                if (from >= 0) {
                    to = index;
                    break;
                }
                if (instructions.get(index).endsWith(" AS " + name)) {
                    from = index;
                }
            }
        }
        assertThat(from).as("Dockerfile の段 %s", name).isNotNegative();
        return instructions.subList(from + 1, to);
    }

    static List<String> volumes(List<String> instructions) {
        List<String> paths = new ArrayList<>();
        for (String line : instructions) {
            if (line.startsWith("VOLUME ")) {
                Matcher matcher = Pattern.compile("\"([^\"]+)\"").matcher(line);
                while (matcher.find()) {
                    paths.add(matcher.group(1));
                }
            }
        }
        return paths;
    }

    /** comment を除き、継続行（{@code \}）をつないだ命令の列。 */
    static List<String> instructions(String dockerfile) {
        List<String> instructions = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : dockerfile.lines().toList()) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            boolean continues = line.endsWith("\\");
            current.append(continues ? line.substring(0, line.length() - 1).strip() + " " : line);
            if (!continues) {
                instructions.add(current.toString().strip());
                current.setLength(0);
            }
        }
        return instructions;
    }

    private static List<String> settings(String name) throws IOException {
        return Files.readString(CLAMAV.resolve(name), StandardCharsets.UTF_8).lines()
                .map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
    }

    /** 雛形の container の mount のうち、EFS でない（bind の）もので書ける path。 */
    private static Set<String> bindMountPaths(JsonNode container) throws IOException {
        Set<String> bind = new TreeSet<>();
        for (JsonNode volume : taskDefinition().path("volumes")) {
            if (volume.path("efsVolumeConfiguration").isMissingNode()) {
                assertThat(volume.path("host").path("sourcePath").isMissingNode()).as("Fargate は host の path を使えない").isTrue();
                bind.add(volume.path("name").asText());
            }
        }
        Set<String> paths = new TreeSet<>();
        for (JsonNode mount : container.path("mountPoints")) {
            if (bind.contains(mount.path("sourceVolume").asText()) && !mount.path("readOnly").asBoolean()) {
                paths.add(mount.path("containerPath").asText());
            }
        }
        return paths;
    }

    private static JsonNode container(String name) throws IOException {
        for (JsonNode container : taskDefinition().path("containerDefinitions")) {
            if (name.equals(container.path("name").asText())) {
                return container;
            }
        }
        throw new AssertionError("container " + name + " が task definition に無い");
    }

    private static JsonNode taskDefinition() throws IOException {
        return JSON.readTree(Files.readString(TEMPLATE, StandardCharsets.UTF_8));
    }
}
