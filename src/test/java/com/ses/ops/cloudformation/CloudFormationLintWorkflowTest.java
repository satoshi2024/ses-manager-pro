package com.ses.ops.cloudformation;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static com.ses.ops.cloudformation.CfnTemplate.asList;
import static com.ses.ops.cloudformation.CfnTemplate.asMap;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * CI の job {@code cfn-lint} の形を守る（静的な検査。道具は動かさない）: 入れる道具の版と hash が全て固定されていること、失敗を見逃す書き方が
 * 無いこと、外す規則が理由の comment と一緒に command にだけ書かれていること。
 */
class CloudFormationLintWorkflowTest {

    private static final Path WORKFLOW = Path.of(".github", "workflows", "ci.yml");
    private static final Path REQUIREMENTS = Path.of("scripts", "release", "cfn-lint-requirements.txt");
    private static final Pattern PINNED = Pattern.compile("([a-z0-9]+(?:-[a-z0-9]+)*)==[0-9]+(\\.[0-9]+)+ --hash=sha256:[0-9a-f]{64}");
    private static final String INSTALL = "python -m pip install --require-hashes --only-binary :all: --no-deps -r scripts/release/cfn-lint-requirements.txt";
    private static final String OPTIONS = "options=(--regions ap-northeast-1 --non-zero-exit-code informational)";
    private static final String LINT = "cfn-lint \"${options[@]}\" -- infra/aws/cloudformation/*.yaml";
    /**
     * cfn-lint の規則のうち、外してよい物（template の全体）。{@code Rules} の {@code Fn::Equals} の中の {@code Fn::ValueOf} は、AWS の文書で
     * 認められた書き方だが、cfn-lint 1.60.1 は誤りと数える（E8005 = {@code Fn::Not}、E8006 = {@code Fn::Or} の引数の形）。外して失う検査は
     * {@code CloudFormationTemplateTest} の「条件と規則の関数の引数の形」が行う。足す時は、理由と代わりの試験を書いて、ここにも足す。
     */
    private static final Map<String, List<String>> TEMPLATE_IGNORES = Map.of("10-data", List.of("E8005"),
            "15-hold-journal", List.of("E8005"), "30-app", List.of("E8005", "E8006"));
    /**
     * 外してよい物（resource 1 つだけ）。既定が空の任意の parameter を {@code Ref} する所で、空の時は resource を作らない（W1030 = 既定の値の
     * 形の検査）。{@code CloudFormationTemplateTest} の「既定が空の parameter」が、作る時に空でないことを確かめる。
     */
    private static final Map<String, List<String>> RESOURCE_IGNORES = Map.of("10-data FileSystemFromTrustWriter", List.of("W1030"),
            "10-data FileSystemFromIntegrationTrustWriter", List.of("W1030"));
    /** 規則を 1 つだけ外す。分類の全て（{@code -i W} など）は外せない。 */
    private static final Pattern IGNORE = Pattern.compile("options\\+=\\(-i [EWI][0-9]{4}\\)");

    @Test
    void 入れる道具は全て版とhashを固定し先頭に更新の手順を書く() throws IOException {
        List<String> lines = Files.readAllLines(REQUIREMENTS, StandardCharsets.UTF_8);
        List<String> header = lines.stream().takeWhile(line -> line.startsWith("#")).toList();
        List<String> pinned = lines.subList(header.size(), lines.size());

        assertThat(String.join("\n", header)).contains("更新の手順", "公開から 2 週間以上たった版", "PyPI が公表する値", "製品には入らない");
        // 固定の行のほか（別の入手元・別の file・hash の無い行・範囲の指定・空行）は 1 行も書かない
        assertThat(pinned).isNotEmpty().allMatch(line -> PINNED.matcher(line).matches());
        List<String> names = pinned.stream().map(line -> line.substring(0, line.indexOf("=="))).toList();
        assertThat(names).doesNotHaveDuplicates().isSorted().contains("cfn-lint");
    }

    @Test
    void jobは固定した道具だけを入れ失敗を見逃さない() throws IOException {
        Map<String, Object> job = asMap(jobs().get("cfn-lint"));

        assertThat(job.keySet()).containsExactlyInAnyOrder("name", "runs-on", "timeout-minutes", "permissions", "steps");
        assertThat(job).containsEntry("runs-on", "ubuntu-latest").containsEntry("timeout-minutes", 10)
                .containsEntry("permissions", Map.of("contents", "read"));
        List<Map<String, Object>> steps = asList(job.get("steps")).stream().map(CfnTemplate::asMap).toList();
        // step に書けるのはこれだけ（if・continue-on-error・env・shell・working-directory を書かない）
        assertThat(steps).allMatch(step -> Set.of("name", "uses", "with", "run").containsAll(step.keySet()));
        assertThat(steps).hasSize(5);
        assertThat(steps.get(0)).containsEntry("uses", "actions/checkout@v4").doesNotContainKey("with");
        assertThat(steps.get(1)).containsEntry("uses", "actions/setup-python@v5").containsEntry("with", Map.of("python-version", "3.12"));
        assertThat(steps.get(2)).containsEntry("run", INSTALL);
        assertThat(steps.get(3)).containsEntry("run", "cfn-lint --version");
        assertThat(problems(String.valueOf(steps.get(4).get("run")))).isEmpty();
    }

    @Test
    void 外す規則は理由のcommentと一緒に1つずつだけ書ける() {
        assertThat(problems(OPTIONS + "\n# 理由\noptions+=(-i W3005)\n# 別の理由\noptions+=(-i E3012)\n" + LINT + "\n")).isEmpty();
        for (String body : List.of("options+=(-i W3005)\n", "# \noptions+=(-i W3005)\n", "# 理由\noptions+=(-i W)\n", "# 理由\noptions+=(-i W3005 E3012)\n",
                "# 理由\noptions+=(-i W3005)\noptions+=(-i E3012)\n", "# 理由\noptions+=(--non-zero-exit-code none)\n", "set +e\n",
                "# 理由だけ\n")) {
            assertThat(problems(OPTIONS + "\n" + body + LINT + "\n")).as(body).isNotEmpty();
        }
        assertThat(problems(OPTIONS + "\n" + LINT + " || true\n")).isNotEmpty();
        assertThat(problems(OPTIONS.replace("informational", "error") + "\n" + LINT + "\n")).isNotEmpty();
    }

    /** template に書いた、外す規則の一覧が、上の決めた物とちょうど同じ（足しても減らしても赤になる）。どれにも、すぐ上に理由の comment がある。 */
    @Test
    void templateで外す規則は決めた番号と場所だけで理由のcommentがある() throws IOException {
        Map<String, List<String>> whole = new java.util.TreeMap<>();
        Map<String, List<String>> single = new java.util.TreeMap<>();
        for (CfnTemplate template : CloudFormationTemplateTest.templates()) {
            int written = 0;
            Map<String, Object> metadata = template.section("Metadata");
            assertThat(Set.of("AWS::CloudFormation::Interface", "cfn-lint")).as(template.name()).containsAll(metadata.keySet());
            if (metadata.containsKey("cfn-lint")) {
                written++;
                whole.put(template.name(), ignored(metadata.get("cfn-lint")));
            }
            for (String id : template.resources().keySet()) {
                Object own = template.resource(id).get("Metadata");
                if (own != null) {
                    written++;
                    assertThat(asMap(own).keySet()).as(id).containsExactly("cfn-lint");
                    single.put(template.name() + " " + id, ignored(asMap(own).get("cfn-lint")));
                }
            }
            List<String> lines = template.text().lines().toList();
            int found = 0;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).strip().equals("cfn-lint:")) {
                    found++;
                    assertThat(lines.get(i - 1).strip()).as("%s の %d 行目の理由", template.name(), i + 1).matches("# .*[ぁ-ん].*");
                }
            }
            assertThat(found).as(template.name()).isEqualTo(written);
        }
        assertThat(whole).isEqualTo(TEMPLATE_IGNORES);
        assertThat(single).isEqualTo(RESOURCE_IGNORES);
    }

    private static List<String> ignored(Object setting) {
        assertThat(asMap(setting).keySet()).containsExactly("config");
        Map<String, Object> config = asMap(asMap(setting).get("config"));
        assertThat(config.keySet()).containsExactly("ignore_checks");
        List<String> checks = asList(config.get("ignore_checks")).stream().map(String::valueOf).toList();
        assertThat(checks).allMatch(check -> check.matches("[EW][0-9]{4}"));
        return checks;
    }

    @Test
    void 規則を外す設定fileも検査に入らないtemplateも置かない() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("."))) {
            assertThat(files.map(path -> path.getFileName().toString()).filter(name -> name.startsWith(".cfnlintrc"))).isEmpty();
        }
        // 検査の対象（*.yaml）に入らない template を置かない
        try (Stream<Path> files = Files.walk(Path.of("infra", "aws"))) {
            assertThat(files.filter(Files::isRegularFile).map(path -> path.getFileName().toString()))
                    .containsExactlyInAnyOrder("00-network.yaml", "10-data.yaml", "15-hold-journal.yaml", "20-registry.yaml", "30-app.yaml",
                            "stack-policy-10-data.json", "stack-policy-15-hold-journal.json", "stack-policy-20-registry.json", "README.md");
        }
    }

    @Test
    void 展開したtask_definitionのartifactはやり直しで置き換わる() throws IOException {
        // LOCAL の方式と緊急の入口を開く組は、別の directory と artifact（照合の job が同じ directory へ受け取る）
        Map<String, String> directories = Map.of("cfn-rendered", "target/cloudformation-rendered", "cfn-rendered-login", "target/cloudformation-rendered-login");
        List<Map<String, Object>> downloads = asList(asMap(jobs().get("cloudformation-guard")).get("steps")).stream().map(CfnTemplate::asMap)
                .filter(step -> String.valueOf(step.get("uses")).startsWith("actions/download-artifact@")).toList();
        assertThat(downloads).hasSize(2);
        List<Map<String, Object>> fastTest = asList(asMap(jobs().get("fast-test")).get("steps")).stream().map(CfnTemplate::asMap).toList();
        directories.forEach((name, directory) -> {
            List<Map<String, Object>> uploads = fastTest.stream()
                    .filter(step -> String.valueOf(step.get("uses")).startsWith("actions/upload-artifact@")
                            && name.equals(asMap(step.get("with")).get("name"))).toList();

            assertThat(uploads).as(name).hasSize(1);
            assertThat(asMap(uploads.get(0).get("with"))).containsEntry("overwrite", true).containsEntry("if-no-files-found", "error")
                    .containsEntry("path", directory + "/*.json");
            assertThat(downloads).as(name).anyMatch(step -> asMap(step.get("with")).equals(Map.of("name", name, "path", directory)));
        });
    }

    /** 照合の後に、照合 script の自己試験も行う。どちらの失敗も見逃さない。 */
    @Test
    void 展開した物の照合のjobは自己試験と照合を両方行い失敗を見逃さない() throws IOException {
        Map<String, Object> job = asMap(jobs().get("cloudformation-guard"));
        List<Map<String, Object>> steps = asList(job.get("steps")).stream().map(CfnTemplate::asMap).toList();

        assertThat(job).doesNotContainKeys("continue-on-error", "if", "env").containsEntry("needs", "fast-test");
        assertThat(steps).noneMatch(step -> step.containsKey("continue-on-error") || step.containsKey("if"));
        assertThat(steps.stream().filter(step -> step.containsKey("run")).map(step -> step.get("shell") + " " + String.valueOf(step.get("run")).strip()))
                .containsExactly("powershell ./scripts/release/validate-rendered-task-definitions.ps1\nif ($LASTEXITCODE -ne 0) { exit 1 }",
                        "powershell ./scripts/release/validate-rendered-task-definitions.ps1 -Directory target/cloudformation-rendered-login\nif ($LASTEXITCODE -ne 0) { exit 1 }",
                        "powershell ./scripts/release/test-validate-rendered-task-definitions.ps1\nif ($LASTEXITCODE -ne 0) { exit 1 }");
    }

    /** lint の step の中身が、決めた形（指定 → 理由の comment と外す規則の組が 0 個以上 → 実行）から外れている所。 */
    private static List<String> problems(String script) {
        List<String> lines = script.strip().lines().map(String::strip).toList();
        List<String> found = new ArrayList<>();
        if (!lines.get(0).equals(OPTIONS)) {
            found.add(lines.get(0));
        }
        if (!lines.get(lines.size() - 1).equals(LINT)) {
            found.add(lines.get(lines.size() - 1));
        }
        for (int i = 1; i < lines.size() - 1; i += 2) {
            boolean reason = lines.get(i).matches("# \\S.*");
            if (!reason || i + 1 >= lines.size() - 1 || !IGNORE.matcher(lines.get(i + 1)).matches()) {
                found.add(lines.get(i));
            }
        }
        return found;
    }

    private static Map<String, Object> jobs() throws IOException {
        Map<String, Object> root = asMap(new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(WORKFLOW, StandardCharsets.UTF_8)));
        assertThat(root.keySet()).as("workflow 全体の env・defaults は、cfn-lint の job の shell や pip・cfn-lint の設定も変えてしまう（失敗の見逃しや、"
                + "固定していない物の導入）ため書かない。要る時は、それを使う job の中に書く").doesNotContain("defaults", "env");
        return asMap(root.get("jobs"));
    }
}
