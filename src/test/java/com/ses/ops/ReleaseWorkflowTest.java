package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企業へ渡す納品物を作る workflow（{@code .github/workflows/release.yml}）の形を守る（静的な検査。GitHub・docker には繋がない）。
 * 起動の仕方・権限（書込みなし）・第三者の action の SHA の固定・secret の渡し方・手順の順・外へ公開しないことを確かめる。あわせて、
 * release の job が success を求める CI の check の一覧（{@code scripts/release/required-checks.txt}）が {@code ci.yml} の job と過不足なく
 * 一致すること、公開鍵の置き場所に秘密鍵や余計な file が無いこと、DB の表の版を 1 か所から読めることを確かめる。
 * 道具そのものの動きは {@link DeliveryToolScriptTest} が確かめる。
 */
class ReleaseWorkflowTest {

    private static final Path RELEASE = Path.of(".github", "workflows", "release.yml");
    private static final Path CI = Path.of(".github", "workflows", "ci.yml");
    private static final Path REQUIRED_CHECKS = Path.of("scripts", "release", "required-checks.txt");
    private static final Path SIGNING = Path.of("scripts", "release", "signing");
    private static final Path LATEST_MIGRATION = Path.of("src", "test", "java", "com", "ses", "migration", "LatestMigrationVersion.java");
    /** {@code assemble_delivery.py} の {@code expected_schema()} と同じ読み方。 */
    private static final Pattern LATEST = Pattern.compile("^\\s*static final String LATEST = \"([0-9]+(?:\\.[0-9]+)*)\";\\s*$", Pattern.MULTILINE);
    /** release.yml の action: commit の SHA（40 桁）で固定し、後ろにその SHA の tag を書く。 */
    private static final Pattern PINNED_USE = Pattern.compile("^ +(?:- )?uses: ([a-z0-9-]+/[a-z0-9-]+)@([0-9a-f]{40}) # (v[0-9]+)\\.[0-9]+\\.[0-9]+$");
    private static final Pattern CI_USE = Pattern.compile("^ +(?:- )?uses: ([a-z0-9-]+/[a-z0-9-]+)@(v[0-9]+)$");
    private static final Pattern MATRIX = Pattern.compile("\\$\\{\\{ matrix\\.([a-z]+) }}");
    private static final Set<String> ALLOWED_PERMISSIONS = Set.of("contents", "checks");

    @Test
    void 必須のcheckの一覧はci_ymlの全てのjobの名前とmatrixを展開して一致する() throws IOException {
        Map<String, Object> ci = load(CI);
        Map<String, Object> triggers = map(on(ci));
        assertThat(map(triggers.get("push")).get("branches")).as("tag の commit（main）で CI が動く").isEqualTo(List.of("main"));

        List<String> expected = new ArrayList<>();
        for (Map.Entry<String, Object> entry : map(ci.get("jobs")).entrySet()) {
            Map<String, Object> job = map(entry.getValue());
            String name = job.containsKey("name") ? String.valueOf(job.get("name")) : entry.getKey();
            Matcher matrix = MATRIX.matcher(name);
            if (matrix.find()) {
                Object values = map(map(job.get("strategy")).get("matrix")).get(matrix.group(1));
                for (Object value : list(values)) {
                    expected.add(name.replace(matrix.group(), String.valueOf(value)));
                }
            } else {
                expected.add(name);
            }
        }
        List<String> required = Files.readAllLines(REQUIRED_CHECKS, StandardCharsets.UTF_8).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("#")).toList();

        assertThat(required).as("ci.yml の job を足した・名前を変えた時は required-checks.txt も直す（release の job が見落とさないように）")
                .doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(expected);
        assertThat(String.join("\n", required)).doesNotContain("${{");
    }

    @Test
    void releaseはtagと手動だけで動き書込みの権限を持たない() throws IOException {
        Map<String, Object> release = load(RELEASE);
        String text = Files.readString(RELEASE, StandardCharsets.UTF_8);

        assertThat(new ArrayList<Object>(release.keySet())).as("workflow 全体の env・defaults は全ての step を変えるため書かない")
                .containsExactlyInAnyOrder("name", true, "permissions", "concurrency", "jobs");
        Map<String, Object> triggers = map(on(release));
        assertThat(triggers.keySet()).containsExactlyInAnyOrder("push", "workflow_dispatch");
        assertThat(map(triggers.get("push"))).as("v* の tag だけ（branch の push・path では動かない）").isEqualTo(Map.of("tags", List.of("v*")));
        Map<String, Object> inputs = map(map(triggers.get("workflow_dispatch")).get("inputs"));
        assertThat(inputs.keySet()).containsExactlyInAnyOrder("sha", "version");
        for (Object input : inputs.values()) {
            assertThat(map(input)).containsEntry("required", true).containsEntry("type", "string");
        }
        assertThat(release.get("permissions")).isEqualTo(Map.of("contents", "read"));
        assertThat(map(release.get("concurrency"))).containsEntry("group", "release").containsEntry("cancel-in-progress", false);

        Map<String, Object> jobs = map(release.get("jobs"));
        assertThat(jobs.keySet()).containsExactly("build", "sign");
        for (Map.Entry<String, Object> entry : jobs.entrySet()) {
            Map<String, Object> job = map(entry.getValue());
            Map<String, Object> permissions = map(job.get("permissions"));
            assertThat(permissions).as(entry.getKey()).containsEntry("contents", "read");
            assertThat(ALLOWED_PERMISSIONS).as(entry.getKey()).containsAll(permissions.keySet());
            assertThat(permissions.values()).as(entry.getKey()).containsOnly("read");
            assertThat(job).as(entry.getKey()).containsEntry("runs-on", "ubuntu-latest").containsKey("timeout-minutes")
                    .doesNotContainKeys("continue-on-error", "container", "services", "strategy");
        }
        assertThat(map(map(jobs.get("sign")).get("permissions"))).as("署名の job は CI の結果を読まない").isEqualTo(Map.of("contents", "read"));
        assertThat(map(jobs.get("sign"))).containsEntry("needs", "build");
        assertThat(text).doesNotContain("write").doesNotContain("pull_request").doesNotContain("workflow_run")
                .doesNotContain("|| true").doesNotContain("continue-on-error").doesNotContain("--allowlist");
    }

    @Test
    void actionはci_ymlで使っている物だけをcommitのSHAで固定する() throws IOException {
        Map<String, String> ciActions = new HashMap<>();
        for (String line : Files.readAllLines(CI, StandardCharsets.UTF_8)) {
            Matcher use = CI_USE.matcher(line);
            if (use.matches()) {
                ciActions.put(use.group(1), use.group(2));
            }
        }
        Map<String, String> shas = new HashMap<>();
        List<String> uses = Files.readAllLines(RELEASE, StandardCharsets.UTF_8).stream().filter(line -> line.contains("uses:")).toList();

        assertThat(uses).isNotEmpty();
        for (String line : uses) {
            Matcher use = PINNED_USE.matcher(line);
            assertThat(use.matches()).as("commit の SHA で固定し、その tag を後ろに書く: %s", line).isTrue();
            assertThat(ciActions).as("新しい第三者の action を使わない: %s", line).containsKey(use.group(1));
            assertThat(use.group(3)).as("ci.yml と同じ major の版: %s", line).isEqualTo(ciActions.get(use.group(1)));
            assertThat(shas.putIfAbsent(use.group(1), use.group(2)) == null || shas.get(use.group(1)).equals(use.group(2)))
                    .as("同じ action は同じ SHA: %s", line).isTrue();
        }
        assertThat(shas.keySet()).containsExactlyInAnyOrder("actions/checkout", "actions/setup-java", "actions/upload-artifact",
                "actions/download-artifact");
        for (Map<String, Object> step : steps()) {
            if (String.valueOf(step.get("uses")).startsWith("actions/checkout@")) {
                assertThat(map(step.get("with"))).as("checkout の token を後の step に残さない").containsEntry("persist-credentials", false);
            }
            if (String.valueOf(step.get("uses")).startsWith("actions/setup-java@")) {
                assertThat(map(step.get("with"))).as("他の branch が作った cache を使わない").doesNotContainKey("cache");
            }
        }
    }

    @Test
    void runの中にworkflowの式を書かずsecretは署名のstepだけに渡す() throws IOException {
        String text = Files.readString(RELEASE, StandardCharsets.UTF_8);
        for (Map<String, Object> step : steps()) {
            assertThat(String.valueOf(step.getOrDefault("run", ""))).as("値は env で渡す: %s", step.get("name")).doesNotContain("${{");
            assertThat(step).as("%s", step.get("name")).doesNotContainKeys("continue-on-error", "shell", "working-directory");
        }
        assertThat(Pattern.compile("secrets\\.").matcher(text).results().count()).as("secret を使う所は 1 つ").isEqualTo(1);
        assertThat(text).doesNotContain("secrets: inherit");
        assertThat(Pattern.compile("github\\.token").matcher(text).results().count()).isEqualTo(1);

        Map<String, Object> jobs = map(load(RELEASE).get("jobs"));
        for (Map.Entry<String, Object> entry : jobs.entrySet()) {
            assertThat(String.valueOf(map(entry.getValue()).getOrDefault("env", Map.of()))).as("job の env に secret を置かない: %s", entry.getKey())
                    .doesNotContain("secrets.").doesNotContain("token");
        }
        List<Map<String, Object>> build = steps(jobs.get("build"));
        Map<String, Object> ciCheck = build.stream().filter(step -> map(step.getOrDefault("env", Map.of())).containsKey("GH_TOKEN")).findFirst().orElseThrow();
        assertThat(map(ciCheck.get("env"))).containsEntry("GH_TOKEN", "${{ github.token }}");
        assertThat(String.valueOf(ciCheck.get("run"))).as("token は CI の check を読む script だけに渡す").contains("bash scripts/release/require-ci-success.sh")
                .doesNotContain("mvn").doesNotContain("docker");

        List<Map<String, Object>> sign = steps(jobs.get("sign"));
        int signing = -1;
        for (int i = 0; i < sign.size(); i++) {
            if (String.valueOf(sign.get(i).getOrDefault("env", Map.of())).contains("secrets.")) {
                signing = i;
            }
        }
        assertThat(signing).as("署名の step").isPositive();
        Map<String, Object> step = sign.get(signing);
        assertThat(step).containsEntry("if", "needs.build.outputs.trial == 'false'").doesNotContainKey("uses")
                .containsEntry("env", Map.of("RELEASE_SIGNING_KEY", "${{ secrets.RELEASE_SIGNING_KEY }}"));
        assertThat(String.valueOf(step.get("run"))).as("動かすのは repo の署名の script だけ")
                .isEqualTo("bash scripts/release/sign-delivery.sh \"$RUNNER_TEMP/stage/$RELEASE_PACKAGE\"");
        for (Map<String, Object> before : sign.subList(0, signing)) {
            assertThat(String.valueOf(before.get("uses"))).as("署名の前に動かすのは checkout と artifact の取得だけ: %s", before.get("name"))
                    .matches("actions/(checkout|download-artifact)@[0-9a-f]{40}");
        }
        for (Map<String, Object> other : build) {
            assertThat(String.valueOf(other)).as("build の job（Maven・docker build を動かす）は secret を持たない").doesNotContain("secrets.");
        }
    }

    @Test
    void 手順はCIの確認から署名と保存までの順で外へ公開しない() throws IOException {
        Map<String, Object> jobs = map(load(RELEASE).get("jobs"));
        String build = commands(steps(jobs.get("build")));
        assertThat(build).containsSubsequence("bash scripts/release/resolve-release-inputs.sh", "git rev-parse HEAD",
                "bash scripts/release/require-ci-success.sh \"$REPOSITORY\" \"$RELEASE_SHA\" --on-main",
                "assemble_delivery.py preflight --version \"$RELEASE_VERSION\"",
                "mvn -B clean package -Prelease -DskipTests -Drevision=\"$RELEASE_VERSION\" -Drelease.commit=\"$RELEASE_COMMIT\"",
                "bash scripts/release/release-artifact-guard.sh \"$RELEASE_JAR\" --commit \"$RELEASE_COMMIT\"",
                "bash scripts/release/build-oci-images.sh \"$RELEASE_JAR\"", "generate_sbom.py --jar \"$RELEASE_JAR\"",
                "assemble_delivery.py assemble", "uses actions/upload-artifact@");
        String sign = commands(steps(jobs.get("sign")));
        assertThat(sign).containsSubsequence("uses actions/download-artifact@", "bash scripts/release/sign-delivery.sh",
                "assemble_delivery.py pack", "inspect_delivery.py", "--forbid \"$OWNER\"",
                "verify-delivery.sh\" --public-key \"$key\" --public-key-sha256 \"$fingerprint\"", "verify-delivery.sh\" --allow-unsigned-trial",
                "sha256sum \"$RELEASE_PACKAGE.zip\"", "uses actions/upload-artifact@");

        List<Map<String, Object>> uploads = Stream.concat(steps(jobs.get("build")).stream(), steps(jobs.get("sign")).stream())
                .filter(step -> String.valueOf(step.get("uses")).startsWith("actions/upload-artifact@")).toList();
        Map<String, Object> delivery = map(uploads.get(uploads.size() - 1).get("with"));
        assertThat(delivery).as("納品物は、この実行の artifact に 30 日だけ置く").containsEntry("retention-days", 30)
                .containsEntry("name", "${{ needs.build.outputs.package }}").containsEntry("if-no-files-found", "error");
        Map<String, Object> stage = map(uploads.get(0).get("with"));
        assertThat(stage).as("署名の前の一式は署名の job へ渡すだけ").containsEntry("name", "release-stage").containsEntry("retention-days", 1);

        String text = Files.readString(RELEASE, StandardCharsets.UTF_8).toLowerCase();
        for (String publishing : List.of("gh release", "action-gh-release", "upload-release-asset", "releases/", "docker push", "docker login",
                "aws ", "git push", "git tag", "npm publish", "mvn deploy", "deploy-pages", "curl ", "wget ")) {
            assertThat(text).as("外へ出さない: %s", publishing).doesNotContain(publishing);
        }
    }

    @Test
    void CIは本物のJARで署名なしの試しの一式を組み立てて検査する() throws IOException {
        String ci = Files.readString(CI, StandardCharsets.UTF_8);
        String job = ci.substring(ci.indexOf("\n  release-artifact-guard:\n"), ci.indexOf("\n  cloudformation-guard:\n"));
        assertThat(job).contains("-Drevision=\"$version\"").contains("bash scripts/release/trial-delivery.sh")
                .contains("--forbid \"$GITHUB_REPOSITORY_OWNER\"").contains("timeout ");
        String trial = Files.readString(Path.of("scripts", "release", "trial-delivery.sh"), StandardCharsets.UTF_8);
        assertThat(trial).contains("release-artifact-guard.sh").contains("preflight --version \"$version\" --trial")
                .contains("--placeholder app --placeholder migrator --placeholder clamav").contains("inspect_delivery.py")
                .contains("--allow-unsigned-trial").doesNotContain("docker ").doesNotContain("RELEASE_SIGNING_KEY");
    }

    @Test
    void DBの表の版はLatestMigrationVersionの1か所から読める() throws Exception {
        Matcher latest = LATEST.matcher(Files.readString(LATEST_MIGRATION, StandardCharsets.UTF_8));
        assertThat(latest.find()).as("assemble_delivery.py が読む形（static final String LATEST = \"…\";）").isTrue();
        String parsed = latest.group(1);
        assertThat(latest.find()).as("1 つだけ").isFalse();
        Field field = Class.forName("com.ses.migration.LatestMigrationVersion").getDeclaredField("LATEST");
        field.setAccessible(true);
        assertThat(parsed).isEqualTo(field.get(null));
        assertThat(Files.readString(Path.of("scripts", "release", "assemble_delivery.py"), StandardCharsets.UTF_8))
                .contains("LATEST_MIGRATION = \"src/test/java/com/ses/migration/LatestMigrationVersion.java\"");
    }

    @Test
    void 公開鍵の置き場所にはREADMEと公開鍵のほかを置かず秘密鍵をrepoに置かない() throws IOException {
        Set<String> names;
        try (Stream<Path> files = Files.list(SIGNING)) {
            names = files.map(path -> path.getFileName().toString()).collect(Collectors.toCollection(LinkedHashSet::new));
        }
        assertThat(names).contains("README.md");
        assertThat(Set.of("README.md", "release-signing-public-key.txt")).containsAll(names);
        Path key = SIGNING.resolve("release-signing-public-key.txt");
        if (Files.exists(key)) {
            String pem = Files.readString(key, StandardCharsets.US_ASCII);
            assertThat(pem).doesNotContain("PRIVATE").matches("-----BEGIN PUBLIC KEY-----\\n[A-Za-z0-9+/=]{60}\\n-----END PUBLIC KEY-----\\n");
            byte[] der = Base64.getDecoder().decode(pem.split("\n")[1]);
            assertThat(der).as("Ed25519 の公開鍵（44 byte の SubjectPublicKeyInfo）").hasSize(44)
                    .startsWith(HexFormat.of().parseHex("302a300506032b6570032100"));
        }
        assertThat(Files.readString(Path.of("scripts", "release", "sign-delivery.sh"), StandardCharsets.UTF_8))
                .contains("signing/release-signing-public-key.txt");

        Pattern privateKey = Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----\\s*[A-Za-z0-9+/=]{16,}");
        for (Path root : List.of(Path.of("scripts"), Path.of(".github"), Path.of("infra"), Path.of("ops"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String body = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                    assertThat(privateKey.matcher(body).find()).as("秘密鍵を repo に置かない: %s", file).isFalse();
                }
            }
        }
    }

    private static List<Map<String, Object>> steps() throws IOException {
        List<Map<String, Object>> all = new ArrayList<>();
        for (Object job : map(load(RELEASE).get("jobs")).values()) {
            all.addAll(steps(job));
        }
        return all;
    }

    private static List<Map<String, Object>> steps(Object job) {
        return list(map(job).get("steps")).stream().map(ReleaseWorkflowTest::map).toList();
    }

    /** step の run と uses を順に 1 つの文にする（順の照合のため）。 */
    private static String commands(List<Map<String, Object>> steps) {
        return steps.stream().map(step -> step.containsKey("uses") ? "uses " + step.get("uses") : String.valueOf(step.get("run")))
                .collect(Collectors.joining("\n"));
    }

    /** YAML 1.1 では on が真偽の true として読まれる。 */
    private static Object on(Map<String, Object> workflow) {
        return workflow.containsKey(true) ? workflow.get(true) : workflow.get("on");
    }

    private static Map<String, Object> load(Path path) throws IOException {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return map(new Yaml(new SafeConstructor(options)).load(Files.readString(path, StandardCharsets.UTF_8)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value) {
        assertThat(value).isInstanceOf(List.class);
        return (List<Object>) value;
    }
}
