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
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 企業へ渡す納品物を作る workflow（{@code .github/workflows/release.yml}）の形を守る（静的な検査。GitHub・docker には繋がない）。
 * 起動の仕方・権限（書込みなし）・第三者の action の SHA の固定・secret の渡し方（信頼できる context の条件と Environment release）・
 * 署名の前の作り直しの照合・一覧の source code の提供の申し出の値（repository の variables）の渡し方・手順の順・外へ公開しないこと・
 * 納品する image そのものの検査を確かめる。あわせて、
 * release の job が success を求める CI の check の一覧（{@code scripts/release/required-checks.txt}）が {@code ci.yml} の job と過不足なく
 * 一致すること、公開鍵の置き場所に秘密鍵や余計な file が無いこと、DB の表の版を 1 か所から読めること、repo に gitlink が無いことを確かめる。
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
    private static final Set<String> ALLOWED_PERMISSIONS = Set.of("contents", "actions");
    /** secret を参照する job の条件（信頼できる context だけ）。 */
    private static final String TRUSTED_TAG = "github.event_name == 'push' && github.ref_type == 'tag' && startsWith(github.ref_name, 'v')";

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
        assertThat(map(release.get("concurrency"))).as("正式（tag）と試し（手動）は別の列で待つ")
                .containsEntry("group", "release-${{ github.event_name }}").containsEntry("cancel-in-progress", false);

        Map<String, Object> jobs = map(release.get("jobs"));
        assertThat(jobs.keySet()).containsExactly("build", "sign", "trial");
        for (Map.Entry<String, Object> entry : jobs.entrySet()) {
            Map<String, Object> job = map(entry.getValue());
            Map<String, Object> permissions = map(job.get("permissions"));
            assertThat(permissions).as(entry.getKey()).containsEntry("contents", "read");
            assertThat(ALLOWED_PERMISSIONS).as(entry.getKey()).containsAll(permissions.keySet());
            assertThat(permissions.values()).as(entry.getKey()).containsOnly("read");
            assertThat(job).as(entry.getKey()).containsEntry("runs-on", "ubuntu-latest").containsKey("timeout-minutes")
                    .doesNotContainKeys("continue-on-error", "container", "services", "strategy");
            assertThat(job.get("defaults")).as("%s の run は bash -eo pipefail で動かす（pipe の途中の失敗を見落とさない）", entry.getKey())
                    .isEqualTo(Map.of("run", Map.of("shell", "bash")));
        }
        assertThat(map(map(jobs.get("build")).get("permissions"))).as("build の job は CI の実行（Actions の API）を読むだけ")
                .isEqualTo(Map.of("contents", "read", "actions", "read"));
        for (String job : List.of("sign", "trial")) {
            assertThat(map(map(jobs.get(job)).get("permissions"))).as("%s の job は CI の結果を読まない", job).isEqualTo(Map.of("contents", "read"));
            assertThat(map(jobs.get(job))).containsEntry("needs", "build");
        }
        assertThat(text).doesNotContain("write").doesNotContain("pull_request").doesNotContain("workflow_run")
                .doesNotContain("|| true").doesNotContain("continue-on-error").doesNotContain("--allowlist");
        assertThat(text.substring(0, text.indexOf("\nname: release\n"))).as("先頭の説明")
                .contains("検査の無い commit を手動の試しで動かさない").contains("Environment「release」");
    }

    /**
     * secret を参照する job は、信頼できる context（起動の仕方・tag の名前）だけで決めた条件で動き、手動の起動（workflow_dispatch）では
     * 動かない。build の job の出力（trial 等）や入力は条件に使わない。secret は Environment {@code release} の物だけを読む。
     */
    @Test
    void secretを参照するjobは手動の起動で動かずEnvironment_releaseを使う() throws IOException {
        Map<String, Object> jobs = map(load(RELEASE).get("jobs"));
        List<String> secretJobs = new ArrayList<>();
        for (Map.Entry<String, Object> entry : jobs.entrySet()) {
            Map<String, Object> job = map(entry.getValue());
            if (String.valueOf(job).contains("secrets.")) {
                secretJobs.add(entry.getKey());
                String condition = String.valueOf(job.get("if"));
                assertThat(condition).as("%s: secret を参照する job の条件は信頼できる context だけ", entry.getKey()).isEqualTo(TRUSTED_TAG);
                assertThat(condition).as("%s: 手動の起動では動かない", entry.getKey()).contains("github.event_name == 'push'")
                        .doesNotContain("workflow_dispatch").doesNotContain("needs.").doesNotContain("inputs.").doesNotContain("steps.")
                        .doesNotContain("outputs").doesNotContain("||").doesNotContain("!");
                assertThat(job).as("%s: secret は Environment release の物（deployment の規則で v* の tag だけに渡す）", entry.getKey())
                        .containsEntry("environment", "release");
            } else {
                assertThat(job).as("%s: secret を参照しない job は Environment を使わない", entry.getKey()).doesNotContainKey("environment");
            }
        }
        assertThat(secretJobs).as("secret を参照する job は署名の job だけ").containsExactly("sign");
        assertThat(map(jobs.get("trial"))).as("手動の試しの job は手動の起動だけで動く")
                .containsEntry("if", "github.event_name == 'workflow_dispatch'");
        assertThat(map(jobs.get("build"))).as("build の job は両方で動き、secret も Environment も持たない").doesNotContainKeys("if", "environment");

        // 署名の job は tag の commit を checkout し、build の job の出力が tag から決め直した値と一致することを、署名より前に確かめる
        List<Map<String, Object>> sign = steps(jobs.get("sign"));
        assertThat(map(sign.get(0).get("with"))).containsEntry("ref", "${{ github.sha }}");
        int compare = indexOf(sign, step -> map(step.getOrDefault("env", Map.of())).containsKey("BUILD_SHA"));
        int download = indexOf(sign, step -> String.valueOf(step.get("uses")).startsWith("actions/download-artifact@"));
        int signing = indexOf(sign, step -> String.valueOf(step.getOrDefault("env", Map.of())).contains("secrets."));
        assertThat(compare).as("照合は artifact の取得と署名の前").isPositive().isLessThan(download).isLessThan(signing);
        assertThat(map(sign.get(compare).get("env"))).containsEntry("BUILD_SHA", "${{ needs.build.outputs.sha }}")
                .containsEntry("BUILD_VERSION", "${{ needs.build.outputs.version }}").containsEntry("BUILD_TRIAL", "${{ needs.build.outputs.trial }}")
                .containsEntry("REF_SHA", "${{ github.sha }}").containsEntry("REF_NAME", "${{ github.ref_name }}")
                .containsEntry("EVENT_NAME", "${{ github.event_name }}").doesNotContainKeys("INPUT_SHA", "INPUT_VERSION");
        assertThat(String.valueOf(sign.get(compare).get("run"))).contains("bash scripts/release/resolve-release-inputs.sh")
                .contains("check sha \"$BUILD_SHA\" \"$sha\"").contains("check version \"$BUILD_VERSION\" \"$version\"")
                .contains("check trial \"$BUILD_TRIAL\" false").contains("check package \"$BUILD_PACKAGE\" \"$package\"")
                .contains("check 'checkout した commit' \"$(git rev-parse HEAD)\" \"$sha\"").contains("exit 1");
        for (int i = 0; i < sign.size(); i++) {
            if (i != compare) {
                assertThat(String.valueOf(sign.get(i))).as("照合のほかの step は build の出力でなく照合した値を使う: %s", sign.get(i).get("name"))
                        .doesNotContain("needs.build.outputs");
            }
        }

        List<Map<String, Object>> trial = steps(jobs.get("trial"));
        assertThat(map(trial.get(0).get("with"))).containsEntry("ref", "${{ inputs.sha }}");
        Map<String, Object> trialCompare = trial.get(indexOf(trial, step -> map(step.getOrDefault("env", Map.of())).containsKey("BUILD_SHA")));
        assertThat(String.valueOf(trialCompare.get("run"))).contains("check sha \"$BUILD_SHA\" \"$sha\"").contains("check trial \"$BUILD_TRIAL\" true");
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
        int signing = indexOf(sign, step -> String.valueOf(step.getOrDefault("env", Map.of())).contains("secrets."));
        assertThat(signing).as("署名の step").isPositive();
        Map<String, Object> step = sign.get(signing);
        assertThat(step).as("署名するかは job の条件（信頼できる context）で決める").doesNotContainKeys("uses", "if")
                .containsEntry("env", Map.of("RELEASE_SIGNING_KEY", "${{ secrets.RELEASE_SIGNING_KEY }}"));
        assertThat(String.valueOf(step.get("run"))).as("動かすのは repo の署名の script だけ")
                .isEqualTo("bash scripts/release/sign-delivery.sh \"$RUNNER_TEMP/stage/$RELEASE_PACKAGE\"");
        for (Map<String, Object> before : sign.subList(0, signing)) {
            if (before.containsKey("uses")) {
                assertThat(String.valueOf(before.get("uses"))).as("署名の前の action は checkout と artifact の取得だけ: %s", before.get("name"))
                        .matches("actions/(checkout|download-artifact)@[0-9a-f]{40}");
            } else {
                assertThat(String.valueOf(before.get("run"))).as("署名の前に動かすのは、この checkout の道具だけ: %s", before.get("name"))
                        .doesNotContain("mvn").doesNotContain("docker").doesNotContain("pip").doesNotContain("npm").doesNotContain("curl")
                        .doesNotContain("wget").doesNotContain("$RUNNER_TEMP/stage/$RELEASE_PACKAGE/verify-delivery");
            }
        }
        assertThat(commands(sign.subList(0, signing))).as("署名の前に、受け取った一式を作り直して比べ、zip の検査を通す")
                .containsSubsequence("assemble_delivery.py verify-stage --stage \"$RUNNER_TEMP/stage/$RELEASE_PACKAGE\"",
                        "--timestamp \"$RELEASE_TIMESTAMP\" --work \"$RUNNER_TEMP/rebuild\"",
                        "assemble_delivery.py pack --stage \"$RUNNER_TEMP/stage/$RELEASE_PACKAGE\" --out \"$RUNNER_TEMP/unsigned\"",
                        "--before-signing", "inspect_delivery.py \"$RUNNER_TEMP/unsigned/$RELEASE_PACKAGE.zip\"", "--before-signing --forbid \"$OWNER\"")
                .doesNotContain("--trial");
        for (Map<String, Object> other : Stream.concat(build.stream(), steps(jobs.get("trial")).stream()).toList()) {
            assertThat(String.valueOf(other)).as("build（Maven・docker build を動かす）と試しの job は secret を持たない").doesNotContain("secrets.");
        }
    }

    /**
     * 一覧の 4 節の source code の提供の申し出に書く提供元の会社名と宛先（利用者の決定 D8）は、repo に書かず、repository の Actions
     * variables から env で渡す。最初の確かめ（preflight。正式の版だけ値を渡し、JAR と image を作る前に止める）と、一覧を作る step と、
     * 作り直して比べる 2 つの step に同じ形で渡し、run に workflow の式を書かない。
     */
    @Test
    void 申し出の会社名と宛先はrepositoryのvariablesからenvで確かめと一覧を作る所と作り直す所に渡す() throws IOException {
        Map<String, Object> jobs = map(load(RELEASE).get("jobs"));
        String arguments = "--source-offer-provider=\"$SOURCE_OFFER_PROVIDER\" --source-offer-address=\"$SOURCE_OFFER_ADDRESS\"";
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, Object> job : jobs.entrySet()) {
            for (Map<String, Object> step : steps(job.getValue())) {
                String run = String.valueOf(step.getOrDefault("run", ""));
                if (!run.contains("generate_sbom.py") && !run.contains("assemble_delivery.py verify-stage")
                        && !run.contains("assemble_delivery.py preflight")) {
                    continue;
                }
                found.add(job.getKey() + ": " + step.get("name"));
                assertThat(run).as("%s: 値は env から = で繋いで渡し、run に式を書かない", step.get("name")).contains(arguments).doesNotContain("${{");
                assertThat(map(step.get("env"))).as("%s: repository の variables から渡す", step.get("name"))
                        .containsEntry("SOURCE_OFFER_PROVIDER", "${{ vars.SOURCE_OFFER_PROVIDER }}")
                        .containsEntry("SOURCE_OFFER_ADDRESS", "${{ vars.SOURCE_OFFER_ADDRESS }}");
            }
        }
        assertThat(found).as("最初の確かめと一覧を作る build と、作り直して比べる署名・試しの job").containsExactlyInAnyOrder(
                "build: Check the version and the delivery sources", "build: Generate SBOM",
                "sign: Rebuild and inspect the stage before signing", "trial: Rebuild, pack and inspect the trial");
        List<Map<String, Object>> build = steps(jobs.get("build"));
        String preflight = String.valueOf(build.get(indexOf(build, step -> "Check the version and the delivery sources".equals(step.get("name")))).get("run"));
        assertThat(preflight).as("正式の版の preflight だけが値を受け取って確かめる（試しは値なしで通る）")
                .contains("preflight --version \"$RELEASE_VERSION\" \\\n    " + arguments + "\nelse\n")
                .endsWith("preflight --version \"$RELEASE_VERSION\" --trial\nfi\n");
        assertThat(indexOf(build, step -> "Check the version and the delivery sources".equals(step.get("name"))))
                .as("値の確かめは、JDK・Maven の build の前").isLessThan(indexOf(build, step -> "Set up JDK 21".equals(step.get("name"))));
        assertThat(map(jobs.get("build"))).as("build の job に Environment を足さない").doesNotContainKey("environment");
        String text = Files.readString(RELEASE, StandardCharsets.UTF_8);
        assertThat(Pattern.compile("vars\\.").matcher(text).results().count()).as("variables は、申し出の 2 つを 4 つの step で読むだけ").isEqualTo(8);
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
                "bash scripts/release/build-oci-images.sh \"$RELEASE_JAR\"",
                "bash scripts/release/verify-oci-images.sh \"$RELEASE_JAR\" \"$RUNNER_TEMP/images\"",
                "generate_sbom.py --jar \"$RELEASE_JAR\"", "--out \"$RUNNER_TEMP/sbom\" \"${trial[@]}\"",
                "assemble_delivery.py assemble", "| tail -n 1", "uses actions/upload-artifact@");
        String sign = commands(steps(jobs.get("sign")));
        assertThat(sign).containsSubsequence("uses actions/checkout@", "bash scripts/release/resolve-release-inputs.sh", "uses actions/download-artifact@",
                "assemble_delivery.py verify-stage", "inspect_delivery.py", "bash scripts/release/sign-delivery.sh",
                "assemble_delivery.py pack", "inspect_delivery.py", "--forbid \"$OWNER\"",
                "verify-delivery.sh\" --public-key \"$key\" --public-key-sha256 \"$fingerprint\"",
                "sha256sum \"$RELEASE_PACKAGE.zip\"", "uses actions/upload-artifact@")
                .as("署名の job は試しを扱わない").doesNotContain("--allow-unsigned-trial").doesNotContain("--trial");
        String trial = commands(steps(jobs.get("trial")));
        assertThat(trial).containsSubsequence("uses actions/checkout@", "bash scripts/release/resolve-release-inputs.sh", "uses actions/download-artifact@",
                "assemble_delivery.py verify-stage", "--work \"$RUNNER_TEMP/rebuild\" --trial", "assemble_delivery.py pack",
                "inspect_delivery.py", "--trial --forbid \"$OWNER\"", "verify-delivery.sh\" --allow-unsigned-trial",
                "sha256sum \"$RELEASE_PACKAGE.zip\"", "uses actions/upload-artifact@")
                .as("試しの job は署名しない").doesNotContain("sign-delivery.sh").doesNotContain("--public-key").doesNotContain("--before-signing");

        Map<String, Object> stage = upload(jobs.get("build"), "release-stage");
        assertThat(stage).as("署名の前の一式は次の job へ渡すだけ。Environment の承認を 7 日まで待てる").containsEntry("retention-days", 7);
        assertThat(upload(jobs.get("build"), "license-gaps")).containsEntry("retention-days", 30).containsEntry("if-no-files-found", "error");
        Map<String, Object> delivery = upload(jobs.get("sign"), "${{ env.RELEASE_PACKAGE }}");
        assertThat(delivery).as("納品物は、この実行の artifact に 30 日だけ置く").containsEntry("retention-days", 30)
                .containsEntry("if-no-files-found", "error");
        Map<String, Object> trialZip = upload(jobs.get("trial"), "${{ env.RELEASE_PACKAGE }}");
        assertThat(trialZip).as("試しの zip は 7 日だけ置く").containsEntry("retention-days", 7).containsEntry("if-no-files-found", "error");
        Map<String, Object> report = steps(jobs.get("build")).stream()
                .filter(step -> String.valueOf(step.get("with")).contains("license-gaps")).findFirst().orElseThrow();
        assertThat(report).as("SBOM の step で止まった時も、license の報告は残す").containsEntry("if", "success() || steps.sbom.outcome == 'failure'");

        String text = Files.readString(RELEASE, StandardCharsets.UTF_8).toLowerCase();
        for (String publishing : List.of("gh release", "action-gh-release", "upload-release-asset", "releases/", "docker push", "docker login",
                "aws ", "git push", "git tag", "npm publish", "mvn deploy", "deploy-pages", "curl ", "wget ")) {
            assertThat(text).as("外へ出さない: %s", publishing).doesNotContain(publishing);
        }
    }

    /** 納品する image そのもの（OCI layout）を docker に読み込み、既存の image の検査のうち外へ届かなくてよい部分を通す。 */
    @Test
    void 納品するimageそのものを読み込んで既存のimageの検査を通す() throws IOException {
        String verify = Files.readString(Path.of("scripts", "release", "verify-oci-images.sh"), StandardCharsets.UTF_8);
        assertThat(verify.lines().map(String::strip).filter(line -> !line.startsWith("#")).filter(line -> line.contains("docker "))
                .filter(line -> !line.contains("timeout "))).as("docker の呼出しには上限時間を付ける").isEmpty();
        assertThat(verify.lines().map(String::strip).filter(line -> !line.startsWith("#")).filter(line -> line.contains("Loaded image")))
                .as("docker load が出す名前は使わず、layout の digest で引く（runner の名前は引けないことがある）").isEmpty();
        assertThat(verify).contains("oci_layout.write_tar").contains("layout.verify_layers()").contains("docker load -i")
                .contains("layout.manifest[\"config\"][\"digest\"]").contains("for digest in $digests")
                .contains("[ \"$found\" = \"$digest\" ]").contains("linux/amd64")
                .containsSubsequence("load app", "SES_VERIFY_PREBUILT_IMAGE=\"$tag\" bash \"$here/verify-release-image.sh\" \"$jar_file\"",
                        "load migrator", "SES_VERIFY_PREBUILT_IMAGE=\"$tag\" bash \"$here/verify-migrator-image.sh\" \"$jar_file\"",
                        "load clamav", "SES_VERIFY_PREBUILT_IMAGE=\"$tag\" bash \"$here/verify-clamav-image.sh\"")
                .doesNotContain("docker push").doesNotContain("docker pull").doesNotContain("docker build");

        String prebuilt = "prebuilt=\"${SES_VERIFY_PREBUILT_IMAGE:-}\"\nif [ -n \"$prebuilt\" ]; then\n  image=\"$prebuilt\"\n";
        for (String name : List.of("verify-release-image.sh", "verify-migrator-image.sh", "verify-clamav-image.sh")) {
            String script = Files.readString(Path.of("scripts", "release", name), StandardCharsets.UTF_8);
            assertThat(script).as("%s は読み込んだ image を build せずに確かめられる", name).contains(prebuilt)
                    .contains("dk image inspect \"$image\" > /dev/null || fail \"確かめる image が無い: $image\"");
            assertThat(script.indexOf(prebuilt)).as("%s: build の前に分ける", name).isLessThan(script.indexOf("timeout 900 docker build"));
        }
        String migrator = Files.readString(Path.of("scripts", "release", "verify-migrator-image.sh"), StandardCharsets.UTF_8);
        int stop = migrator.indexOf("if [ -n \"$prebuilt\" ]; then\n  echo \"migrator image PASS");
        assertThat(stop).as("移行用の image は、DB の無い条件（2）の後、実 MySQL（3）の前で終わる")
                .isGreaterThan(migrator.indexOf("# ---- 2. DB の無い条件")).isLessThan(migrator.indexOf("# ---- 3. 実 MySQL"))
                .isLessThan(migrator.indexOf("dk network create"));
        String clamav = Files.readString(Path.of("scripts", "release", "verify-clamav-image.sh"), StandardCharsets.UTF_8);
        int skip = clamav.indexOf("if [ -z \"$prebuilt\" ]; then\n  # 2. 空の volume");
        int six = clamav.indexOf("\n# 6. 対照");
        assertThat(skip).as("ClamAV は、配布元に届くことが要る 2〜5 を飛ばす").isPositive().isLessThan(six);
        assertThat(clamav.substring(skip, six)).contains("start first a bridge").contains("start offline a none").endsWith("\nfi\n");
        assertThat(clamav.substring(six)).as("network の無い 6・7 は、どちらでも動かす").contains("--network none")
                .contains("start empty c none").contains("[ses-clamav] WARN main の署名がありません")
                .doesNotContain("$prebuilt\" ]; then\n  # ");
        assertThat(clamav.substring(six)).as("署名の file は大文字と小文字を区別せず、圧縮した形も、VOLUME の 4 つの中も探す")
                .contains("find / /var/lib/clamav /run/clamav /var/log/clamav /tmp -xdev -type f").contains("-iname \"*.cvd\"")
                .contains("-iname \"*.cvd.*\"").doesNotContain("-name \"*.cvd\"").contains("find /var/lib/clamav -mindepth 1");
        int tagOnly = clamav.indexOf("if [ -z \"$prebuilt\" ]; then\n  dk tag \"$base\"");
        assertThat(clamav.substring(clamav.indexOf("expect 'image の VOLUME'"), tagOnly))
                .as("中の clamd の版を license の表の版と照らす（build した image と納品する image の両方で動かす所）")
                .contains("--entrypoint clamd \"$image\" --version").contains("\"$root/scripts/release/image-licenses.json\"")
                .contains("expect 'clamd --version の版（license の表の版と同じ）' \"$clamd_version\" \"$table_version\"");
        assertThat(clamav.indexOf("if [ -z \"$prebuilt\" ]; then\n  dk tag \"$base\"")).as("base の取得と digest の無い base の拒否も飛ばす")
                .isPositive().isLessThan(clamav.indexOf("<64 hex>): ses-clamav-base:tag-only-$id"));
    }

    @Test
    void CIは本物のJARで署名なしの試しの一式を組み立てて検査する() throws IOException {
        String ci = Files.readString(CI, StandardCharsets.UTF_8);
        String job = ci.substring(ci.indexOf("\n  release-artifact-guard:\n"), ci.indexOf("\n  cloudformation-guard:\n"));
        assertThat(job).contains("-Drevision=\"$version\"").contains("bash scripts/release/trial-delivery.sh")
                .contains("mvn -B -q clean package -Prelease -DskipTests -Drevision=\"$version\"")
                .contains("--forbid \"$GITHUB_REPOSITORY_OWNER\"").contains("timeout ");
        String trial = Files.readString(Path.of("scripts", "release", "trial-delivery.sh"), StandardCharsets.UTF_8);
        assertThat(trial).contains("release-artifact-guard.sh").contains("preflight --version \"$version\" --trial")
                .contains("--placeholder app --placeholder migrator --placeholder clamav").contains("inspect_delivery.py")
                .contains("--allow-unsigned-trial").doesNotContain("docker ").doesNotContain("RELEASE_SIGNING_KEY")
                .containsSubsequence("generate_sbom.py", "--trial", "assemble_delivery.py\" assemble", "assemble_delivery.py\" verify-stage",
                        "--work \"$out/vs\" --trial", "assemble_delivery.py\" pack")
                .as("展開した一式の照合の script を Template の形で動かす")
                .contains("command -v pwsh").contains("validate-task-definition.ps1\" -Mode Template -EvidenceRoot")
                .contains("validate-task-definition.ps1\" -Mode Template -TaskDefinitionPath \"$delivered/task-definition.prod.local-login.json\"")
                .contains("for purpose in Application Admin Ops; do")
                .contains("validate-migrator-task-definition.ps1\" -Mode Template -Purpose \"$purpose\"");
        assertThat(Files.readString(Path.of("scripts", "release", "delivery", "README.template.md"), StandardCharsets.UTF_8))
                .as("Template の形で通らない用途と、試しの tag と写し方を企業に書く").contains("`-Purpose JournalAdmin`").contains("`-Mode Actual`")
                .contains("`-trial`").contains("`--allow-unsigned-trial`");
    }

    @Test
    void 署名の鍵の手順はEnvironmentとtagの規則とCIの完了を書く() throws IOException {
        String readme = Files.readString(SIGNING.resolve("README.md"), StandardCharsets.UTF_8);
        assertThat(readme).contains("## 2. 秘密鍵を Environment `release` の secret に登録する").contains("repository secret には置きません")
                .contains("Name pattern\n   を `v*`").contains("gh secret set RELEASE_SIGNING_KEY --env release")
                .contains("Required reviewers").contains("workflow は、reviewer が居ても居なくても同じように動きます")
                .contains("New tag ruleset").contains("Restrict creations").contains("Bypass list")
                .contains("10 個の check").contains("re-run").contains("検査の無い commit を手動の試しで動かさない")
                .doesNotContain("New repository secret");
        assertThat(readme).as("申し出の会社名と宛先は、repository の variables に入れる（利用者の決定 D8）")
                .contains("### 2.4 source code の提供の申し出の会社名と宛先を設定する（repository の variables）")
                .contains("Settings → Secrets and variables → Actions → Variables").contains("`SOURCE_OFFER_PROVIDER`")
                .contains("`SOURCE_OFFER_ADDRESS`").contains("Environment の variables にはしません").contains("### 2.5 tag を打つ");
        long checks = Files.readAllLines(REQUIRED_CHECKS, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank() && !line.startsWith("#")).count();
        assertThat(checks).as("手順書の「10 個の check」と required-checks.txt の数").isEqualTo(10);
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

    @Test
    void repoにgitlinkを置かずreleaseのcheckoutを止めない() throws Exception {
        // release.yml の checkout は persist-credentials: false なので、checkout の step の中で submodule を走査して認証を外す。
        // .gitmodules に URL の無い gitlink（mode 160000）があると、そこで git が exit 128 になり、納品物を作る前に止まる
        // （2026-12-07 の手動の試し。.agents/skills/ の下の path が gitlink として入っていた）。ci.yml の checkout は同じ走査を
        // job の後片付けでするので、失敗が警告になるだけで CI は気付かない。release の checkout の設定は変えず、gitlink を置かない。
        Path listed = Files.createTempFile("git-ls-files", ".txt");
        try {
            Process git = new ProcessBuilder("git", "ls-files", "--stage").redirectErrorStream(true)
                    .redirectOutput(listed.toFile()).start();
            if (!git.waitFor(30, TimeUnit.SECONDS)) {
                git.destroyForcibly();
                throw new AssertionError("git ls-files が 30 秒で終わらない");
            }
            String out = Files.readString(listed, StandardCharsets.UTF_8);
            assertThat(git.exitValue()).as(out).isZero();
            assertThat(out.lines().filter(line -> line.startsWith("160000 ")).toList()).as("gitlink（submodule）を repo に置かない").isEmpty();
        } finally {
            Files.deleteIfExists(listed);
        }
    }

    @Test
    void releaseのcheckoutは資格情報を残さずsubmoduleを取らない() throws IOException {
        // 署名の job は secret を持つので、checkout の資格情報を .git/config に残さない（どの job も同じ設定にそろえる）。
        Map<String, Object> jobs = map(load(RELEASE).get("jobs"));
        assertThat(jobs).isNotEmpty();
        for (Map.Entry<String, Object> job : jobs.entrySet()) {
            List<Map<String, Object>> checkouts = steps(job.getValue()).stream()
                    .filter(step -> String.valueOf(step.get("uses")).startsWith("actions/checkout@")).toList();
            assertThat(checkouts).as("%s の checkout は 1 つ", job.getKey()).hasSize(1);
            assertThat(map(checkouts.get(0).get("with"))).as("%s の checkout は資格情報を残さず submodule を取らない", job.getKey())
                    .containsEntry("persist-credentials", false).doesNotContainKey("submodules");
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

    private static int indexOf(List<Map<String, Object>> steps, java.util.function.Predicate<Map<String, Object>> matches) {
        for (int i = 0; i < steps.size(); i++) {
            if (matches.test(steps.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /** job の upload-artifact の with（name で選ぶ。1 つだけ）。 */
    private static Map<String, Object> upload(Object job, String name) {
        List<Map<String, Object>> found = steps(job).stream().filter(step -> String.valueOf(step.get("uses")).startsWith("actions/upload-artifact@"))
                .map(step -> map(step.get("with"))).filter(with -> name.equals(with.get("name"))).toList();
        assertThat(found).as("upload %s", name).hasSize(1);
        return found.get(0);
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
