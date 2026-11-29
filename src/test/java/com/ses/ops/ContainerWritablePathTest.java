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

    // ---- app の image

    @Test
    void appのDockerfileはtmpだけをVOLUMEにしownerとmodeを宣言の前に付ける() throws IOException {
        List<String> instructions = instructions(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8));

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
                .isEqualTo(new TreeSet<>(volumes(instructions(Files.readString(APP_DOCKERFILE, StandardCharsets.UTF_8)))));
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
