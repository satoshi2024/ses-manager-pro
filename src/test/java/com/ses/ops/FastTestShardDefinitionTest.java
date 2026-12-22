package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CI の fast tests の分割（{@code scripts/test-suites/fast-shard-1.txt} と {@code ci.yml} の fast-test の job）が、test を
 * 取りこぼさない形のままであることを確かめる。
 *
 * <p>shard 1 は file の pattern に当たる test class、shard 2 は同じ file を除外に使った残りの全部を走らせる。この形が崩れる
 * （片方だけ別の file にする、shard を足して分け方を決めない等）と、test が黙って走らなくなる。</p>
 */
class FastTestShardDefinitionTest {

    private static final String SHARD_FILE = "scripts/test-suites/fast-shard-1.txt";

    private static final Path CI = Path.of(".github", "workflows", "ci.yml");

    @Test
    void shardの定義のpatternは全て既定の対象に含まれる形である() throws IOException {
        // surefire の既定の includes に含まれない形（*.java 等）を書くと、手元の mvn test が走らせない class まで
        // shard 1 だけが走らせる
        assertThat(patterns()).isNotEmpty()
                .allSatisfy(pattern -> assertThat(pattern).startsWith("com/ses/").endsWith("/**/*Test.java"));
    }

    @Test
    void CIは2つのshardで同じfileを選択と除外に使う() throws IOException {
        Map<String, Object> job = fastTestJob();
        assertThat(map(map(job.get("strategy")).get("matrix"))).isEqualTo(Map.of("shard", List.of(1, 2)));

        String run = steps(job).stream()
                .filter(step -> "Run fast tests".equals(step.get("name")))
                .map(step -> String.valueOf(step.get("run")))
                .findFirst().orElseThrow();
        assertThat(run)
                .contains("1) selection=-Dsurefire.includesFile ;;")
                .contains("2) selection=-Dsurefire.excludesFile ;;")
                .contains("\"${selection}=" + SHARD_FILE + "\"")
                // -Dtest は includes と excludes の両方を無効にする
                .doesNotContain("-Dtest=");
    }

    /**
     * 展開した task definition を書き出す test が走る shard と、upload する shard が一致すること。ずれると
     * {@code if-no-files-found: error} で失敗するか、cloudformation-guard が受け取れない。
     */
    @Test
    void 展開したtask_definitionは書き出すtestが走るshardがuploadする() throws IOException {
        Path writer = Path.of("com/ses/ops/cloudformation/CloudFormationTaskDefinitionTest.java");
        assertThat(Path.of("src/test/java").resolve(writer)).isRegularFile();
        boolean inShard1 = patterns().stream().anyMatch(pattern -> matches(pattern, writer));
        String expected = "matrix.shard == " + (inShard1 ? 1 : 2);

        List<Map<String, Object>> uploads = steps(fastTestJob()).stream()
                .filter(step -> String.valueOf(step.get("name")).startsWith("Upload rendered task definitions"))
                .toList();
        assertThat(uploads).hasSize(2)
                .allSatisfy(step -> assertThat(step).containsEntry("if", expected));
    }

    /** {@code **}{@code /*Test.java} の直前の階層が無い class も当たるように、Ant の形を2つの glob に直して照らす。 */
    private static boolean matches(String pattern, Path source) {
        return List.of(pattern, pattern.replace("/**/", "/")).stream()
                .map(glob -> FileSystems.getDefault().getPathMatcher("glob:" + glob))
                .anyMatch((PathMatcher matcher) -> matcher.matches(source));
    }

    private static List<String> patterns() throws IOException {
        return Files.readAllLines(Path.of(SHARD_FILE), StandardCharsets.UTF_8).stream()
                .map(String::trim)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .toList();
    }

    private static Map<String, Object> fastTestJob() throws IOException {
        Map<String, Object> ci = map(new Yaml().load(Files.readString(CI, StandardCharsets.UTF_8)));
        return map(map(ci.get("jobs")).get("fast-test"));
    }

    private static List<Map<String, Object>> steps(Map<String, Object> job) {
        return ((List<?>) job.get("steps")).stream().map(FastTestShardDefinitionTest::map).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }
}
