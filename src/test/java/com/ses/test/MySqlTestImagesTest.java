package com.ses.test;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 実MySQL testのimageが {@link MySqlTestImages} だけで決まることを、Docker無しで検証する。
 *
 * <p>image名が各test classで決まっていると、本番の版（MySQL 8.4 LTS）へ切り替えたときに一部のclassだけが
 * 旧版のまま残り、CIが「8.4で通った」と誤って示す。そのため、test source（{@link MySqlImageSourceScanner} の構造検査）、
 * CIのworkflow・script・pom（上書きと既定以外のimage）、offline simulation の3か所で再混入を止める。
 *
 * <p>既定imageは digest で固定する（利用者の決定 2026-11-28）。Docker Hub の tag {@code 8.4.13} が 2026-11-24 に 8.4.13.1 の
 * build へ付け替えられ、tag だけで指定していた CI の MySQL shard と、digest で固定していた backup の結合試験が別の build で
 * 走っていたため。既定値・backup の結合試験の compose・offline simulation が同じ digest を指すことと、CI が使う file に
 * tag だけの参照や別の digest が無いことを確かめる。
 */
class MySqlTestImagesTest {

    private static final Path TEST_SOURCE_ROOT = Path.of("src/test/java");
    private static final Path IMAGES_SOURCE = TEST_SOURCE_ROOT.resolve("com/ses/test/MySqlTestImages.java");
    private static final Path CI_WORKFLOW = Path.of(".github/workflows/ci.yml");
    private static final String EVIDENCE_STEP = "Verify MySQL tests ran on the default image";

    /**
     * CI の backup-integration job が起動する source/target の MySQL（実 PITR）。backup tool の MySQL 8.4 対応（RB-W）で
     * 既定 image と同じ 8.4.13 にしたため、例外なく既定 image（同じ digest）を求める（以前は 8.0.36 の例外があった）。
     */
    private static final Path BACKUP_INTEGRATION_COMPOSE = Path.of("ops/backup/tests/docker-compose.integration.yml");

    /** workflow・script・pom で MySQL image の上書きとみなす書き方。 */
    private static final List<Pattern> OVERRIDES = List.of(
            Pattern.compile(Pattern.quote(MySqlTestImages.IMAGE_PROPERTY)),
            Pattern.compile(Pattern.quote(MySqlTestImages.FRESH_INSTALL_IMAGE_PROPERTY)),
            Pattern.compile("(?m)^\\s*(?:-\\s*)?" + MySqlTestImages.IMAGE_ENV + "\\s*:"),
            Pattern.compile("(?:(?<!\\$)\\{|,)\\s*" + MySqlTestImages.IMAGE_ENV + "\\s*:"),
            Pattern.compile(MySqlTestImages.IMAGE_ENV + "\\s*="),
            Pattern.compile("SetEnvironmentVariable\\s*\\(\\s*[\"']" + MySqlTestImages.IMAGE_ENV));

    /**
     * workflow・script内のMySQL image参照（{@code jdbc:mysql:} などは対象外）。group 1 がtag、group 2 が tag の後ろの digest
     * （{@code sha256:} から。無ければ null）。
     */
    private static final Pattern IMAGE_IN_TEXT = Pattern.compile(
            "(?<![\\w./:@-])(?:docker\\.io/)?(?:library/)?mysql:([0-9A-Za-z][\\w.-]*)(?:@(sha256:[0-9a-f]+))?");
    /** tag を付けずに digest だけで指定したMySQL image参照。group 1 が digest（{@code sha256:} から）。 */
    private static final Pattern DIGEST_IMAGE_IN_TEXT =
            Pattern.compile("(?<![\\w./:@-])(?:docker\\.io/)?(?:library/)?mysql@(sha256:[0-9a-f]+)");
    private static final Pattern REMOVED_OPTION = Pattern.compile("--default[-_]authentication[-_]plugin");
    /** 検出の試験で image 参照を組み立てる時の repository 名（既定imageから取る）。 */
    private static final String IMAGE_REPOSITORY =
            MySqlTestImages.DEFAULT_IMAGE.substring(0, MySqlTestImages.DEFAULT_IMAGE.indexOf('@'));

    // ---- test source の構造検査 ----

    @Test
    void test_sourceはMySQL_imageをMySqlTestImages以外から決めない() throws IOException {
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        int constructors = 0;
        try (Stream<Path> paths = Files.walk(TEST_SOURCE_ROOT)) {
            for (Path source : paths.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                if (source.normalize().equals(IMAGES_SOURCE.normalize())) {
                    continue;
                }
                String text = Files.readString(source, StandardCharsets.UTF_8);
                scanned++;
                constructors += MySqlImageSourceScanner.constructorCount(text);
                for (String violation : MySqlImageSourceScanner.violations(text)) {
                    offenders.add(source + ":" + violation);
                }
            }
        }
        assertTrue(scanned > 100, "test sourceを走査できていません: " + scanned + "件");
        // SharedMySqlTestContainer で標準の @SpringBootTest MySQL 試験を集約したため下限を 50 に調整（いずれも MySqlTestImages.image() 経由）。
        assertTrue(constructors > 50, "MySQLContainer の constructor を検出できていません（走査規則の誤り）: " + constructors + "件");
        assertTrue(offenders.isEmpty(),
                "MySQL imageは MySqlTestImages.image()（本番fresh-installは freshInstallImage()）から取得してください: "
                        + offenders);
    }

    @Test
    void 構造検査はconstructorにMySqlTestImages以外を渡す各書き方を検出する() {
        assertDetected("class A { Object c = new MySQLContainer<>(`mysql:8.0`); }");
        assertDetected("class A { Object c = new MySQLContainer<>(\n        `mysql:8.0`)\n        .withDatabaseName(`x`); }");
        assertDetected("class A { Object c = new MySQLContainer(`registry.invalid/db:1`); }");
        assertDetected("class A { Object c = new MySQLContainer<?>(IMAGE); }");
        assertDetected("class A { Object c = new org.testcontainers.containers.MySQLContainer<>(name()); }");
        assertDetected("class A { Object c = new com.ses.test.MySQLContainer<>(DockerImageName.parse(MySqlTestImages.image())); }");
    }

    @Test
    void 構造検査は無引数constructorを検出する() {
        assertDetected("class A { Object c = new MySQLContainer<>(); }");
        assertDetected("class A { Object c = new org.testcontainers.containers.MySQLContainer(\n    ); }");
    }

    @Test
    void 構造検査は同じfile内でMySqlTestImagesだけを代入した変数に限り許す() {
        assertClean("class A { static final String IMG = MySqlTestImages.freshInstallImage();"
                + " Object c = new MySQLContainer<>(IMG); }");
        assertDetected("class A { static final String IMG = System.getProperty(`x`); Object c = new MySQLContainer<>(IMG); }");
        assertDetected("class A { static String IMG = MySqlTestImages.image(); static { IMG = other(); }"
                + " Object c = new MySQLContainer<>(IMG); }");
    }

    @Test
    void 構造検査はimage文字列の各書き方を検出する() {
        assertDetected("class A { String s = `mysql:8.0`; }");
        assertDetected("class A { String s = `docker.io/library/mysql:8.0`; }");
        assertDetected("class A { String s = `library/mysql:8.0`; }");
        assertDetected("class A { String s = `mysql@sha256:0123`; }");
        assertDetected("class A { String s = `mysql:` + version; }");
        assertDetected("class A { String s = `mysql` + `:8.0`; }");
        assertDetected("class A { String s = `docker.io/library/` + `mysql`; }");
        assertDetected("class A { String s = String.format(`mysql:%s`, v); }");
        assertDetected("class A { String s = String.format(`%s:%s`, `mysql`, v); }");
        assertDetected("class A { String s = `%s:%s`.formatted(`mysql`, v); }");
        assertDetected("class A { String s = ```\n        mysql:8.0\n        ```; }");
    }

    @Test
    void 構造検査はDockerImageNameとimage定数とsubstituteを検出する() {
        assertDetected("class A { Object n = DockerImageName.parse(`mysql`).withTag(`8.0`); }");
        assertDetected("class A { Object n = DockerImageName.parse(`mysql/mysql-server:8.0`); }");
        assertDetected("class A { String s = MySQLContainer.NAME + `:` + MySQLContainer.DEFAULT_TAG; }");
        assertDetected("class A { Object n = DockerImageName.parse(x).asCompatibleSubstituteFor(`mysql`); }");
    }

    @Test
    void 構造検査は集中定義の呼出しとmysqlを含むだけの文字列やcommentを検出しない() {
        assertClean("class A { Object c = new MySQLContainer<>(MySqlTestImages.image()); }");
        assertClean("class A { Object c = new com.ses.test.MySQLContainer<>(\n        com.ses.test.MySqlTestImages.image())\n"
                + "        .withCommand(`--skip-log-bin`); }");
        assertClean("@Tag(`mysql`) class A { String u = `jdbc:mysql://host/db`; String t = `mysql-tests`; }");
        assertClean("class A { // new MySQLContainer<>(`mysql:8.0`)\n  /** {@code new MySQLContainer<>()} */\n"
                + "  String s = `new MySQLContainer<>(x)`; char q = '`'; String t = ```\n    SELECT 1\n    ```; }");
    }

    // ---- 既定値と解決順 ----

    @Test
    void 既定imageは本番と同じMySQL_8_4系の版をdigestで固定する() throws IOException {
        assertTrue(MySqlTestImages.DEFAULT_VERSION.matches("^8\\.4\\.\\d+$"),
                "既定imageの版は 8.4 LTS の patch 版まで書いてください: " + MySqlTestImages.DEFAULT_VERSION);
        // tag だけの指定は上流の付け替えで別の build になる（2026-11-24 に Docker Hub の 8.4.13 が 8.4.13.1 の build へ付け替えられた）
        assertTrue(MySqlTestImages.DEFAULT_IMAGE.matches("^mysql@sha256:[0-9a-f]{64}$"),
                "既定imageは digest で固定してください（tag だけの指定は不可）: " + MySqlTestImages.DEFAULT_IMAGE);
        assertTrue(MySqlTestImages.DEFAULT_DIGEST.matches("^sha256:[0-9a-f]{64}$"), MySqlTestImages.DEFAULT_DIGEST);
        assertTrue(MySqlTestImages.DEFAULT_IMAGE.endsWith("@" + MySqlTestImages.DEFAULT_DIGEST), MySqlTestImages.DEFAULT_IMAGE);
        assertTrue(MySqlTestImages.DEFAULT_IMAGE_WITH_TAG.matches("^mysql:" + Pattern.quote(MySqlTestImages.DEFAULT_VERSION)
                        + "@" + Pattern.quote(MySqlTestImages.DEFAULT_DIGEST) + "$"),
                "Docker・compose 用の表記は 版の tag と同じ digest の両方を持つこと: " + MySqlTestImages.DEFAULT_IMAGE_WITH_TAG);
        // CIの証拠stepは sed でこの1行を読む。
        List<String> definitions = Files.readAllLines(IMAGES_SOURCE, StandardCharsets.UTF_8).stream()
                .filter(line -> line.contains("DEFAULT_IMAGE = \""))
                .toList();
        assertEquals(1, definitions.size(), "DEFAULT_IMAGE の定義行はちょうど1行にしてください: " + definitions);
        assertTrue(definitions.get(0).contains("\"" + MySqlTestImages.DEFAULT_IMAGE + "\""), definitions.get(0));
    }

    /**
     * 既定値を tag 無しの {@code mysql@sha256:…} にしている理由を固定する: Testcontainers 1.20.6 の {@code DockerImageName} は tag と
     * digest の両方を付けた表記を不正な image 名として拒否する。Docker 無しで確かめる（{@code MySQLContainer(String)} が起動の前に
     * 行う検査と同じ）。Testcontainers が両方を受けるようになってこの試験が落ちたら、既定値を両方を付けた表記へ替えられる。
     */
    @Test
    void 既定imageの表記はTestcontainersの検査を通りtagとdigestの両方を付けた表記は通らない() {
        MySqlTestImages.assertUsableByTestcontainers(MySqlTestImages.DEFAULT_IMAGE);
        // 上書きで使う tag だけの表記も通る
        String tagOnly = MySqlTestImages.DEFAULT_IMAGE_WITH_TAG.substring(0, MySqlTestImages.DEFAULT_IMAGE_WITH_TAG.indexOf('@'));
        MySqlTestImages.assertUsableByTestcontainers(tagOnly);
        assertThrows(IllegalArgumentException.class,
                () -> MySqlTestImages.assertUsableByTestcontainers(MySqlTestImages.DEFAULT_IMAGE_WITH_TAG));
        // mysql 以外の repository は互換性の検査で拒否される（上書きの値の制約）
        assertThrows(IllegalStateException.class,
                () -> MySqlTestImages.assertUsableByTestcontainers("registry.invalid/db:1"));
    }

    @Test
    void 指定が無ければ既定imageを使う() {
        assertEquals(MySqlTestImages.DEFAULT_IMAGE, MySqlTestImages.resolve(name -> null, name -> null));
        assertEquals(MySqlTestImages.DEFAULT_IMAGE, MySqlTestImages.resolveFreshInstall(name -> null, name -> null));
    }

    @Test
    void system_propertyは環境変数より優先する() {
        Map<String, String> properties = Map.of(MySqlTestImages.IMAGE_PROPERTY, "prop-image:1");
        Map<String, String> environment = Map.of(MySqlTestImages.IMAGE_ENV, "env-image:1");
        assertEquals("prop-image:1", MySqlTestImages.resolve(properties::get, environment::get));
        assertEquals("env-image:1", MySqlTestImages.resolve(name -> null, environment::get));
    }

    @Test
    void 空白だけの指定は未指定として扱い前後の空白は除く() {
        Map<String, String> properties = Map.of(MySqlTestImages.IMAGE_PROPERTY, "  ");
        Map<String, String> environment = Map.of(MySqlTestImages.IMAGE_ENV, " env-image:2 ");
        assertEquals("env-image:2", MySqlTestImages.resolve(properties::get, environment::get));
        assertEquals(MySqlTestImages.DEFAULT_IMAGE,
                MySqlTestImages.resolve(properties::get, Map.of(MySqlTestImages.IMAGE_ENV, "")::get));
    }

    @Test
    void 本番fresh_installは従来propertyを最優先しそれ以外は共通の解決に従う() {
        Map<String, String> all = Map.of(
                MySqlTestImages.FRESH_INSTALL_IMAGE_PROPERTY, "alias-image:1",
                MySqlTestImages.IMAGE_PROPERTY, "prop-image:1");
        Map<String, String> environment = Map.of(MySqlTestImages.IMAGE_ENV, "env-image:1");
        assertEquals("alias-image:1", MySqlTestImages.resolveFreshInstall(all::get, environment::get));
        assertEquals("prop-image:1", MySqlTestImages.resolveFreshInstall(
                Map.of(MySqlTestImages.IMAGE_PROPERTY, "prop-image:1")::get, environment::get));
        assertEquals("env-image:1", MySqlTestImages.resolveFreshInstall(
                Map.of(MySqlTestImages.FRESH_INSTALL_IMAGE_PROPERTY, " ")::get, environment::get));
        assertEquals("prop-image:1", MySqlTestImages.resolve(all::get, environment::get),
                "fresh-install以外のtestは従来propertyを参照しない");
    }

    @Test
    void 実行時の解決はsystem_propertyと環境変数をそのまま読む() {
        String expected = MySqlTestImages.resolve(System::getProperty, System::getenv);
        assertEquals(expected, MySqlTestImages.image());
        assertFalse(MySqlTestImages.image().isBlank());
    }

    // ---- CI ----

    @Test
    void CIの証拠stepは既定imageを読み既定以外のMySQL_imageがあれば失敗する() throws IOException {
        String ci = read(CI_WORKFLOW);
        int start = ci.indexOf("- name: " + EVIDENCE_STEP);
        assertTrue(start >= 0, "CIのMySQL jobに証拠step（" + EVIDENCE_STEP + "）がありません");
        int next = ci.indexOf("- name:", start + 1);
        String step = ci.substring(start, next < 0 ? ci.length() : next);
        assertTrue(step.contains(IMAGES_SOURCE.toString().replace('\\', '/')),
                "証拠stepは既定imageを MySqlTestImages から読むこと");
        assertTrue(step.contains("docker image inspect"), "証拠stepは既定imageのdigestを記録すること");
        assertTrue(step.contains("RepoDigests"), "証拠stepは pull した image の digest を既定の digest と比べること");
        assertTrue(step.contains("--digests"), "証拠stepは他のMySQL imageを digest 付きで列挙すること（digest で pull した image は tag を持たない）");
        assertTrue(step.contains("exit 1"), "証拠stepは既定以外のimageがあれば失敗すること");
        assertFalse(step.contains("|| true"), "証拠stepは失敗を握りつぶさないこと");
        assertFalse(step.contains(MySqlTestImages.DEFAULT_DIGEST),
                "証拠stepに digest を書かない（期待する digest は MySqlTestImages から読む。定義は1か所）");
    }

    @Test
    void workflowとscriptとpomはMySQL_imageを上書きしない() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : ciFiles()) {
            String text = read(file);
            for (Pattern override : OVERRIDES) {
                Matcher matcher = override.matcher(text);
                while (matcher.find()) {
                    offenders.add(file + ":" + line(text, matcher.start()) + ": " + matcher.group().strip());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "CIではMySQL imageを上書きしない（8.4の証拠にならなくなる）: " + offenders);
    }

    @Test
    void 上書き検出はproperty_YAML_key_flow_shell_PowerShellの各書き方を拾い既定値展開は拾わない() {
        assertTrue(overridden("mvn -B test -Pmysql-tests -Dses.test.mysql.image=mysql:8.0"));
        assertTrue(overridden("mvn -B test -Dses.flyway.fresh-install.mysql-image=mysql:8.0.36"));
        assertTrue(overridden("    env:\n      SES_TEST_MYSQL_IMAGE: mysql:8.0\n"));
        assertTrue(overridden("    env: { SES_TEST_MYSQL_IMAGE: mysql:8.0 }\n"));
        assertTrue(overridden("export SES_TEST_MYSQL_IMAGE=mysql:8.0\n"));
        assertTrue(overridden("echo \"SES_TEST_MYSQL_IMAGE=mysql:8.0\" >> \"$GITHUB_ENV\"\n"));
        assertTrue(overridden("$env:SES_TEST_MYSQL_IMAGE = 'mysql:8.0'\n"));
        assertTrue(overridden("[Environment]::SetEnvironmentVariable('SES_TEST_MYSQL_IMAGE', 'mysql:8.0')\n"));
        assertFalse(overridden("          if [ -n \"${SES_TEST_MYSQL_IMAGE:-}\" ]; then\n"));
        assertFalse(overridden("            echo \"（${SES_TEST_MYSQL_IMAGE}）\"\n"));
    }

    @Test
    void CIが使うfileは既定以外のMySQL_imageを使わない() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : ciFiles()) {
            for (String violation : nonDefaultImages(read(file))) {
                offenders.add(file + ":" + violation);
            }
        }
        assertTrue(offenders.isEmpty(),
                "CIのworkflow・script・backup-integration の compose で既定以外のMySQL image（違う tag・違う digest・"
                        + "digest の無い tag だけの参照）を使っています: " + offenders);
    }

    @Test
    void 既定以外のimageの検出は違うtagと違うdigestとdigestの無い参照を拾いcommentの中のtagだけの記述は拾わない() {
        String version = MySqlTestImages.DEFAULT_VERSION;
        String digest = MySqlTestImages.DEFAULT_DIGEST;
        String otherDigest = "sha256:" + "0".repeat(64);
        assertEquals(List.of(), nonDefaultImages("  image: " + MySqlTestImages.DEFAULT_IMAGE_WITH_TAG + "\n"));
        assertEquals(List.of(), nonDefaultImages("docker pull " + MySqlTestImages.DEFAULT_IMAGE + "\n"));
        assertEquals(List.of(), nonDefaultImages("#   tag API（library/" + image(version, null) + "）で確認した値\n"));
        assertEquals(1, nonDefaultImages("  image: " + image("8.0.36", digest) + "\n").size(), "違う tag");
        assertEquals(1, nonDefaultImages("  image: " + image(version, otherDigest) + "\n").size(), "違う digest");
        assertEquals(1, nonDefaultImages("docker pull " + image(version, null) + "\n").size(), "digest の無い tag だけの参照");
        assertEquals(1, nonDefaultImages("  image: " + image(version, null) + "  # 8.4 LTS\n").size(),
                "行末の comment は除いて判定する");
        assertEquals(1, nonDefaultImages("docker pull " + imageByDigest(otherDigest) + "\n").size(), "違う digest（tag 無し）");
        assertEquals(1, nonDefaultImages("# " + image("8.0.36", null) + " は使わない\n").size(),
                "comment の中でも違う tag は拾う（例外の要否の判定に使う）");
    }

    @Test
    void backup_integrationのsourceとtargetは既定imageと同じdigestで固定する() throws IOException {
        assertTrue(ciFiles().contains(BACKUP_INTEGRATION_COMPOSE),
                "backup-integration の compose を既定以外のimageの検査対象に含めてください");
        String compose = read(BACKUP_INTEGRATION_COMPOSE);
        List<String> images = compose.lines()
                .filter(line -> line.strip().startsWith("image:") && line.contains("mysql"))
                .map(String::strip)
                .toList();
        // source と target は同じ anchor（x-mysql-common）から image を受け取る
        assertFalse(images.isEmpty(), "backup-integration の MySQL image（source/target）が見つかりません");
        for (String image : images) {
            // 実 MySQL の試験の既定値と backup の結合試験が同じ build で走るよう、2か所の digest を1つに結び付ける
            assertEquals("image: " + MySqlTestImages.DEFAULT_IMAGE_WITH_TAG, image,
                    "backup-integration の MySQL は既定image（" + MySqlTestImages.DEFAULT_VERSION + "）と同じ digest で固定してください");
        }
    }

    @Test
    void image参照の検出はjdbc_URLと既定tagを除く() {
        assertEquals(List.of("8.0.36"), tags("    image: mysql:8.0.36@sha256:0123\n"));
        assertEquals(List.of("8.0"), tags("docker pull docker.io/library/mysql:8.0\n"));
        assertEquals(List.of(), tags("- `NF01_PREFLIGHT_JDBC_URL`: an explicit `jdbc:mysql:` URL\n"));
        assertEquals(List.of(), tags("grep -E '^(docker\\.io/)?(library/)?mysql:' images.txt\n"));
    }

    // ---- offline simulation ----

    @Test
    void offline_simulationも同じ既定imageを使い8_4で削除された起動optionを渡さない() throws IOException {
        String compose = read(Path.of("infra/ecs/offline/docker-compose.yml"));
        assertTrue(compose.contains("image: ${SES_OFFLINE_MYSQL_IMAGE:-" + MySqlTestImages.DEFAULT_IMAGE_WITH_TAG + "}"),
                "offline simulationのMySQL既定imageがtestの既定値（同じ digest）と食い違っています");
        assertFalse(passesRemovedOption(compose),
                "--default-authentication-plugin は MySQL 8.4 で削除されたため指定できません");

        String simulation = read(Path.of("infra/ecs/offline/verify-offline-sim.ps1"));
        assertTrue(simulation.contains("'" + MySqlTestImages.DEFAULT_IMAGE_WITH_TAG + "'"),
                "verify-offline-sim.ps1 の補助imageがcomposeの既定値と食い違っています");
    }

    @Test
    void 削除済みoptionの検査はblock_flow_文字列の各書き方を拾いcommentは除く() {
        assertTrue(passesRemovedOption("    command:\n      - --default-authentication-plugin=caching_sha2_password\n"));
        assertTrue(passesRemovedOption("    command: [\"--character-set-server=utf8mb4\", \"--default_authentication_plugin=x\"]\n"));
        assertTrue(passesRemovedOption("    command: --default-authentication-plugin=x --log-bin-trust-function-creators=1\n"));
        assertFalse(passesRemovedOption("    # --default-authentication-plugin は 8.4 で削除\n"
                + "    command:\n      - --log-bin-trust-function-creators=1  # 理由: --default-authentication-plugin\n"));
    }

    // ---- helpers ----

    /** sampleでは {@code `} を {@code "} として書く（本classの文字列literalが検査対象にならないようにするため）。 */
    private static String java(String sample) {
        return sample.replace('`', '"');
    }

    private static void assertDetected(String sample) {
        assertFalse(MySqlImageSourceScanner.violations(java(sample)).isEmpty(), "検出されるべき書き方: " + java(sample));
    }

    private static void assertClean(String sample) {
        assertEquals(List.of(), MySqlImageSourceScanner.violations(java(sample)), "検出されるべきでない書き方: " + java(sample));
    }

    private static boolean overridden(String text) {
        return OVERRIDES.stream().anyMatch(pattern -> pattern.matcher(text).find());
    }

    private static List<String> tags(String text) {
        String defaultTag = defaultTag();
        return IMAGE_IN_TEXT.matcher(text).results()
                .map(result -> result.group(1))
                .filter(tag -> !tag.equals(defaultTag))
                .toList();
    }

    private static boolean passesRemovedOption(String yaml) {
        String withoutComments = yaml.lines()
                .map(line -> line.replaceFirst("(^|\\s)#.*$", ""))
                .collect(Collectors.joining("\n"));
        return REMOVED_OPTION.matcher(withoutComments).find();
    }

    private static String defaultTag() {
        return MySqlTestImages.DEFAULT_VERSION;
    }

    /**
     * text の中の、既定と違うMySQL image参照を「行番号: 参照」で返す。違う tag・違う digest に加え、comment（{@code #} から行末）の
     * 外にある digest の無い tag だけの参照も拾う（tag は上流で付け替えられるため、tag だけでは build が決まらない）。comment の中の
     * 既定の tag だけの記述（説明文）は拾わない。
     */
    private static List<String> nonDefaultImages(String text) {
        List<String> found = new ArrayList<>();
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int codeLength = line.replaceFirst("(^|\\s)#.*$", "").length();
            Matcher tagged = IMAGE_IN_TEXT.matcher(line);
            while (tagged.find()) {
                boolean otherTag = !tagged.group(1).equals(MySqlTestImages.DEFAULT_VERSION);
                boolean otherDigest = tagged.group(2) != null && !tagged.group(2).equals(MySqlTestImages.DEFAULT_DIGEST);
                boolean floating = tagged.group(2) == null && tagged.start() < codeLength;
                if (otherTag || otherDigest || floating) {
                    found.add((i + 1) + ": " + tagged.group());
                }
            }
            Matcher byDigest = DIGEST_IMAGE_IN_TEXT.matcher(line);
            while (byDigest.find()) {
                if (!byDigest.group(1).equals(MySqlTestImages.DEFAULT_DIGEST)) {
                    found.add((i + 1) + ": " + byDigest.group());
                }
            }
        }
        return found;
    }

    /** 検出の試験用のimage参照（本classの文字列literalが検査対象にならないよう、名前と区切りを分けて組み立てる）。 */
    private static String image(String tag, String digest) {
        return String.join(":", IMAGE_REPOSITORY, tag) + (digest == null ? "" : "@" + digest);
    }

    private static String imageByDigest(String digest) {
        return String.join("@", IMAGE_REPOSITORY, digest);
    }

    /** CIが実行するworkflow・script・pom と、backup-integration job が起動する MySQL の compose。 */
    private static List<Path> ciFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        for (Path root : List.of(CI_WORKFLOW.getParent(), Path.of("scripts"))) {
            try (Stream<Path> paths = Files.walk(root)) {
                paths.filter(Files::isRegularFile).sorted().forEach(files::add);
            }
        }
        files.add(Path.of("pom.xml"));
        files.add(BACKUP_INTEGRATION_COMPOSE);
        return files;
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static int line(String text, int position) {
        return (int) text.substring(0, position).chars().filter(ch -> ch == '\n').count() + 1;
    }
}
