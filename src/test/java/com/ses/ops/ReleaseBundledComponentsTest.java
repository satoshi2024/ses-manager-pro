package com.ses.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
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
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 納品物の SBOM の元になる 4 つの表と license の全文の置き場所を、repo の file と試験の classpath に照らす（静的な検査。ENT-AWS-P8c）。
 * <ul>
 *   <li>{@code scripts/release/bundled-components.json}: 製品の JAR に同梱する、Maven の library でない第三者の物。watched の下の
 *   {@code src/main/resources} の file と、表の files が過不足なく一致し、SHA-256 も一致する。</li>
 *   <li>{@code scripts/release/maven-groups.txt}: JAR の中に META-INF/maven が無い library の groupId。試験の classpath の JAR の
 *   path（Maven の置き場所の {@code <groupId>/<artifactId>/<版>/<artifactId>-<版>.jar}）と一致する。</li>
 *   <li>{@code scripts/release/maven-licenses.json}: JAR の中から license が分からない library の、Maven の repository の pom に書かれた
 *   license。試験の classpath の JAR の隣の pom から親の pom を辿り、license を書いた最初の pom と、その name と url が一字一句一致する
 *   （release の build の後の照合は Maven の repository を持たないので、表を repo に置き、ここで pom に照らす）。nested の行（JAR に含まれる
 *   license の無い pom.xml の license）は、含める JAR の中の pom.xml の親の pom か、含める JAR の MANIFEST の Bundle-License に照らす
 *   （Bundle-License は、groupId と版が含める JAR と同じ部品だけ）。</li>
 *   <li>{@code scripts/release/image-licenses.json}: image の OS の package の一覧に出ない application（ClamAV）の license。版は ClamAV の
 *   派生 image の base（署名を含まない _base の tag）の版と同じで、行はその版の上流の tag の COPYING.txt と COPYING/ の下の file を指し、
 *   全文の SHA-256 を持つ。crates（libclamav に組み込まれる Rust の部品）は、その版の上流の release の tarball を指し、crate ごとの全文の
 *   SHA-256 を持つ。rustStandardLibrary（libclamav に必ず組み込まれる Rust の標準 library）は版を書かず、既に一式にある MIT と、LLVM の
 *   例外付きの Apache-2.0 の全文を指す。</li>
 *   <li>{@code src/main/resources/licenses}: repo に置いた第三者の license の全文（同じ版の公式の文を LF にした物。JAR の licenses/ の下に
 *   入る）。bundled-components.json の licenseText と maven-licenses.json・image-licenses.json の texts が指す物と、過不足なく一致する。texts の library は
 *   試験の classpath にある（JAR そのものか、classpath の JAR に含まれる物）。maven-licenses.json の sources（license が GPL・LGPL・AGPL・
 *   EPL・MPL・CDDL・EUPL・CPL・OSL・Sleepycat の系統の library の source の入手先。利用者の決定 D7）は、classpath の library を指し、版を
 *   含む https の URL を持つ（Maven Central の URL は、その coordinate の sources の JAR の置き場所）。</li>
 *   <li>bundled-components.json の origin（取ってきた data の出所の記録）: 出所と規約の URL・日付・入力の SHA-256・作り方の script を持つ。</li>
 * </ul>
 * どれも generate_sbom.py が release と CI の試しの一式で確かめるが、file を足した・消した・入れ替えた時に fast の試験で先に赤くする。
 */
class ReleaseBundledComponentsTest {

    private static final Path TABLE = Path.of("scripts", "release", "bundled-components.json");
    private static final Path GROUPS = Path.of("scripts", "release", "maven-groups.txt");
    private static final Path MAVEN_LICENSES = Path.of("scripts", "release", "maven-licenses.json");
    private static final Path IMAGE_LICENSES = Path.of("scripts", "release", "image-licenses.json");
    private static final Path CLAMAV_DOCKERFILE = Path.of("infra", "ecs", "clamav", "Dockerfile");
    private static final Pattern COORDINATE = Pattern.compile("([A-Za-z0-9_.-]+):([A-Za-z0-9_.-]+):([A-Za-z0-9_.+-]+)");
    private static final Path RESOURCES = Path.of("src", "main", "resources");
    /** repo に置いた license の全文の置き場所（src/main/resources の下。JAR では BOOT-INF/classes/licenses/）。 */
    private static final String LICENSE_DIRECTORY = "licenses/";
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
            for (String licenseText : licenseTexts(component)) {
                assertThat(RESOURCES.resolve(licenseText)).as("%s の license の全文の file（src/main/resources の下）", name).isRegularFile();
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

    /**
     * repo に置いた license の全文（src/main/resources/licenses）は、bundled-components.json の licenseText（含まれる物を含む）と
     * maven-licenses.json の texts が指す物と過不足なく一致し、licenses/ の直下に LF・BOM なしで置く（generate_sbom.py は JAR の中の文を読み、
     * 指されない file・無い file で止まる。Windows の checkout でも JAR に同じ byte 列が入るよう、.gitattributes が LF にする）。
     * texts の library は試験の classpath にある（版を上げた時は、その版の公式の文に取り替えて行を直す）。
     */
    @Test
    void licenseの全文の置き場所は表が指すfileと過不足なく一致する() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> referenced = new LinkedHashSet<>();
        for (JsonNode component : mapper.readTree(Files.readString(TABLE, StandardCharsets.UTF_8)).get("components")) {
            referenced.addAll(licenseTexts(component));
        }
        Set<String> classpath = classpath();
        JsonNode texts = mapper.readTree(Files.readString(MAVEN_LICENSES, StandardCharsets.UTF_8)).path("texts");
        assertThat(texts.isArray()).as("maven-licenses.json の texts の配列").isTrue();
        for (JsonNode row : texts) {
            String coordinate = row.path("coordinate").asText();
            assertThat(COORDINATE.matcher(coordinate).matches()).as("texts の「groupId:artifactId:版」の形: %s", coordinate).isTrue();
            assertThat(row.path("source").asText()).as("%s の全文を取った公式の URL", coordinate).startsWith("https://");
            libraryOnClasspath(classpath, coordinate);
            referenced.add(row.path("licenseText").asText());
        }
        // image の application（ClamAV）の license の全文（image-licenses.json の texts と、組み込まれた Rust の部品（crates）の texts。形は
        // imageのapplicationの… と ClamAVに組み込まれる… の試験が見る）
        JsonNode clamav = mapper.readTree(Files.readString(IMAGE_LICENSES, StandardCharsets.UTF_8)).path("clamav");
        clamav.path("texts").forEach(row -> referenced.add(row.path("licenseText").asText()));
        clamav.path("crates").path("rows").forEach(row -> row.path("texts").forEach(text -> referenced.add(text.path("licenseText").asText())));
        // Rust の標準 library の行（rustStandardLibrary）の全文は、上の全文のどれかだけを指す（RustのStandard… の試験が見る）。表の通りに足す
        clamav.path("rustStandardLibrary").path("texts").forEach(text -> referenced.add(text.path("licenseText").asText()));
        assertThat(referenced).as("全文の path は licenses/ の直下の file").allMatch(path -> path.startsWith(LICENSE_DIRECTORY)
                && path.indexOf('/', LICENSE_DIRECTORY.length()) < 0 && !path.contains(".."));

        Set<String> actual = new LinkedHashSet<>();
        try (Stream<Path> list = Files.list(RESOURCES.resolve(LICENSE_DIRECTORY))) {
            for (Path file : list.sorted().toList()) {
                assertThat(file).as("licenses/ の下は file だけ（dir を作らない）").isRegularFile();
                actual.add(LICENSE_DIRECTORY + file.getFileName());
                byte[] bytes = Files.readAllBytes(file);
                String text = new String(bytes, StandardCharsets.UTF_8);
                assertThat(text.startsWith("\uFEFF")).as("%s に BOM が無い", file).isFalse();
                assertThat(text.indexOf('\r')).as("%s の改行は LF（.gitattributes の eol=lf）", file).isNegative();
                assertThat(text).as("%s が空でない", file).isNotBlank();
            }
        }
        Set<String> unreferenced = new LinkedHashSet<>(actual);
        unreferenced.removeAll(referenced);
        Set<String> missing = new LinkedHashSet<>(referenced);
        missing.removeAll(actual);
        assertThat(unreferenced).as("どの表も指さない license の全文（要らなくなった時は消す）").isEmpty();
        assertThat(missing).as("表が指すが repo に無い license の全文").isEmpty();
    }

    /**
     * image-licenses.json（ClamAV の license）の版は、ClamAV の派生 image の base（infra/ecs/clamav/Dockerfile の CLAMAV_BASE。署名を含まない
     * _base の tag）の版と同じ。行は、その版の上流の tag の COPYING.txt と COPYING/ の下の file を、重ならず、取った URL と共に指し、全文は
     * {@code licenses/clamav-<版>-} で始まる。UnRAR の license の行（COPYING/COPYING.unrar）だけが onlyWith: libclamunrar を持つ（image に
     * libclamunrar がある時だけ一覧に入れる）。本体の license は GPL-2.0-only。全文の読め方と image の中身は generate_sbom.py が確かめる。
     */
    @Test
    void imageのapplicationのlicenseの表はClamAVのbaseと同じ版の公式の文を指す() throws Exception {
        Matcher base = Pattern.compile("(?m)^ARG CLAMAV_BASE=clamav/clamav:([0-9]+(?:\\.[0-9]+)+)(?:-[0-9]+)?_base@sha256:[0-9a-f]{64}$")
                .matcher(Files.readString(CLAMAV_DOCKERFILE, StandardCharsets.UTF_8));
        assertThat(base.find()).as("ClamAV の派生 image の base は署名を含まない _base の tag を digest で固定する").isTrue();
        String version = base.group(1);

        JsonNode table = new ObjectMapper().readTree(Files.readString(IMAGE_LICENSES, StandardCharsets.UTF_8));
        List<String> keys = new ArrayList<>();
        table.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).as("image-licenses.json の項目").containsExactlyInAnyOrder("_comment", "clamav");
        JsonNode clamav = table.path("clamav");
        assertThat(clamav.path("version").asText()).as("ClamAV の license の表の版は base の版と同じ（版を上げた時は、その版の文を取り直す）")
                .isEqualTo(version);
        Set<String> files = new LinkedHashSet<>();
        List<String> conditional = new ArrayList<>();
        Pattern license = Pattern.compile("[A-Za-z0-9.+-]+|LicenseRef-[A-Za-z0-9.-]+");
        for (JsonNode row : clamav.path("texts")) {
            String file = row.path("file").asText();
            List<String> fields = new ArrayList<>();
            row.fieldNames().forEachRemaining(fields::add);
            fields.remove("onlyWith");
            assertThat(fields).as("%s の項目", file).containsExactlyInAnyOrder("file", "license", "licenseText", "sha256", "source");
            assertThat(file).as("COPYING.txt か COPYING/ の下の file").matches("COPYING\\.txt|COPYING/COPYING\\.[A-Za-z0-9]+");
            assertThat(files.add(file)).as("同じ file を 2 回書かない: %s", file).isTrue();
            assertThat(row.path("source").asText()).as("%s を取った URL（その版の上流の tag）", file)
                    .isEqualTo("https://raw.githubusercontent.com/Cisco-Talos/clamav/clamav-" + version + "/" + file);
            assertThat(row.path("licenseText").asText()).as("%s の全文の置き場所", file).startsWith(LICENSE_DIRECTORY + "clamav-" + version + "-");
            assertThat(RESOURCES.resolve(row.path("licenseText").asText())).as("%s の全文の file", file).isRegularFile();
            assertThat(sha256(RESOURCES.resolve(row.path("licenseText").asText())))
                    .as("%s の全文の SHA-256 は表の値（取った文を LF にした物。入れ替えた時は、署名を確かめた tarball で clamav_crates.py が書き直す）", file)
                    .isEqualTo(row.path("sha256").asText());
            assertThat(row.path("license").asText()).as("%s の license（SPDX の id か LicenseRef-）", file).matches(license);
            if (row.has("onlyWith")) {
                assertThat(row.path("onlyWith").asText()).as("%s の onlyWith", file).isEqualTo("libclamunrar");
                conditional.add(file);
            }
        }
        assertThat(files).as("本体の license（COPYING.txt）を含む").contains("COPYING.txt");
        assertThat(conditional).as("onlyWith は UnRAR の license の行だけ").containsExactly("COPYING/COPYING.unrar");
        for (JsonNode row : clamav.path("texts")) {
            if (row.path("file").asText().equals("COPYING.txt")) {
                assertThat(row.path("license").asText()).as("ClamAV 本体の license").isEqualTo("GPL-2.0-only");
            }
        }
    }

    /**
     * image-licenses.json の clamav.crates（libclamav に組み込まれる Rust の部品の license。clamav_crates.py が、署名を確かめた上流の release の
     * tarball から作る）は、表の版（= base の版）の tarball を指し、Alpine の x86_64 の musl を対象にし、組み込む crate・組み込まない crate・
     * workspace の member の数の和が Cargo.lock の crate の数と同じで、crate ごとの全文の SHA-256 が repo の file と一致する。式と全文の対応と
     * tarball との一字一句の照合は generate_sbom.py と clamav_crates.py が確かめる。
     */
    @Test
    void ClamAVに組み込まれるcrateの表は表の版のtarballを指し全文のSHA256が一致する() throws Exception {
        JsonNode clamav = new ObjectMapper().readTree(Files.readString(IMAGE_LICENSES, StandardCharsets.UTF_8)).path("clamav");
        String version = clamav.path("version").asText();
        JsonNode crates = clamav.path("crates");
        List<String> keys = new ArrayList<>();
        crates.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).as("clamav.crates の項目（無ければ正式の版の SBOM の生成が止まる）")
                .containsExactlyInAnyOrder("tarball", "cargoLock", "target", "excluded", "rows");
        String url = "https://github.com/Cisco-Talos/clamav/releases/download/clamav-" + version + "/clamav-" + version + ".tar.gz";
        JsonNode tarball = crates.path("tarball");
        assertThat(tarball.path("url").asText()).as("表の版の上流の release の tarball").isEqualTo(url);
        assertThat(tarball.path("signature").asText()).as("tarball の署名").isEqualTo(url + ".sig");
        assertThat(tarball.path("signingKey").asText()).as("署名を確かめた鍵の主鍵の fingerprint").matches("[0-9A-F]{40}");
        assertThat(tarball.path("sha256").asText()).as("tarball の SHA-256").matches(SHA256);
        assertThat(tarball.path("size").asLong()).as("tarball の大きさ").isPositive();
        assertThat(crates.path("target").asText()).as("対象（Alpine の x86_64）").isEqualTo("x86_64-unknown-linux-musl");

        Set<String> seen = new LinkedHashSet<>();
        Pattern standard = Pattern.compile("licenses/spdx-[0-9]+\\.[0-9]+\\.[0-9]+-[A-Za-z0-9.-]+\\.txt");
        for (JsonNode row : crates.path("excluded")) {
            assertThat(seen.add(row.path("name").asText() + "@" + row.path("version").asText())).as("crate を 2 回書かない: %s", row).isTrue();
            assertThat(row.path("reasons").isArray() && !row.path("reasons").isEmpty()).as("組み込まない理由: %s", row).isTrue();
        }
        int included = 0;
        for (JsonNode row : crates.path("rows")) {
            String owner = row.path("name").asText() + "@" + row.path("version").asText();
            assertThat(seen.add(owner)).as("crate を 2 回書かない: %s", owner).isTrue();
            assertThat(row.path("license").asText()).as("%s の license の式", owner).isNotBlank();
            assertThat(row.path("texts").isArray() && !row.path("texts").isEmpty()).as("%s の全文", owner).isTrue();
            for (JsonNode text : row.path("texts")) {
                String path = text.path("licenseText").asText();
                assertThat(path.startsWith(LICENSE_DIRECTORY + "clamav-" + version + "-crate-") || standard.matcher(path).matches())
                        .as("%s の全文の置き場所（crate の文か SPDX の標準の文）: %s", owner, path).isTrue();
                assertThat(sha256(RESOURCES.resolve(path))).as("%s の全文 %s の SHA-256", owner, path).isEqualTo(text.path("sha256").asText());
            }
            included++;
        }
        assertThat(included).as("組み込まれる crate の数").isPositive();
        assertThat(seen.size() + crates.path("cargoLock").path("workspace").size())
                .as("組み込む crate・組み込まない crate・workspace の member の数の和は、Cargo.lock の crate の数")
                .isEqualTo(crates.path("cargoLock").path("packages").asInt());
    }

    /**
     * image-licenses.json の clamav.rustStandardLibrary（libclamav に必ず組み込まれる Rust の標準 library。Cargo.lock に載らないため crates に
     * 無く、人が書く）は、license・copyright・texts だけを持ち、版を書かない（記録が無く、推測しない。NOASSERTION にもしない）。license は
     * MIT AND Apache-2.0 WITH LLVM-exception（std・core・alloc は MIT OR Apache-2.0 だが、一緒に組み込まれる compiler_builtins が MIT と
     * LLVM の例外付きの Apache-2.0 を求めるため、全体を両方の条件にする）で、texts は MIT の全文（adler2 の crate の文）と LLVM の例外付きの
     * Apache-2.0 の全文（linux-raw-sys の crate の文）の 2 つ、既に一式にある全文（ClamAV の license の文か crate の行が指す物）だけを指し、
     * SHA-256 が repo の file と一致する。crates がある時は必ずある（片方だけなら generate_sbom.py が止める）。式と全文の中身の対応と、
     * 式が一覧に書く理由と合うことは generate_sbom.py が確かめる。
     */
    @Test
    void RustのStandardLibraryの行は版を書かず既に一式にあるMITとLLVMの例外付きのApacheの全文を指す() throws Exception {
        JsonNode clamav = new ObjectMapper().readTree(Files.readString(IMAGE_LICENSES, StandardCharsets.UTF_8)).path("clamav");
        assertThat(clamav.has("crates")).as("crates がある（Rust の標準 library の行と対）").isTrue();
        JsonNode library = clamav.path("rustStandardLibrary");
        List<String> keys = new ArrayList<>();
        library.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).as("clamav.rustStandardLibrary の項目（版は書かない）").containsExactlyInAnyOrder("license", "copyright", "texts");
        assertThat(library.path("license").asText()).as("Rust の標準 library の license（compiler_builtins の条件を含む全体）")
                .isEqualTo("MIT AND Apache-2.0 WITH LLVM-exception");
        assertThat(library.path("copyright").asText()).as("Rust の標準 library の著作権者").isNotBlank().doesNotContain("NOASSERTION");

        Set<String> existing = new LinkedHashSet<>();
        clamav.path("texts").forEach(row -> existing.add(row.path("licenseText").asText()));
        clamav.path("crates").path("rows").forEach(row -> row.path("texts").forEach(text -> existing.add(text.path("licenseText").asText())));
        Map<String, List<String>> licenses = new TreeMap<>();
        Set<String> paths = new LinkedHashSet<>();
        for (JsonNode text : library.path("texts")) {
            List<String> names = new ArrayList<>();
            text.path("licenses").forEach(name -> names.add(name.asText()));
            String path = text.path("licenseText").asText();
            licenses.put(path, names);
            assertThat(paths.add(path)).as("全文を 2 回指さない: %s", path).isTrue();
            assertThat(existing).as("既に一式にある全文（新しい全文の file を置かない）").contains(path);
            assertThat(sha256(RESOURCES.resolve(path))).as("Rust の標準 library の全文 %s の SHA-256", path).isEqualTo(text.path("sha256").asText());
        }
        assertThat(licenses).as("MIT の全文と、LLVM の例外付きの Apache-2.0 の全文（中身から分かる license）").isEqualTo(Map.of(
                LICENSE_DIRECTORY + "clamav-1.4.7-crate-adler2-2.0.1-LICENSE-MIT.txt", List.of("MIT"),
                LICENSE_DIRECTORY + "clamav-1.4.7-crate-linux-raw-sys-0.4.13-LICENSE-Apache-2.0_WITH_LLVM-exception.txt",
                List.of("Apache-2.0", "Apache-2.0 WITH LLVM-exception")));
    }

    /** component と、その中に含まれる物（bundled）の licenseText（null でない物。path 1 つか、path の配列）。 */
    private static List<String> licenseTexts(JsonNode component) {
        List<String> found = new ArrayList<>();
        List<JsonNode> parts = new ArrayList<>(List.of(component));
        component.path("bundled").forEach(parts::add);
        for (JsonNode part : parts) {
            JsonNode licenseText = part.path("licenseText");
            if (licenseText.isArray()) {
                assertThat(licenseText.isEmpty()).as("%s の licenseText の配列が空でない", part.path("name").asText()).isFalse();
                licenseText.forEach(path -> found.add(path.asText()));
            } else if (!licenseText.isNull() && !licenseText.isMissingNode()) {
                found.add(licenseText.asText());
            }
        }
        return found;
    }

    /**
     * maven-licenses.json の sources（license が GPL・LGPL・AGPL・EPL・MPL・CDDL・EUPL・CPL・OSL・Sleepycat の系統の library の source の
     * 入手先。利用者の決定 D7）は、coordinate と urls だけを持ち、試験の classpath の library を指し、coordinate の版を含む重ならない https
     * の URL を 1 つ以上持つ。Maven Central の URL は、その coordinate の sources の JAR の置き場所と一字一句同じ（入手先の無い対象の library
     * は試しでも止め、使われない行も generate_sbom.py が止める）。
     */
    @Test
    void sourceの入手先の表はclasspathのlibraryを指しhttpsのURLを持つ() throws Exception {
        Set<String> classpath = classpath();
        JsonNode sources = new ObjectMapper().readTree(Files.readString(MAVEN_LICENSES, StandardCharsets.UTF_8)).path("sources");
        assertThat(sources.isArray()).as("maven-licenses.json の sources の配列").isTrue();
        Set<String> coordinates = new LinkedHashSet<>();
        for (JsonNode row : sources) {
            String coordinate = row.path("coordinate").asText();
            List<String> fields = new ArrayList<>();
            row.fieldNames().forEachRemaining(fields::add);
            assertThat(fields).as("%s の項目", coordinate).containsExactlyInAnyOrder("coordinate", "urls");
            assertThat(COORDINATE.matcher(coordinate).matches()).as("sources の「groupId:artifactId:版」の形: %s", coordinate).isTrue();
            assertThat(coordinates.add(coordinate)).as("同じ coordinate を 2 回書かない: %s", coordinate).isTrue();
            String[] parts = coordinate.split(":");
            String central = "https://repo1.maven.org/maven2/" + parts[0].replace('.', '/') + "/" + parts[1] + "/" + parts[2] + "/"
                    + parts[1] + "-" + parts[2] + "-sources.jar";
            List<String> urls = new ArrayList<>();
            row.path("urls").forEach(url -> urls.add(url.asText()));
            assertThat(urls).as("%s の入手先の URL", coordinate).isNotEmpty().doesNotHaveDuplicates()
                    .allMatch(url -> url.startsWith("https://") && !url.contains(" ") && url.contains(parts[2]))
                    .allMatch(url -> !url.startsWith("https://repo1.maven.org/maven2/") || url.equals(central));
            libraryOnClasspath(classpath, coordinate);
        }
    }

    /**
     * 取ってきた data の出所の記録（bundled-components.json の origin。SBOM には出さない）は、出所と規約の https の URL・規約の改定日・取得日
     * （版と同じ）・入力の file ごとの SHA-256・作り方（repo の script）・変換の規則を持つ。
     */
    @Test
    void 取ってきたdataのoriginは出所と取得日と入力のSHA256と作り方を持つ() throws Exception {
        Pattern date = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
        int count = 0;
        for (JsonNode component : new ObjectMapper().readTree(Files.readString(TABLE, StandardCharsets.UTF_8)).get("components")) {
            JsonNode origin = component.path("origin");
            if (origin.isMissingNode()) {
                continue;
            }
            count++;
            String name = component.path("name").asText();
            List<String> fields = new ArrayList<>();
            origin.fieldNames().forEachRemaining(fields::add);
            assertThat(fields).as("%s の origin の項目", name)
                    .containsExactlyInAnyOrder("provider", "url", "terms", "termsRevised", "fetchedOn", "inputs", "build", "rules");
            assertThat(origin.path("provider").asText()).as("%s の出所", name).isNotBlank();
            assertThat(origin.path("url").asText()).as("%s の出所の URL", name).startsWith("https://");
            assertThat(origin.path("terms").asText()).as("%s の規約の URL", name).startsWith("https://");
            assertThat(origin.path("termsRevised").asText()).as("%s の規約の改定日", name).matches(date);
            assertThat(origin.path("fetchedOn").asText()).as("%s の取得日（版と同じ）", name).matches(date)
                    .isEqualTo(component.path("version").asText());
            JsonNode inputs = origin.path("inputs");
            assertThat(inputs.isObject() && !inputs.isEmpty()).as("%s の入力", name).isTrue();
            inputs.fields().forEachRemaining(input -> assertThat(input.getValue().asText()).as("%s の %s の SHA-256", name, input.getKey())
                    .matches(SHA256));
            Matcher script = Pattern.compile("\\bpython3 -I (scripts/data/[A-Za-z0-9_]+\\.py)\\b").matcher(origin.path("build").asText());
            assertThat(script.find()).as("%s の作り方は repo の scripts/data の script", name).isTrue();
            assertThat(Path.of(script.group(1))).as("%s の作り方の script", name).isRegularFile();
            assertThat(origin.path("rules").asText()).as("%s の変換の規則", name).isNotBlank();
        }
        assertThat(count).as("origin を持つ物（駅名の data）").isPositive();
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

    @Test
    void Mavenのlicenseの表は試験のclasspathのJARの隣のpomと親のpomに一字一句一致する() throws Exception {
        Set<String> classpath = classpath();
        JsonNode libraries = new ObjectMapper().readTree(Files.readString(MAVEN_LICENSES, StandardCharsets.UTF_8)).path("libraries");
        assertThat(libraries.isArray() && !libraries.isEmpty()).as("libraries の配列").isTrue();
        Set<String> coordinates = new LinkedHashSet<>();
        for (JsonNode row : libraries) {
            String coordinate = row.path("coordinate").asText();
            assertThat(COORDINATE.matcher(coordinate).matches()).as("「groupId:artifactId:版」の形: %s", coordinate).isTrue();
            assertThat(coordinates.add(coordinate)).as("同じ coordinate を 2 回書かない: %s", coordinate).isTrue();
            Path jar = jarOnClasspath(classpath, coordinate);
            Path repository = repositoryOf(jar, coordinate);
            Path pom = pomPath(repository, coordinate);
            assertThat(pom).as("%s: Maven の repository に pom が無い", coordinate).isRegularFile();
            Licensed found;
            try (InputStream stream = Files.newInputStream(pom)) {
                found = licensedPom(repository, coordinate, parse(stream).getDocumentElement());
            }
            assertThat(row.path("declaredIn").asText()).as("%s の license を書いている pom", coordinate).isEqualTo(found.coordinate());
            assertThat(rowLicenses(row)).as("%s の licenses（%s の pom の name と url）", coordinate, found.coordinate())
                    .isEqualTo(found.licenses());
        }
    }

    /**
     * nested の行（JAR に含まれる license の無い pom.xml の license）を、試験の classpath の含める JAR に照らす。根拠が pom の行は、含まれる
     * pom.xml の親を Maven の repository で辿って license を書いた最初の pom と、Bundle-License の行は、含める JAR の MANIFEST の
     * Bundle-License（各項の名前と link）と、一字一句一致する。どちらも、含まれる pom.xml が JAR にあり、版が同じで、license を書いていない。
     * Bundle-License の行は、bundle の宣言が含めた部品に及ぶという読みに頼るので、含まれる部品の groupId と版が含める JAR と同じ物だけ。
     */
    @Test
    void Mavenのlicenseの表のnestedは含めるJARの中のpomとMANIFESTと親のpomに一字一句一致する() throws Exception {
        Set<String> classpath = classpath();
        JsonNode nested = new ObjectMapper().readTree(Files.readString(MAVEN_LICENSES, StandardCharsets.UTF_8)).path("nested");
        assertThat(nested.isArray()).as("nested の配列").isTrue();
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode row : nested) {
            String coordinate = row.path("coordinate").asText();
            String container = row.path("in").asText();
            String evidence = row.path("evidence").asText();
            String declaredIn = row.path("declaredIn").asText();
            var parts = COORDINATE.matcher(coordinate);
            assertThat(parts.matches()).as("「groupId:artifactId:版」の形: %s", coordinate).isTrue();
            var outer = COORDINATE.matcher(container);
            assertThat(outer.matches()).as("in の形: %s", container).isTrue();
            assertThat(keys.add(container + " " + coordinate)).as("同じ行を 2 回書かない: %s（%s）", coordinate, container).isTrue();
            Path jar = jarOnClasspath(classpath, container);
            try (JarFile file = new JarFile(jar.toFile())) {
                String base = "META-INF/maven/" + parts.group(1) + "/" + parts.group(2) + "/";
                JarEntry entry = file.getJarEntry(base + "pom.xml");
                assertThat(entry).as("%s の中に %s の pom.xml が無い", container, coordinate).isNotNull();
                Element project;
                try (InputStream stream = file.getInputStream(entry)) {
                    project = parse(stream).getDocumentElement();
                }
                String version = text(project, "version");
                if (version.isEmpty() && child(project, "parent") != null) {
                    version = text(child(project, "parent"), "version");
                }
                JarEntry properties = file.getJarEntry(base + "pom.properties");
                if (properties != null) {
                    Properties values = new Properties();
                    try (InputStream stream = file.getInputStream(properties)) {
                        values.load(stream);
                    }
                    version = values.getProperty("version", version).strip();
                }
                assertThat(version).as("%s の中の %s の版", container, coordinate).isEqualTo(parts.group(3));
                assertThat(licenses(project)).as("%s の pom.xml に license がある（行は要らない）", coordinate).isEmpty();
                if ("pom".equals(evidence)) {
                    Licensed found = licensedPom(repositoryOf(jar, container), coordinate, project);
                    assertThat(declaredIn).as("%s の license を書いている pom", coordinate).isEqualTo(found.coordinate());
                    assertThat(rowLicenses(row)).as("%s の licenses（%s の pom の name と url）", coordinate, found.coordinate())
                            .isEqualTo(found.licenses());
                } else {
                    assertThat(evidence).as("%s の根拠は pom か Bundle-License", coordinate).isEqualTo("Bundle-License");
                    assertThat(declaredIn).as("%s の Bundle-License を持つ JAR", coordinate).isEqualTo(container);
                    assertThat(List.of(parts.group(1), parts.group(3)))
                            .as("%s の Bundle-License を根拠にできるのは、groupId と版が %s と同じ部品だけ", coordinate, container)
                            .isEqualTo(List.of(outer.group(1), outer.group(3)));
                    String header = file.getManifest() == null ? null : file.getManifest().getMainAttributes().getValue("Bundle-License");
                    assertThat(header).as("%s の MANIFEST の Bundle-License", container).isNotNull();
                    assertThat(rowLicenses(row)).as("%s の licenses（%s の Bundle-License の名前と link）", coordinate, container)
                            .isEqualTo(bundleLicenses(header));
                }
            }
        }
    }

    /** license を書いている pom の coordinate と、その licenses の name と url。 */
    private record Licensed(String coordinate, List<List<String>> licenses) {
    }

    /** project（coordinate の pom）から親の pom を Maven の repository で辿り、license を書いた最初の pom を返す（Maven の継承と同じ）。 */
    private static Licensed licensedPom(Path repository, String coordinate, Element project) throws Exception {
        String current = coordinate;
        for (int depth = 0; depth < 20; depth++) {
            List<List<String>> licenses = licenses(project);
            if (!licenses.isEmpty()) {
                return new Licensed(current, licenses);
            }
            Element parent = child(project, "parent");
            assertThat(parent).as("%s: 親を辿っても license を書いた pom が無い（表に書く物ではない）", coordinate).isNotNull();
            current = text(parent, "groupId") + ":" + text(parent, "artifactId") + ":" + text(parent, "version");
            assertThat(COORDINATE.matcher(current).matches()).as("%s: 親の pom の coordinate を読めない: %s", coordinate, current).isTrue();
            Path pom = pomPath(repository, current);
            assertThat(pom).as("%s: Maven の repository に %s の pom が無い", coordinate, current).isRegularFile();
            try (InputStream stream = Files.newInputStream(pom)) {
                project = parse(stream).getDocumentElement();
            }
        }
        throw new AssertionError(coordinate + ": 親の pom を辿り過ぎる");
    }

    private static List<List<String>> licenses(Element project) {
        List<List<String>> licenses = new ArrayList<>();
        Element block = child(project, "licenses");
        if (block != null) {
            for (Element license : children(block, "license")) {
                licenses.add(List.of(text(license, "name"), text(license, "url")));
            }
        }
        return licenses;
    }

    private static List<List<String>> rowLicenses(JsonNode row) {
        List<List<String>> licenses = new ArrayList<>();
        row.path("licenses").forEach(license -> licenses.add(List.of(license.path("name").asText(), license.path("url").asText())));
        return licenses;
    }

    /** Bundle-License の各項（「名前;link=...」を , で並べた物）の名前と link。generate_sbom.py の from_manifest と同じ読み方。 */
    private static List<List<String>> bundleLicenses(String header) {
        List<List<String>> licenses = new ArrayList<>();
        for (String clause : header.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")) {
            String[] parts = clause.split(";");
            String link = "";
            for (int i = 1; i < parts.length; i++) {
                int equals = parts[i].indexOf('=');
                if (equals > 0 && parts[i].substring(0, equals).strip().equals("link")) {
                    link = unquoted(parts[i].substring(equals + 1));
                }
            }
            licenses.add(List.of(unquoted(parts[0]), link));
        }
        return licenses;
    }

    private static String unquoted(String value) {
        return value.strip().replaceAll("^\"+|\"+$", "");
    }

    /**
     * coordinate の library が試験の classpath にある: その JAR そのものか、classpath の JAR に含まれる物（META-INF/maven の下の
     * pom.properties の版が同じ物。generate_sbom.py は含まれる物にも texts・sources の行を許す）。
     */
    private static void libraryOnClasspath(Set<String> classpath, String coordinate) throws IOException {
        String[] parts = coordinate.split(":");
        String suffix = "/" + parts[0].replace('.', '/') + "/" + parts[1] + "/" + parts[2] + "/" + parts[1] + "-" + parts[2] + ".jar";
        boolean found = classpath.stream().anyMatch(entry -> entry.endsWith(suffix));
        String entryName = "META-INF/maven/" + parts[0] + "/" + parts[1] + "/pom.properties";
        for (Iterator<String> it = classpath.iterator(); !found && it.hasNext(); ) {
            String entry = it.next();
            if (!entry.endsWith(".jar")) {
                continue;
            }
            try (JarFile file = new JarFile(localPath(entry).toFile())) {
                JarEntry properties = file.getJarEntry(entryName);
                if (properties != null) {
                    Properties values = new Properties();
                    try (InputStream stream = file.getInputStream(properties)) {
                        values.load(stream);
                    }
                    found = parts[2].equals(values.getProperty("version"));
                }
            }
        }
        assertThat(found).as("%s: 試験の classpath に …%s も、それを含む JAR も無い（版を上げた・使わなくなった時は行を直す）", coordinate, suffix)
                .isTrue();
    }

    /** 試験の classpath の、coordinate の JAR（Maven の置き場所の {@code <groupId>/<artifactId>/<版>/<artifactId>-<版>.jar}）。 */
    private static Path jarOnClasspath(Set<String> classpath, String coordinate) {
        String[] parts = coordinate.split(":");
        String suffix = "/" + parts[0].replace('.', '/') + "/" + parts[1] + "/" + parts[2] + "/" + parts[1] + "-" + parts[2] + ".jar";
        Path jar = classpath.stream().filter(entry -> entry.endsWith(suffix)).findFirst().map(ReleaseBundledComponentsTest::localPath).orElse(null);
        assertThat(jar).as("%s: 試験の classpath に …%s が無い（版を上げた・使わなくなった時は行を直す）", coordinate, suffix).isNotNull();
        return jar;
    }

    /** coordinate の JAR の path から、Maven の repository の根。 */
    private static Path repositoryOf(Path jar, String coordinate) {
        Path repository = jar;
        for (int up = coordinate.split(":")[0].split("\\.").length + 3; up > 0; up--) {
            repository = repository.getParent();
        }
        return repository;
    }

    private static Path pomPath(Path repository, String coordinate) {
        String[] parts = coordinate.split(":");
        return repository.resolve(Path.of(parts[0].replace('.', '/'), parts[1], parts[2], parts[1] + "-" + parts[2] + ".pom"));
    }

    /** 試験の classpath の項目（path か、MANIFEST.MF の場所から得た file: の URL）を file の path にする。 */
    private static Path localPath(String entry) {
        return Path.of(entry.startsWith("file:") ? entry.substring("file:".length()).replaceFirst("^/+(?=[A-Za-z]:)", "") : entry);
    }

    /** pom を読む（DTD と外の実体は読まない）。 */
    private static Document parse(InputStream stream) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(stream);
    }

    /** 直下の子の要素（Maven の継承と同じく、孫の要素は見ない）。 */
    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(element.getLocalName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static Element child(Element parent, String name) {
        List<Element> found = children(parent, name);
        return found.isEmpty() ? null : found.get(0);
    }

    private static String text(Element parent, String name) {
        Element element = child(parent, name);
        return element == null ? "" : element.getTextContent().strip();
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
