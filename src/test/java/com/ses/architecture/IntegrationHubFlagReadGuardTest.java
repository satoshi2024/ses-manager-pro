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
            String source = read(file).replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ");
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
