package com.ses.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * task definition の雛形が、ECS の API と Fargate が受け付ける範囲に収まることの静的検査（Docker・AWS 不要。ENT-AWS-P01）。
 *
 * <p>範囲の外の値は {@code RegisterTaskDefinition} が拒むため、配備の日まで誰も気付かない（ClamAV の {@code startPeriod} は
 * 600 のまま雛形に残っていた）。範囲は AWS の文書（API_HealthCheck・API_ContainerDefinition・API_ContainerRestartPolicy・
 * API_LogConfiguration・fargate-tasks-services）で 2026-11-29 に確かめた値。{@code validate-task-definition.ps1} の同じ検査は
 * CI で動かないため、雛形の分をここで固定する。
 */
class EcsTaskDefinitionLimitsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path PRODUCTION = Path.of("infra", "ecs", "task-definition.prod.json");
    private static final Path LOCAL = Path.of("infra", "local-aws", "ecs", "task-definition.local.json");
    private static final Path VALIDATOR = Path.of("infra", "ecs", "offline", "validate-task-definition.ps1");
    private static final String AGE_WARNING = "[ses-clamav] WARN signature-age";

    @Test
    void 本番とlocal検証用の雛形はECSのAPIとFargateの範囲に収まる() throws IOException {
        assertThat(problems(read(PRODUCTION))).isEmpty();
        assertThat(problems(read(LOCAL))).isEmpty();
    }

    /**
     * ClamAV は署名を取り終えるまで健康でない。{@code startPeriod} の上限は 300 秒なので、それより長く掛かる分は
     * {@code retries}（最大 10）と {@code interval} で吸収する（以前の雛形の意図は 600 秒＋3 回 × 60 秒 = 780 秒）。
     */
    @Test
    void ClamAVの起動の猶予はstartPeriodとretriesの合計で署名の取得を待つ() throws IOException {
        JsonNode health = container(read(PRODUCTION), "clamav").path("healthCheck");

        assertThat(health.path("startPeriod").asInt()).isLessThanOrEqualTo(300);
        assertThat(health.path("startPeriod").asInt() + health.path("retries").asInt() * health.path("interval").asInt())
                .as("unhealthy と判定されるまでの時間").isGreaterThanOrEqualTo(780);
        assertThat(read(PRODUCTION).path("_offlineAcceptanceNotes").path("CLAMAV_HEALTH").asText())
                .as("clamd が healthy になるのが遅れても app は使える（non-essential）ことを雛形に書く")
                .contains("non-essential").contains("startPeriod");
    }

    /** clamd が落ちても ECS は non-essential の container を起こし直さない。restartPolicy（Fargate の Linux で使える）で起こし直す。 */
    @Test
    void ClamAVはrestartPolicyで起こし直す() throws IOException {
        JsonNode policy = container(read(PRODUCTION), "clamav").path("restartPolicy");

        assertThat(policy.path("enabled").asBoolean()).isTrue();
        assertThat(policy.path("restartAttemptPeriod").asInt())
                .as("この秒数を動いた container だけが起こし直される（下限 60）。入口が保証する 90 秒より短くする").isEqualTo(60);
        assertThat(policy.path("ignoredExitCodes").size()).as("終了 code によらず起こし直す").isZero();
    }

    /**
     * log group は task に作らせない。管理 policy {@code AmazonECSTaskExecutionRolePolicy} は {@code logs:CreateLogGroup} を含まず、
     * 作れたとしても保存期間が無期限になる。IaC か手順で、保存期間を付けて先に作る。
     */
    @Test
    void log_groupはtaskに作らせない() throws IOException {
        JsonNode taskDefinition = read(PRODUCTION);
        for (JsonNode container : taskDefinition.path("containerDefinitions")) {
            assertThat(container.path("logConfiguration").path("options").path("awslogs-create-group").asText())
                    .as("%s", container.path("name").asText()).isEqualTo("false");
        }
        assertThat(taskDefinition.path("_offlineAcceptanceNotes").path("LOG_GROUP").asText())
                .contains("awslogs-create-group").contains("/ecs/ses-manager-prod").contains("retention");
    }

    /** 後備（bind volume の owner が実 Fargate で効かない時の tmpfs）と、ClamAV の署名の鮮度の規則を、登録する人が読む注記に残す。 */
    @Test
    void 雛形の注記はtmpfsの後備と署名の鮮度の規則を書く() throws IOException {
        JsonNode notes = read(PRODUCTION).path("_offlineAcceptanceNotes");

        assertThat(notes.path("WRITABLE_VOLUMES").asText()).doesNotContain("Fargate has no tmpfs")
                .contains("linuxParameters.tmpfs").contains("\"uid=10001\"").contains("\"mode=1777\"")
                .contains("/var/lib/clamav (size 1024").contains("the image carries no signatures");
        // image は署名を持たない（base は _base の tag）ため、新しい task は毎回、署名の全てを取ってから clamd を起動する
        assertThat(notes.path("CLAMAV_SIGNATURES").asText()).contains("CLAMAV_MAX_SIGNATURE_AGE_HOURS").contains("default 120")
                .contains(AGE_WARNING).contains("carries no signatures").contains("downloads the whole database");
        assertThat(notes.path("CLAMAV_RESTART").asText()).contains("from 60 to 89");
        // 入口と雛形・照合の値が揃う（最短稼働 90 秒 > restartAttemptPeriod の上限 89 秒）
        assertThat(Files.readString(Path.of("infra", "ecs", "clamav", "ses-clamav-entrypoint.sh"), StandardCharsets.UTF_8))
                .contains("\nmin_run_seconds=90\n").contains("${CLAMAV_MAX_SIGNATURE_AGE_HOURS-120}")
                .contains("\nwarn_age_hours=48\n").contains("\nwatch_interval_seconds=3600\n").contains("log \"WARN signature-age ");
        // 監視が検索する固定の語と既定値は、手順・雛形・照合・入口で揃える
        for (Path document : List.of(Path.of(".kiro", "specs", "production-launch", "deploy-runbook.md"), Path.of("infra", "ecs", "README.md"))) {
            assertThat(Files.readString(document, StandardCharsets.UTF_8)).as("%s", document).contains(AGE_WARNING).contains("既定 120");
        }
        assertThat(Files.readString(VALIDATOR, StandardCharsets.UTF_8)).contains("the entrypoint uses 120 when it is absent");
    }

    /** {@code validate-task-definition.ps1} は CI で動かないため、範囲の検査と大きさの検査が消える回帰をここで止める。 */
    @Test
    void validatorはECSの範囲とFargateの大きさを検査する() throws IOException {
        String validator = Files.readString(VALIDATOR, StandardCharsets.UTF_8);

        assertThat(validator)
                .contains("'startPeriod' 0 300").contains("'interval' 5 300").contains("'timeout' 2 60").contains("'retries' 1 10")
                .contains("'stopTimeout' 2 120").contains("'startTimeout' 2 120").contains("'restartAttemptPeriod' 60 1800")
                .contains("awslogs-create-group").contains("function Test-FargateSize")
                .contains("restartAttemptPeriod must be given and from 60 to 89").contains("'sizeInGiB' 21 200")
                .contains("clamav container cpu/memory must be 1024/4096").contains("CLAMAV_MAX_SIGNATURE_AGE_HOURS")
                .contains("runtimePlatform must be LINUX on X86_64").contains("ephemeralStorage needs sizeInGiB")
                .contains("must not use dependsOn").contains("ses-manager must not have a restartPolicy");
        // tmpfs は Fargate の制限ではない（2026-01-06 から対応）。製品の方針として別の文言で拒む
        assertThat(validator).contains("must not use linuxParameters.tmpfs: this product mounts bind volumes")
                .doesNotContain("@('tmpfs'").doesNotContain("Fargate has no tmpfs");
    }

    // ---- 検査そのものが範囲の外を拾うこと

    @Test
    void 検査はECSの上下限の外を拾い境界の値は通す() throws IOException {
        for (String name : List.of("ses-manager", "clamav")) {
            for (Object[] bad : new Object[][]{{"startPeriod", -1}, {"startPeriod", 301}, {"interval", 4}, {"interval", 301},
                    {"timeout", 1}, {"timeout", 61}, {"retries", 0}, {"retries", 11}}) {
                assertThat(problems(changed(container -> health(container).put((String) bad[0], (int) bad[1]), name)))
                        .as("%s %s=%s", name, bad[0], bad[1]).hasSize(1);
            }
            for (Object[] good : new Object[][]{{"startPeriod", 0}, {"startPeriod", 300}, {"interval", 5}, {"interval", 300},
                    {"timeout", 2}, {"timeout", 60}, {"retries", 1}, {"retries", 10}}) {
                assertThat(problems(changed(container -> health(container).put((String) good[0], (int) good[1]), name)))
                        .as("%s %s=%s", name, good[0], good[1]).isEmpty();
            }
            assertThat(problems(changed(container -> health(container).put("startPeriod", "300"), name))).as("文字列").hasSize(1);
            assertThat(problems(changed(container -> container.put("stopTimeout", 121), name))).hasSize(1);
            assertThat(problems(changed(container -> container.put("stopTimeout", 1), name))).hasSize(1);
            assertThat(problems(changed(container -> container.put("startTimeout", 121), name))).hasSize(1);
        }
    }

    @Test
    void 検査はrestartPolicyの範囲の外とlog_groupの自動作成と製品が使わないtmpfsを拾う() throws IOException {
        for (int bad : new int[]{59, 1801}) {
            assertThat(problems(changed(container -> policy(container).put("restartAttemptPeriod", bad), "clamav")))
                    .as("restartAttemptPeriod=%s", bad).hasSize(1);
        }
        for (int good : new int[]{60, 1800}) {
            assertThat(problems(changed(container -> policy(container).put("restartAttemptPeriod", good), "clamav"))).isEmpty();
        }
        assertThat(problems(changed(container -> {
            ArrayNode codes = policy(container).putArray("ignoredExitCodes");
            IntStream.rangeClosed(1, 51).forEach(codes::add);
        }, "clamav"))).as("ignoredExitCodes は最大 50").hasSize(1);
        assertThat(problems(changed(container -> ((ObjectNode) container.path("logConfiguration").path("options"))
                .put("awslogs-create-group", "true"), "ses-manager"))).hasSize(1);
        assertThat(problems(changed(container -> container.putObject("linuxParameters").putArray("tmpfs").addObject()
                .put("containerPath", "/tmp").put("size", 256), "ses-manager"))).as("bind volume を使う（tmpfs は memory を使う）").hasSize(1);
    }

    @Test
    void Fargateの大きさの組合せはAWSの表と一致する() {
        assertThat(fargateSize(1024, 2048)).isTrue();
        assertThat(fargateSize(1024, 8192)).isTrue();
        assertThat(fargateSize(1024, 9216)).isFalse();
        assertThat(fargateSize(2048, 4096)).isTrue();
        assertThat(fargateSize(2048, 6144)).isTrue();
        assertThat(fargateSize(2048, 16384)).isTrue();
        assertThat(fargateSize(2048, 17408)).isFalse();
        assertThat(fargateSize(2048, 6000)).isFalse();
        assertThat(fargateSize(4096, 7168)).isFalse();
        assertThat(fargateSize(4096, 30720)).isTrue();
        assertThat(fargateSize(8192, 16384)).isTrue();
        assertThat(fargateSize(8192, 18432)).isFalse();
        assertThat(fargateSize(16384, 122880)).isTrue();
        assertThat(fargateSize(32768, 249856)).isTrue();
        assertThat(fargateSize(3072, 6144)).isFalse();
    }

    static List<String> problems(JsonNode taskDefinition) {
        List<String> problems = new ArrayList<>();
        if (!fargateSize(taskDefinition.path("cpu").asInt(), taskDefinition.path("memory").asInt())) {
            problems.add("task の cpu/memory が Fargate の組合せに無い");
        }
        for (JsonNode container : taskDefinition.path("containerDefinitions")) {
            String name = container.path("name").asText();
            JsonNode health = container.path("healthCheck");
            range(problems, name, health, "startPeriod", 0, 300);
            range(problems, name, health, "interval", 5, 300);
            range(problems, name, health, "timeout", 2, 60);
            range(problems, name, health, "retries", 1, 10);
            range(problems, name, container, "stopTimeout", 2, 120);
            range(problems, name, container, "startTimeout", 2, 120);
            range(problems, name, container.path("restartPolicy"), "restartAttemptPeriod", 60, 1800);
            if (container.path("restartPolicy").path("ignoredExitCodes").size() > 50) {
                problems.add(name + " restartPolicy.ignoredExitCodes は最大 50");
            }
            if (!container.path("linuxParameters").path("tmpfs").isEmpty()) {
                problems.add(name + " linuxParameters.tmpfs は使わない（bind volume を使う）");
            }
            if ("true".equalsIgnoreCase(container.path("logConfiguration").path("options").path("awslogs-create-group").asText())) {
                problems.add(name + " は log group を作らない");
            }
        }
        return problems;
    }

    /** 値が無ければ ECS の既定が使われる。整数でない値（文字列を含む）は ECS が拒む。 */
    private static void range(List<String> problems, String name, JsonNode owner, String field, int min, int max) {
        JsonNode value = owner.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return;
        }
        if (!value.isIntegralNumber() || value.asLong() < min || value.asLong() > max) {
            problems.add(name + " " + field + " は " + min + "〜" + max);
        }
    }

    /** AWS の文書の表（task の CPU と memory の有効な組合せ）。 */
    static boolean fargateSize(int cpu, int memory) {
        return switch (cpu) {
            case 256 -> memory == 512 || memory == 1024 || memory == 2048;
            case 512 -> memory >= 1024 && memory <= 4096 && memory % 1024 == 0;
            case 1024 -> memory >= 2048 && memory <= 8192 && memory % 1024 == 0;
            case 2048 -> memory >= 4096 && memory <= 16384 && memory % 1024 == 0;
            case 4096 -> memory >= 8192 && memory <= 30720 && memory % 1024 == 0;
            case 8192 -> memory >= 16384 && memory <= 61440 && memory % 4096 == 0;
            case 16384 -> memory >= 32768 && memory <= 122880 && memory % 8192 == 0;
            case 32768 -> memory == 61440 || memory == 122880 || memory == 249856;
            default -> false;
        };
    }

    private static JsonNode changed(Consumer<ObjectNode> change, String containerName) throws IOException {
        JsonNode taskDefinition = read(PRODUCTION);
        change.accept((ObjectNode) container(taskDefinition, containerName));
        return taskDefinition;
    }

    private static ObjectNode health(ObjectNode container) {
        return (ObjectNode) container.path("healthCheck");
    }

    private static ObjectNode policy(ObjectNode container) {
        return container.withObject("/restartPolicy");
    }

    private static JsonNode container(JsonNode taskDefinition, String name) {
        for (JsonNode container : taskDefinition.path("containerDefinitions")) {
            if (name.equals(container.path("name").asText())) {
                return container;
            }
        }
        throw new AssertionError("container " + name + " が task definition に無い");
    }

    private static JsonNode read(Path path) throws IOException {
        return JSON.readTree(Files.readString(path, StandardCharsets.UTF_8));
    }
}
