package com.ses.ops;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 納品する JAR（{@code mvn -Prelease package}）の作り方の静的検査（ENT-AWS-P01）。JAR の中身そのものは CI の
 * {@code release-artifact-guard}（{@code scripts/release/release-artifact-guard.sh}）が開いて確かめる。
 */
class ReleaseBuildConfigurationTest {

    private static final Path GUARD = Path.of("scripts", "release", "release-artifact-guard.sh");
    private static final Path GUARD_TEST = Path.of("scripts", "release", "release-artifact-guard-test.sh");
    private static final Path IMAGE_TEST = Path.of("scripts", "release", "verify-release-image.sh");
    private static final Path MIGRATOR_IMAGE_TEST = Path.of("scripts", "release", "verify-migrator-image.sh");
    private static final Path CLAMAV_IMAGE_TEST = Path.of("scripts", "release", "verify-clamav-image.sh");
    private static final Path ENTRYPOINT_TEST = Path.of("scripts", "release", "clamav-entrypoint-test.sh");
    private static final Path CLAMAV_WORKFLOW = Path.of(".github", "workflows", "clamav-image.yml");
    private static final Path ALLOWLIST = Path.of("scripts", "release", "release-artifact-allowlist.txt");
    private static final List<String> EXISTING_JOBS =
            List.of("fast-test", "mysql-test", "performance-test", "browser-test", "backup-integration");

    @Test
    void release_profileは開発用の資産を外し識別の印とcommitをMANIFESTに書く() throws Exception {
        Element jar = plugin(releaseBuild(), "maven-jar-plugin");
        Element configuration = child(jar, "configuration");

        assertThat(texts(child(configuration, "excludes"), "exclude"))
                .containsExactlyInAnyOrder("db/migration-dev/**", "application-dev.yml");
        Element archive = child(configuration, "archive");
        assertThat(child(archive, "addMavenDescriptor").getTextContent().strip()).isEqualTo("false");
        Element entries = child(archive, "manifestEntries");
        assertThat(child(entries, "SES-Release-Artifact").getTextContent().strip()).isEqualTo("true");
        assertThat(child(entries, "SES-Product-Version").getTextContent().strip()).isEqualTo("${project.version}");
        assertThat(child(entries, "SES-Product-Commit").getTextContent().strip()).isEqualTo("${release.commit}");
        assertThat(property("release.commit")).as("git が無くても build できる既定").isEqualTo("unknown");
    }

    /** H2 は試験と開発だけで使う。release の JAR からは外し、既定の除外（lombok）も残す。 */
    @Test
    void release_profileはH2を外し既定の除外に足す() throws Exception {
        Element excludes = child(child(plugin(releaseBuild(), "spring-boot-maven-plugin"), "configuration"), "excludes");

        assertThat(excludes.getAttribute("combine.children")).as("既定の除外（lombok）を消さずに足す").isEqualTo("append");
        assertThat(children(excludes, "exclude").stream().map(e -> text(e, "groupId") + ":" + text(e, "artifactId")))
                .containsExactly("com.h2database:h2");
    }

    /** 本番の code は H2 の class を参照しない（release の JAR から H2 を外せる根拠の1つ）。 */
    @Test
    void 本番のclassと設定はH2を参照しない() throws IOException {
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> paths = Files.walk(Path.of("target", "classes"))) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".class")).toList()) {
                scanned++;
                String bytes = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                if (bytes.contains("org/h2/") || bytes.contains("org.h2.") || bytes.contains("jdbc:h2")) {
                    offenders.add(file.toString());
                }
            }
        }
        for (String name : List.of("application.yml", "application-prod.yml")) {
            String text = Files.readString(Path.of("src", "main", "resources", name), StandardCharsets.UTF_8);
            if (text.contains("org.h2.") || text.contains("jdbc:h2")) {
                offenders.add(name);
            }
        }
        assertThat(scanned).as("target/classes を読めていること").isGreaterThan(100);
        assertThat(offenders).isEmpty();
    }

    /** 既定（開発・試験・CI の既存の job）の package は変えない。版は {@code -Drevision} で上書きできるが、既定は変えない。 */
    @Test
    void release_profileは明示した時だけ効き版の既定は変えない() throws Exception {
        Element release = releaseProfile();

        assertThat(child(release, "activation")).as("自動では有効にしない").isNull();
        assertThat(text(project(), "version")).isEqualTo("${revision}");
        assertThat(property("revision")).isEqualTo("1.0.0-SNAPSHOT");
        Element defaultBuild = child(project(), "build");
        assertThat(plugin(defaultBuild, "maven-jar-plugin")).as("既定の JAR の作り方は変えない").isNull();
        assertThat(child(defaultBuild, "finalName")).as("既定の JAR の名前は変えない").isNull();
        assertThat(text(child(release, "build"), "finalName")).as("既定の package の JAR と名前で区別する")
                .isEqualTo("${project.artifactId}-${project.version}-release");
        assertThat(text(child(release, "properties"), "project.build.outputTimestamp")).as("JAR の中の時刻を固定する")
                .matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z");
        assertThat(property("project.build.outputTimestamp")).as("既定の package には付けない").isNull();
    }

    /** {@code COPY} の対象を app の JAR と RDS の証明書の束だけに絞る。context に入れるのもその2つだけ。 */
    @Test
    void imageに入るのはreleaseのJARとRDSの証明書だけ() throws Exception {
        String dockerfile = Files.readString(Path.of("Dockerfile"), StandardCharsets.UTF_8);
        for (String target : List.of("app", "migrator")) {
            List<String> stage = ContainerWritablePathTest.stage(dockerfile, target);
            assertThat(stage.stream().filter(line -> line.startsWith("COPY ") || line.startsWith("ADD "))).as(target)
                    .containsExactly("COPY target/${APP_JAR} /app/app.jar", "COPY --from=rds-ca /work/rds-ca.p12 /app/rds-ca/rds-ca.p12");
            assertThat(stage).as(target).contains("ARG APP_JAR=ses-manager-pro-" + property("revision") + "-release.jar");
        }
        assertThat(ContainerWritablePathTest.instructions(dockerfile).stream()
                .filter(line -> line.startsWith("COPY ") || line.startsWith("ADD "))).as("段の外に COPY を置かない").hasSize(5);
        assertThat(ContainerWritablePathTest.stage(dockerfile, "rds-ca").stream()
                .filter(line -> line.startsWith("COPY ") || line.startsWith("ADD "))).as("証明書の束だけ")
                .containsExactly("COPY infra/rds-ca/global-bundle.pem /work/global-bundle.pem");

        List<String> ignore = Files.readString(Path.of(".dockerignore"), StandardCharsets.UTF_8).lines()
                .map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        assertThat(ignore.get(0)).as("既定は全て除く（許可する file だけを足す）").isEqualTo("*");
        assertThat(ignore.stream().filter(line -> line.startsWith("!")))
                .containsExactly("!target/ses-manager-pro-*-release.jar", "!infra/rds-ca/global-bundle.pem");
        assertThat(ignore).as("verify-offline-sim.ps1 が確かめる名前と、repackage 前の JAR の除外")
                .contains(".git", ".kiro", "target/*.jar.original");

        assertThat(Files.readString(Path.of("infra", "ecs", "build-image.ps1"), StandardCharsets.UTF_8))
                .as("image に入れる JAR は release の JAR で、印を確かめ、dirty な worktree では作らない")
                .contains("-Prelease").contains("-Drelease.commit=").contains("'ses-manager-pro-*-release.jar'")
                .contains("assert-release-jar.ps1").contains("git status --porcelain").contains("worktreeDirty")
                .as("JAR の時刻は固定なので、時刻で選ばない").doesNotContain("LastWriteTime").contains("more than one release JAR");
    }

    @Test
    void CIはreleaseのJARを開いて確かめ既存のjobを残す() throws Exception {
        String workflow = Files.readString(Path.of(".github", "workflows", "ci.yml"), StandardCharsets.UTF_8);

        for (String job : EXISTING_JOBS) {
            assertThat(workflow).contains("\n  " + job + ":\n");
        }
        String job = job(workflow, "release-artifact-guard");
        assertThat(job).contains("actions/checkout@v4").contains("actions/setup-java@v4").contains("java-version: '21'")
                .contains("ses-manager-pro-" + property("revision") + "-release.jar")
                .contains("cache: maven").contains("mvn -B clean package -Prelease -DskipTests")
                .contains("bash scripts/release/release-artifact-guard-test.sh")
                .contains("bash scripts/release/release-artifact-guard.sh")
                .contains("bash scripts/release/verify-release-image.sh")
                .contains("bash scripts/release/verify-migrator-image.sh")
                .contains("--commit").contains("-Drelease.commit=")
                .doesNotContain("|| true").doesNotContain("continue-on-error").doesNotContain("--allowlist");
        assertThat(GUARD).exists();
        assertThat(GUARD_TEST).exists();
        assertThat(IMAGE_TEST).exists();

        // ClamAV の派生 image は、配布元に届くことが要るため別の workflow にし、関係する file の変更と手動だけで動かす
        assertThat(workflow).doesNotContain("clamav");
        String clamavWorkflow = Files.readString(CLAMAV_WORKFLOW, StandardCharsets.UTF_8);
        assertThat(clamavWorkflow).contains("\n  workflow_dispatch:\n").contains("\nconcurrency:\n");
        assertThat(clamavWorkflow.split("\\n    paths:\\n", -1)).as("push と pull_request の両方に path filter を付ける").hasSize(3);
        for (String path : List.of("'infra/ecs/clamav/**'", "'scripts/release/clamav-entrypoint-test.sh'",
                "'scripts/release/verify-clamav-image.sh'", "'.github/workflows/clamav-image.yml'")) {
            assertThat(clamavWorkflow.split(java.util.regex.Pattern.quote(path), -1)).as("path filter %s", path).hasSize(3);
        }
        String clamav = job(clamavWorkflow, "clamav-image-guard");
        assertThat(clamav).contains("actions/checkout@v4").contains("bash scripts/release/clamav-entrypoint-test.sh")
                .contains("bash scripts/release/verify-clamav-image.sh").doesNotContain("|| true").doesNotContain("continue-on-error");
        assertThat(CLAMAV_IMAGE_TEST).exists();
        assertThat(ENTRYPOINT_TEST).exists();
        for (String guarded : List.of(job, clamav)) {
            assertThat(guarded).as("止まった job で待ち続けず、書込みの権限を持たない").containsPattern("\n    timeout-minutes: \\d+\n")
                    .contains("\n    permissions:\n      contents: read\n").doesNotContain("write");
        }
    }

    /** workflow の1つの job（次の job の手前まで）。 */
    private static String job(String workflow, String name) {
        int start = workflow.indexOf("\n  " + name + ":\n");
        assertThat(start).as("%s の job", name).isPositive();
        java.util.regex.Matcher next = java.util.regex.Pattern.compile("\n  (?:#|[a-z][a-z0-9-]*:\n)").matcher(workflow);
        return next.find(start + 3) ? workflow.substring(start, next.start()) : workflow.substring(start);
    }

    /** 実 container の検査は止まった container で待ち続けない。確かめる項目が消える回帰も止める。 */
    @Test
    void 実containerの検査は上限時間を持ち確かめる項目を持つ() throws IOException {
        String app = Files.readString(IMAGE_TEST, StandardCharsets.UTF_8);
        String clamav = Files.readString(CLAMAV_IMAGE_TEST, StandardCharsets.UTF_8);
        String migrator = Files.readString(MIGRATOR_IMAGE_TEST, StandardCharsets.UTF_8);

        for (String script : List.of(app, clamav, migrator)) {
            assertThat(script.lines().map(String::strip).filter(line -> !line.startsWith("#"))
                    .filter(line -> line.matches(".*(?:^|[|&;(] *|if |! )docker (run|build|pull|exec|create|export|stop|wait|logs|inspect) .*"))
                    .filter(line -> !line.contains("timeout "))).as("docker の呼出しには上限時間を付ける").isEmpty();
        }
        assertThat(app).as("prod の正例と、ちょうど prod でない時の負例").contains("start prod\n").contains("prod,staging")
                .contains(":nocopy").contains("--read-only");
        assertThat(clamav).contains("--read-only").contains("--network").contains("none").contains("clamdcheck.sh").contains("0100007F:0CEE")
                .contains("zINSTREAM").contains("kill -KILL").contains("stop -t").contains(":nocopy")
                .contains("<64 hex>): ses-clamav-base:tag-only-$id").contains("ClamAV の base image を取得できない")
                // 上流の公開の間隔に左右されない上限、更新の daemon の生存、失敗の WARN、root での読取り専用の確認
                .contains("-e CLAMAV_MAX_SIGNATURE_AGE_HOURS=168").contains("pidof freshclam").contains("freshclam が終了しました")
                .contains("'[ses-clamav] WARN freshclam が失敗しました'").contains("exec -u 0").contains("ReadonlyRootfs");
        assertThat(clamav.split("updater_alive \"", -1)).as("network のある起動と無い起動の両方で daemon を見る").hasSize(3);
        assertThat(clamav).as("EICAR の試験文字列は続けて書かない（手元のウイルス対策が file ごと隔離する）")
                .doesNotContain("EICAR-STANDARD-" + "ANTIVIRUS");
    }

    /** 移行用の image の ENTRYPOINT は JVM の設定を固定し、環境変数・命令の引数から JVM の設定を渡せない。 */
    @Test
    void 移行用のimageは専用のmainをexecの形で起動する() throws IOException {
        List<String> stage = ContainerWritablePathTest.stage(Files.readString(Path.of("Dockerfile"), StandardCharsets.UTF_8), "migrator");

        List<String> entryPoint = stage.stream().filter(line -> line.startsWith("ENTRYPOINT ")).toList();
        assertThat(entryPoint).hasSize(1);
        assertThat(entryPoint.get(0)).startsWith("ENTRYPOINT [\"java\", ")
                .contains("\"-Dloader.main=" + com.ses.migrator.MigratorMain.class.getName() + "\"")
                .contains("\"-Duser.timezone=Asia/Tokyo\"")
                .endsWith("\"-cp\", \"/app/app.jar\", \"org.springframework.boot.loader.launch.PropertiesLauncher\"]")
                .as("試験用の抜け道や log の level を渡さない").doesNotContain("-Dses", "-Dlogging", "-Dlogback", "loader.path", "-agentlib", "-javaagent");
        assertThat(stage).contains("CMD [\"help\"]").noneMatch(line -> line.startsWith("HEALTHCHECK") || line.startsWith("EXPOSE"));
        assertThat(stage.stream().filter(line -> line.startsWith("ENV "))).as("JAVA_TOOL_OPTIONS 等は migrator が拒む")
                .containsExactly("ENV TZ=Asia/Tokyo");

        String script = Files.readString(MIGRATOR_IMAGE_TEST, StandardCharsets.UTF_8);
        assertThat(script).as("確かめる項目が消える回帰も止める").contains("--target migrator").contains("--read-only")
                .contains("'74.3'").contains("type = 'JDBC'").contains("migrate --mode=fresh").contains("verify --mode=fresh")
                .contains("--mode=upgrade --from-version=").contains("jarSha256").contains("VERIFY_IDENTITY")
                .contains("--log-bin-trust-function-creators=1").contains("no_secret").contains("JAVA_TOOL_OPTIONS")
                .contains("JDK_JAVA_OPTIONS").contains("FLYWAY_LOCATIONS").contains("SPRING_PROFILES_ACTIVE").contains("LOADER_PATH")
                .contains("次の変更を始めずに止めました").contains("expect_message '証明書の名前と違う host")
                .contains("'通信の暗号化の検証に失敗しました'").contains("expect_message '信頼していない認証局の証明書'")
                .contains("途中の初回の作成を更新で続ける").contains("作成済みの DB を削除させない").contains("--require-secure-transport=ON")
                .contains("journal migrate").contains("image=\"" + com.ses.test.MySqlTestImages.DEFAULT_IMAGE + "\"");
    }

    @Test
    void JARの検査は開発用の資産と増加を拒む() throws IOException {
        String guard = Files.readString(GUARD, StandardCharsets.UTF_8);

        for (String denied : List.of("db/migration-dev/", "(application|bootstrap)[^/]*", "META-INF/maven/", "h2-", "spring-boot-devtools",
                "\\.kiro", "\\.map$", "SES-Release-Artifact", "dev-only-change-this", "'C:\\Users'", "'C:\\\\Users'", ".kiro/", "canary")) {
            assertThat(guard).as("検査 %s", denied).contains(denied);
        }
        assertThat(guard).doesNotContain("\r");
        // 許可表の形（種類・件数・path）。C:\Users は1件も許可しない
        List<String> rows = Files.readString(ALLOWLIST, StandardCharsets.UTF_8).lines().map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        assertThat(rows).isNotEmpty().doesNotHaveDuplicates()
                .allMatch(row -> row.matches("(kiro|dev-only) [1-9]\\d* BOOT-INF/classes/\\S+"));
    }

    private static Element releaseBuild() throws Exception {
        return child(releaseProfile(), "build");
    }

    private static Element releaseProfile() throws Exception {
        for (Element profile : children(child(project(), "profiles"), "profile")) {
            if ("release".equals(text(profile, "id"))) {
                return profile;
            }
        }
        throw new AssertionError("pom.xml に profile release が無い");
    }

    private static Element project() throws Exception {
        Document pom = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new File("pom.xml"));
        return pom.getDocumentElement();
    }

    private static String property(String name) throws Exception {
        return text(child(project(), "properties"), name);
    }

    private static Element plugin(Element build, String artifactId) {
        for (Element plugin : children(child(build, "plugins"), "plugin")) {
            if (artifactId.equals(text(plugin, "artifactId"))) {
                return plugin;
            }
        }
        return null;
    }

    private static List<String> texts(Element parent, String name) {
        return children(parent, name).stream().map(element -> element.getTextContent().strip()).toList();
    }

    private static String text(Element parent, String name) {
        Element element = child(parent, name);
        return element == null ? null : element.getTextContent().strip();
    }

    private static Element child(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.get(0);
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> elements = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element element && element.getTagName().equals(name)) {
                elements.add(element);
            }
        }
        return elements;
    }
}
