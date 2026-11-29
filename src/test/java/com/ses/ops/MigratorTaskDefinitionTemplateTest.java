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
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 移行用の image の task definition の雛形（Docker・AWS 不要）。one-off task 用で、app の task definition とは秘密も role も分ける。
 * 実値の照合は {@code validate-migrator-task-definition.ps1}（CI は雛形と自己検査だけを動かす）。
 */
class MigratorTaskDefinitionTemplateTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path TEMPLATE = Path.of("infra", "ecs", "task-definition.migrator.json");
    private static final Path APP_TEMPLATE = Path.of("infra", "ecs", "task-definition.prod.json");
    private static final Path OFFLINE = Path.of("infra", "ecs", "offline");

    @Test
    void 雛形は移行用のcontainer1つだけで書込み先はtmpだけportもEFSも持たない() throws IOException {
        JsonNode task = JSON.readTree(TEMPLATE.toFile());
        assertThat(task.path("containerDefinitions")).hasSize(1);
        JsonNode container = task.path("containerDefinitions").get(0);

        assertThat(container.path("name").asText()).isEqualTo("ses-migrator");
        assertThat(container.path("readonlyRootFilesystem").asBoolean()).isTrue();
        assertThat(container.path("essential").asBoolean()).isTrue();
        assertThat(container.path("stopTimeout").asInt()).as("DB の変更の途中で切らないための上限").isEqualTo(120);
        assertThat(container.path("linuxParameters").path("initProcessEnabled").asBoolean()).isTrue();
        for (String field : List.of("portMappings", "healthCheck", "entryPoint", "environmentFiles", "user", "dependsOn", "restartPolicy")) {
            assertThat(container.has(field)).as(field).isFalse();
        }
        assertThat(names(container.path("command"))).containsExactly("help");
        assertThat(task.path("volumes")).hasSize(1);
        assertThat(task.path("volumes").get(0).path("name").asText()).isEqualTo("tmp");
        assertThat(task.path("volumes").get(0).has("efsVolumeConfiguration")).isFalse();
        assertThat(container.path("mountPoints")).hasSize(1);
        assertThat(container.path("mountPoints").get(0).path("containerPath").asText()).isEqualTo("/tmp");
        assertThat(task.has("taskRoleArn")).as("AWS の API を使わない").isFalse();
    }

    @Test
    void 秘密と環境変数は移行用のものだけでappと共有しない() throws IOException {
        JsonNode container = JSON.readTree(TEMPLATE.toFile()).path("containerDefinitions").get(0);
        JsonNode app = JSON.readTree(APP_TEMPLATE.toFile());

        assertThat(fields(container.path("environment"), "name")).as("接続するつもりの DB は引数で受ける（同じ task definition に書かない）")
                .containsExactlyInAnyOrder("FLYWAY_URL");
        assertThat(fields(container.path("secrets"), "name")).containsExactlyInAnyOrder("FLYWAY_USER", "FLYWAY_PASSWORD", "ADMIN_INITIAL_PASSWORD");
        String url = value(container, "FLYWAY_URL");
        assertThat(url).startsWith("jdbc:mysql://DB_HOST_PLACEHOLDER:3306/").contains("sslMode=VERIFY_IDENTITY")
                .doesNotContain("#", "@", "%", "+", "autoReconnect");
        JsonNode log = container.path("logConfiguration").path("options");
        assertThat(log.path("mode").asText()).as("log の基盤が DB の変更を待たせない").isEqualTo("non-blocking");
        assertThat(log.path("max-buffer-size").asText()).isEqualTo("25m");
        assertThat(JSON.readTree(TEMPLATE.toFile()).path("executionRoleArn").asText())
                .as("app の executionRole から移行用の秘密を読めないようにする").isNotEqualTo(app.path("executionRoleArn").asText());
        for (JsonNode definition : app.path("containerDefinitions")) {
            assertThat(new TreeSet<>(fields(definition.path("secrets"), "valueFrom")))
                    .doesNotContainAnyElementsOf(fields(container.path("secrets"), "valueFrom"));
        }
    }

    @Test
    void 命令の例は実際の命令と同じ語で始まる() throws IOException {
        JsonNode examples = JSON.readTree(TEMPLATE.toFile()).path("_commandExamples");

        assertThat(examples).isNotEmpty();
        for (JsonNode example : examples) {
            assertThat(String.join(" ", names(example))).matches("(migrate|verify|journal migrate|journal verify) --mode=(fresh|upgrade).*")
                    .contains(" --expect-host=").contains(" --expect-schema=");
        }
    }

    @Test
    void appのtask_definitionは従来どおり命令の上書きを禁じる() throws IOException {
        String validator = Files.readString(OFFLINE.resolve("validate-task-definition.ps1"), StandardCharsets.UTF_8);
        assertThat(validator).contains("foreach ($field in @('command', 'entryPoint'))").contains("must keep the image $field");
        for (JsonNode container : JSON.readTree(APP_TEMPLATE.toFile()).path("containerDefinitions")) {
            assertThat(container.has("command")).isFalse();
            assertThat(container.has("entryPoint")).isFalse();
        }
        for (String script : List.of("validate-migrator-task-definition.ps1", "test-validate-migrator-task-definition.ps1")) {
            assertThat(Files.readString(OFFLINE.resolve(script), StandardCharsets.UTF_8)).as("Windows PowerShell 5.1 でも読めるように ASCII だけ")
                    .matches("(?s)\\p{ASCII}*");
        }
    }

    private static List<String> names(JsonNode array) {
        List<String> names = new ArrayList<>();
        array.forEach(value -> names.add(value.asText()));
        return names;
    }

    private static List<String> fields(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(entry -> values.add(entry.path(field).asText()));
        return values;
    }

    private static String value(JsonNode container, String name) {
        for (JsonNode entry : container.path("environment")) {
            if (entry.path("name").asText().equals(name)) {
                return entry.path("value").asText();
            }
        }
        return null;
    }
}
