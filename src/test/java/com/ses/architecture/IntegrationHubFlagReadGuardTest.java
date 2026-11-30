package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-D03（feature-enablement-console design §9.3・review P3-15）: NF05 の開閉の flag（{@code getPublicApi().getEnabled()}・
 * {@code getExternalTransport().getEnabled()}）は起動時の値で、実行時の判定は {@code IntegrationHubRuntimeSwitch}（起動時の値 AND
 * 実効値）だけが読む。flag を直接読めるのは、{@code @Conditional} の条件（property 名を Binder で読む）・起動時の検査・runtime switch・
 * property の源の開閉の値だけに固定する（file ごとの件数）。開いた時に残した指紋の property 名は
 * {@code IntegrationHubStoredFingerprints}（と、写す側の起動の前の読取り）だけが書く（ENT-FE-C2。決定 ID・承認 digest の設定は無い）。
 * 公開の定数（{@code BOOT_FINGERPRINT}・{@code BOOT_PREFIX}）・{@code fromBootProperties}・entity と snapshot の指紋の getter を経る読取りも、
 * 許した file だけに固定する（ENT-FE-C2b。文字列の検査だけでは、定数・getter を使う読取りを見逃す）。
 */
class IntegrationHubFlagReadGuardTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    private static final Pattern FLAG_READ = Pattern.compile(
            "getPublicApi\\(\\)\\s*\\.\\s*getEnabled\\(\\)|getExternalTransport\\(\\)\\s*\\.\\s*getEnabled\\(\\)");
    /** 無くした承認の値の getter と、開いた時に残した指紋の property 名。 */
    private static final Pattern APPROVAL_MEMBER = Pattern.compile("\\b(decisionId|approvalDigest)\\b");
    private static final Pattern FINGERPRINT_LITERAL = Pattern.compile("nf05-boot\\.|\\.config-fingerprint");

    /** flag を直接読んでよい file と件数（理由）。 */
    private static final Map<String, Integer> ALLOWED_FLAG_READS = Map.of(
            // 実行時の判定の唯一の入口（起動時の値の読取り）
            "com/ses/featureenablement/nf05/IntegrationHubRuntimeSwitch.java", 2,
            // property の源の開閉の値（{@code FeatureSwitches} の property の源。DB の源では使わない）
            "com/ses/config/feature/FeatureSwitchProperties.java", 2,
            // 起動時の検査（起動の前の読取りが写した指紋との照合）
            "com/ses/config/integrationhub/IntegrationHubProductionEnablementPolicy.java", 2,
            // 起動時の connector の構成（Tomcat の connector は起動の時に1回だけ作る）
            "com/ses/config/integrationhub/ExternalApiTomcatConfiguration.java", 2,
            // 起動時の検査（ApplicationReadyEvent の法人の未解決。property の源の NF05 と copilot）
            "com/ses/config/LegalEntityReadinessStartupValidator.java", 2);

    /** 呼出しを分けた {@code getEnabled()}（{@code var t = p.getExternalTransport(); t.getEnabled()}。review rb-fe-d P3-5）。 */
    private static final Pattern ANY_GET_ENABLED = Pattern.compile("\\.getEnabled\\(\\)");
    private static final Pattern BOOT_OPEN_CALL = Pattern.compile(
            "IntegrationHubRuntimeSwitch\\s*\\.\\s*(inbound|outbound)BootOpen\\(");
    private static final Pattern FLAG_LITERAL = Pattern.compile(
            "integration\\.hub\\.(public-api|external-transport)\\.enabled");

    /** 起動時の値を直接読んでよい file と件数（理由。review rb-fe-d P3-5）。 */
    private static final Map<String, Integer> ALLOWED_BOOT_OPEN_CALLS = Map.of(
            // 起動時の値を実行時条件にする（画面の「この起動では閉」）
            "com/ses/featureenablement/nf05/IntegrationHubBootConditions.java", 2,
            // barrier の起動時の経路（bootEnabled）
            "com/ses/service/integrationhub/IntegrationHubOutboundStartupBarrier.java", 1);
    // 起動時から閉（LB 遮断）と実行時の閉鎖の区別は IntegrationHubRuntimeSwitch.inboundClosedSinceBoot の1か所にまとめ、
    // 監査の境界と backup の静止の filter はそれを呼ぶ（review rb-fe-d P2-N1）

    /** flag の property 名の文字列を書いてよい file（{@code @Conditional} の条件・起動の前の読取り・目録の名前・property の源）。 */
    private static final java.util.Set<String> ALLOWED_FLAG_LITERALS = java.util.Set.of(
            "com/ses/config/feature/Feature.java",
            "com/ses/config/feature/FeatureSwitchProperties.java",
            "com/ses/featureenablement/nf05/IntegrationHubEnablementBootResolver.java",
            "com/ses/featureenablement/nf05/IntegrationHubRuntimeSwitch.java",
            "com/ses/service/integrationhub/IntegrationHubDeliverySchedulingCondition.java",
            "com/ses/service/integrationhub/IntegrationHubInboundCondition.java",
            "com/ses/service/integrationhub/IntegrationHubOutboundCondition.java",
            "com/ses/service/integrationhub/IntegrationHubRetentionPurgeCondition.java",
            "com/ses/service/integrationhub/IntegrationHubTransportModeCondition.java");

    @Test
    void properties型を使うfileのgetEnabledと起動時の値の呼出しとflagのproperty名は許した箇所だけ() throws IOException {
        Map<String, Integer> getEnabled = new TreeMap<>();
        Map<String, Integer> bootOpen = new TreeMap<>();
        List<String> literals = new ArrayList<>();
        for (Path file : javaFiles()) {
            String source = read(file);
            String name = relative(file);
            if (source.contains("IntegrationHubExternalApiProperties")) {
                int count = count(ANY_GET_ENABLED, source);
                if (count > 0) {
                    getEnabled.put(name, count);
                }
            }
            int calls = count(BOOT_OPEN_CALL, source);
            if (calls > 0 && !name.equals("com/ses/featureenablement/nf05/IntegrationHubRuntimeSwitch.java")) {
                bootOpen.put(name, calls);
            }
            if (FLAG_LITERAL.matcher(source).find() && !ALLOWED_FLAG_LITERALS.contains(name)) {
                literals.add(name);
            }
        }
        assertThat(getEnabled).as("分けて書いた getEnabled() も runtime switch を通す").isEqualTo(new TreeMap<>(ALLOWED_FLAG_READS));
        assertThat(bootOpen).as("起動時の値の直接の読取り").isEqualTo(new TreeMap<>(ALLOWED_BOOT_OPEN_CALLS));
        assertThat(literals).as("environment.getProperty 等で flag を読まない").isEmpty();
    }

    @Test
    void NF05のflagを直接読むのは起動時の検査とruntime_switchとpropertyの源だけ() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        for (Path file : javaFiles()) {
            int count = count(FLAG_READ, read(file));
            if (count > 0) {
                found.put(relative(file), count);
            }
        }
        assertThat(found).as("実行時の NF05 の判定は IntegrationHubRuntimeSwitch を通す（design §9.3）")
                .isEqualTo(new TreeMap<>(ALLOWED_FLAG_READS));
    }

    @Test
    void NF05は決定IDと承認digestを持たず残した指紋のproperty名を書くのは1つのclassだけ() throws IOException {
        List<String> approval = new ArrayList<>();
        List<String> literals = new ArrayList<>();
        for (Path file : javaFiles()) {
            String source = JavaSourceText.withoutComments(read(file));
            String name = relative(file);
            if ((name.startsWith("com/ses/config/integrationhub/") || name.startsWith("com/ses/featureenablement/nf05/"))
                    && APPROVAL_MEMBER.matcher(source).find()) {
                approval.add(name);
            }
            if (FINGERPRINT_LITERAL.matcher(source).find()
                    && !name.equals("com/ses/config/integrationhub/IntegrationHubStoredFingerprints.java")) {
                literals.add(name);
            }
        }
        assertThat(approval).as("NF05 の承認の値（決定 ID・承認 digest）は無い").isEmpty();
        assertThat(literals).as("残した指紋は IntegrationHubStoredFingerprints を通す").isEmpty();
    }

    /** 残した指紋・起動の判定の結果へ至る定数・method・getter（名前 → 許した file）。 */
    private static final Map<String, java.util.Set<String>> ALLOWED_FINGERPRINT_ACCESS = Map.of(
            // 起動の前の読取りが写した値の property 名の定数
            "BOOT_FINGERPRINT(?:_FORMAT)?", java.util.Set.of(
                    "com/ses/config/integrationhub/IntegrationHubStoredFingerprints.java",
                    "com/ses/featureenablement/nf05/IntegrationHubEnablementBootResolver.java"),
            "BOOT_PREFIX", java.util.Set.of(
                    "com/ses/config/integrationhub/IntegrationHubStoredFingerprints.java",
                    "com/ses/featureenablement/nf05/IntegrationHubEnablementBootResolver.java",
                    // 起動の判定の結果（.result）だけを読む
                    "com/ses/featureenablement/nf05/IntegrationHubBootConditions.java",
                    "com/ses/featureenablement/nf05/IntegrationHubBootDecisionRecorder.java",
                    "com/ses/featureenablement/nf05/IntegrationHubBootFingerprints.java"),
            "fromBootProperties", java.util.Set.of(
                    "com/ses/config/integrationhub/IntegrationHubStoredFingerprints.java",
                    "com/ses/config/integrationhub/IntegrationHubExternalApiProperties.java",
                    "com/ses/config/integrationhub/IntegrationHubProductionEnablementPolicy.java",
                    "com/ses/featureenablement/nf05/IntegrationHubBootFingerprints.java"),
            // 開放状態の行（entity）の getter と setter、JDBC の列名
            "[gs]etConfigFingerprint(?:Format)?", java.util.Set.of(
                    "com/ses/featureenablement/state/FeatureEnablementSnapshotLoader.java",
                    "com/ses/featureenablement/service/FeatureEnablementServiceImpl.java"),
            "config_fingerprint(?:_format)?", java.util.Set.of(
                    "com/ses/featureenablement/nf05/IntegrationHubEnablementBootResolver.java",
                    "com/ses/featureenablement/service/FeatureEnablementServiceImpl.java"),
            // snapshot の開放状態の指紋（configFingerprint() は評価の結果も同じ名前を持つ。呼出しと method 参照）。名前だけで探すため、同じ
            // 名前の無関係の method も数えるが、今の該当は下の file だけで、足す時に意味を確かめられるため、そのままにする
            "configFingerprint(?:Format)?(?=\\s*\\()|(?<=::\\s{0,8})configFingerprint(?:Format)?", java.util.Set.of(
                    "com/ses/featureenablement/condition/FeatureEvaluation.java",
                    "com/ses/featureenablement/nf05/IntegrationHubBootFingerprints.java",
                    "com/ses/featureenablement/nf05/IntegrationHubEnablementConditions.java",
                    "com/ses/featureenablement/service/FeatureEnablementOpenPreviewService.java",
                    "com/ses/featureenablement/service/FeatureEnablementServiceImpl.java"));

    private static Map<String, List<String>> fingerprintAccess(String name, String source) {
        Map<String, List<String>> found = new TreeMap<>();
        String code = JavaSourceText.withoutComments(source);
        ALLOWED_FINGERPRINT_ACCESS.forEach((member, allowed) -> {
            Matcher matcher = Pattern.compile("(?<![\\w])(" + member + ")(?!\\w)").matcher(code);
            while (!allowed.contains(name) && matcher.find()) {
                found.computeIfAbsent(name, key -> new ArrayList<>()).add(matcher.group(1));
            }
        });
        return found;
    }

    @Test
    void 残した指紋と起動の判定の結果は公開の定数とgetterを経る読取りも許したfileだけ() throws IOException {
        Map<String, List<String>> found = new TreeMap<>();
        java.util.Set<String> seen = new java.util.TreeSet<>();
        for (Path file : javaFiles()) {
            String name = relative(file);
            found.putAll(fingerprintAccess(name, read(file)));
            seen.add(name);
        }
        assertThat(found).as("残した指紋は IntegrationHubStoredFingerprints と、照合する所（評価器・起動の条件）だけが読む").isEmpty();
        ALLOWED_FINGERPRINT_ACCESS.values().forEach(allowed -> assertThat(seen).as("許した file が実在する").containsAll(allowed));
    }

    /** 走査が、定数の直接の参照・static import・getter・method 参照・列名を検出すること。 */
    @Test
    void 走査は公開の定数とgetterとmethod参照と列名の読取りを検出する() {
        String name = "com/ses/other/Reader.java";
        for (String source : List.of(
                "environment.getProperty(IntegrationHubStoredFingerprints.BOOT_PREFIX + \"inbound\")",
                "import static com.ses.config.integrationhub.IntegrationHubStoredFingerprints.BOOT_FINGERPRINT;",
                "x = prefix + BOOT_FINGERPRINT_FORMAT;",
                "IntegrationHubEnablementBootResolver.BOOT_PREFIX",
                "IntegrationHubStoredFingerprints.fromBootProperties(environment)",
                "map(IntegrationHubStoredFingerprints::fromBootProperties)",
                "row.getConfigFingerprint()", "rows.map(FeatureEnablementState::getConfigFingerprintFormat)",
                "row.setConfigFingerprint(value)", "snapshot.unit(feature).configFingerprint()",
                "unit.configFingerprintFormat ()", "\"SELECT config_fingerprint FROM t_feature_enablement_state\"",
                // ENT-FE-C3: method 参照と、文字列の中の // の後ろ
                "units.map(FeatureEnablementSnapshot.UnitView::configFingerprint)", "map(UnitView:: configFingerprintFormat)",
                "String url = \"https://example.invalid\"; x = unit.configFingerprint();")) {
            assertThat(fingerprintAccess(name, source)).as(source).containsKey(name);
        }
        for (String source : List.of("/** {@code BOOT_PREFIX} */", "// row.getConfigFingerprint()",
                "boolean hasConfigFingerprint(Feature feature)", "String configFingerprintValue;",
                "String text = \"see // row\"; // unit.configFingerprint()", "map(Other::configFingerprintValue)")) {
            assertThat(fingerprintAccess(name, source)).as(source).isEmpty();
        }
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static String relative(Path file) {
        return MAIN.relativize(file).toString().replace('\\', '/');
    }

    private static int count(Pattern pattern, String source) {
        Matcher matcher = pattern.matcher(source);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
