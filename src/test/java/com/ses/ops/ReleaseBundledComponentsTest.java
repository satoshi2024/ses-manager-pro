package com.ses.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 納品物の SBOM の元になる 2 つの表を、repo の file と試験の classpath に照らす（静的な検査。ENT-AWS-P8c）。
 * <ul>
 *   <li>{@code scripts/release/bundled-components.json}: 製品の JAR に同梱する、Maven の library でない第三者の物。watched の下の
 *   {@code src/main/resources} の file と、表の files が過不足なく一致し、SHA-256 も一致する。</li>
 *   <li>{@code scripts/release/maven-groups.txt}: JAR の中に META-INF/maven が無い library の groupId。試験の classpath の JAR の
 *   path（Maven の置き場所の {@code <groupId>/<artifactId>/<版>/<artifactId>-<版>.jar}）と一致する。</li>
 * </ul>
 * どちらも generate_sbom.py が release と CI の試しの一式で確かめるが、file を足した・消した・入れ替えた時に fast の試験で先に赤くする。
 */
class ReleaseBundledComponentsTest {

    private static final Path TABLE = Path.of("scripts", "release", "bundled-components.json");
    private static final Path GROUPS = Path.of("scripts", "release", "maven-groups.txt");
    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern GROUP_LINE = Pattern.compile("([A-Za-z0-9._-]+) ([A-Za-z0-9._-]+)");
    /**
     * 試験の classpath に無く、spring-boot-maven-plugin の repackage が JAR に足す library（project の依存でない）。groupId は plugin と同じ。
     * 足す物が変われば generate_sbom.py が release と CI の試しで止まる。
     */
    private static final Map<String, String> ADDED_BY_REPACKAGE = Map.of("spring-boot-jarmode-tools", "org.springframework.boot");

    @Test
    void 同梱の物の表はwatchedの下のfileと過不足もSHA256も一致する() throws Exception {
        JsonNode table = new ObjectMapper().readTree(Files.readString(TABLE, StandardCharsets.UTF_8));
        List<String> watched = new ArrayList<>();
        table.get("watched").forEach(node -> watched.add(node.asText()));
        assertThat(watched).as("見張る directory（src/main/resources の下）").isNotEmpty().allMatch(prefix -> prefix.endsWith("/"))
                .doesNotHaveDuplicates();

        Map<String, String> listed = new TreeMap<>();
        for (JsonNode component : table.get("components")) {
            String name = component.path("name").asText();
            assertThat(name).as("component の名前").isNotBlank();
            assertThat(component.path("version").asText()).as("%s の版", name).isNotBlank();
            assertThat(component.path("license").isArray() && !component.path("license").isEmpty()).as("%s の license", name).isTrue();
            JsonNode licenseText = component.path("licenseText");
            if (!licenseText.isNull() && !licenseText.isMissingNode()) {
                assertThat(Path.of(licenseText.asText())).as("%s の license の全文の file", name).isRegularFile();
            }
            JsonNode files = component.path("files");
            assertThat(files.isObject() && !files.isEmpty()).as("%s の files", name).isTrue();
            for (Iterator<Map.Entry<String, JsonNode>> it = files.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> file = it.next();
                assertThat(watched.stream().anyMatch(file.getKey()::startsWith)).as("%s の %s は watched の下", name, file.getKey()).isTrue();
                assertThat(file.getValue().asText()).as("%s の SHA-256 の形", file.getKey()).matches(SHA256);
                assertThat(listed.put(file.getKey(), file.getValue().asText())).as("%s を 2 つの component に書かない", file.getKey()).isNull();
            }
        }

        Map<String, String> actual = new TreeMap<>();
        for (String prefix : watched) {
            Path directory = RESOURCES.resolve(prefix);
            assertThat(directory).as("watched の directory").isDirectory();
            try (Stream<Path> walk = Files.walk(directory)) {
                for (Path file : walk.filter(Files::isRegularFile).toList()) {
                    actual.put(RESOURCES.relativize(file).toString().replace(File.separatorChar, '/'), sha256(file));
                }
            }
        }
        Set<String> missing = new LinkedHashSet<>(actual.keySet());
        missing.removeAll(listed.keySet());
        Set<String> extra = new LinkedHashSet<>(listed.keySet());
        extra.removeAll(actual.keySet());
        assertThat(missing).as("表に無い file（足した時は、版・license・著作権の表示を確かめて表に足す）").isEmpty();
        assertThat(extra).as("表にあって repo に無い file（消した時は表から消す）").isEmpty();
        for (Map.Entry<String, String> file : listed.entrySet()) {
            assertThat(actual.get(file.getKey())).as("%s の SHA-256（入れ替えた時は版と license を確かめて表を直す）", file.getKey())
                    .isEqualTo(file.getValue());
        }
    }

    @Test
    void groupIdの表は試験のclasspathのMavenのpathと一致する() throws IOException {
        Set<String> classpath = classpath();
        assertThat(classpath).as("試験の classpath の JAR").isNotEmpty();
        Set<String> artifacts = new LinkedHashSet<>();
        int count = 0;
        for (String line : Files.readAllLines(GROUPS, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            var matcher = GROUP_LINE.matcher(line);
            assertThat(matcher.matches()).as("「artifactId groupId」の形: %s", line).isTrue();
            String artifact = matcher.group(1);
            String group = matcher.group(2);
            assertThat(artifacts.add(artifact)).as("同じ artifactId を 2 回書かない: %s", artifact).isTrue();
            count++;
            if (ADDED_BY_REPACKAGE.containsKey(artifact)) {
                assertThat(group).as("%s は spring-boot-maven-plugin が足す", artifact).isEqualTo(ADDED_BY_REPACKAGE.get(artifact));
                continue;
            }
            Pattern path = Pattern.compile(".*/" + Pattern.quote(group.replace('.', '/') + "/" + artifact) + "/([^/]+)/"
                    + Pattern.quote(artifact) + "-\\1\\.jar");
            assertThat(classpath.stream().anyMatch(entry -> path.matcher(entry).matches()))
                    .as("%s %s: 試験の classpath に %s/%s/<版>/%s-<版>.jar が無い（groupId の誤りか、使わなくなった library）",
                            artifact, group, group.replace('.', '/'), artifact, artifact)
                    .isTrue();
        }
        assertThat(count).as("表が空でない").isPositive();
    }

    /** 試験の classpath の JAR の path（/ 区切り）。surefire の manifest だけの JAR でも、各 JAR の MANIFEST.MF の場所から読む。 */
    private static Set<String> classpath() throws IOException {
        Set<String> entries = new LinkedHashSet<>();
        for (String property : List.of("surefire.test.class.path", "java.class.path")) {
            String value = System.getProperty(property);
            if (value != null) {
                for (String entry : value.split(Pattern.quote(File.pathSeparator))) {
                    entries.add(entry.replace('\\', '/'));
                }
            }
        }
        Enumeration<URL> manifests = ReleaseBundledComponentsTest.class.getClassLoader().getResources("META-INF/MANIFEST.MF");
        while (manifests.hasMoreElements()) {
            String url = manifests.nextElement().toString();
            int end = url.indexOf("!/");
            if (url.startsWith("jar:") && end > 0) {
                entries.add(java.net.URLDecoder.decode(url.substring("jar:".length(), end), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int read = stream.read(buffer); read > 0; read = stream.read(buffer)) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
