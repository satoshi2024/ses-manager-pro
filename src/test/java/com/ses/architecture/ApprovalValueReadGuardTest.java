package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 画面で変える設定と、dev・test だけの配備の設定の値を読んでよい場所を固定する（feature-enablement-console design §8.5 の 1。review
 * P3-15。FE-C01・ENT-FE-C2・C3）。
 *
 * <p>NF06 の取込元の許可の名単（{@code ImportAdmissionProperties}）と、NF07 の本人請求の設定（{@code PrivacyFeatureProperties.Dsar} の回答の
 * 日数・開示する資料を保存する期間・本人確認の手順書の名称）は、prod では画面で変える設定で、配備の設定の値は dev・test の property の源だけ
 * が使う。読む側が properties の getter を直接呼ぶと、DB の源で空の値を読み続けても誰も気付かない。そこで src/main を走査し、守る型ごとに、
 * その型で宣言した変数・field・引数（{@code 型 名前}）の getter と method 参照を呼んでよい file を固定する。本人請求の getter は名前で探す
 * （{@code PrivacyFeatureProperties.Dsar} の getter。他の型に同名が無い）。</p>
 *
 * <p>NF05 は承認の値を持たず、開いた時に残した指紋は {@code IntegrationHubStoredFingerprints} だけを経る
 * （{@code IntegrationHubFlagReadGuardTest}）。</p>
 */
class ApprovalValueReadGuardTest {

    private static final Path MAIN = Paths.get("src/main/java");

    /** 守る型（単純名）と、getter を呼んでよい file（src/main/java からの相対の path）。 */
    private static final List<GuardedType> GUARDED = List.of(
            // NF06 の取込元の許可の名単（配備の設定の値は dev・test の property の源だけ。ENT-FE-C2）
            new GuardedType("ImportAdmissionProperties", "get\\w+",
                    Set.of("com/ses/importcenter/metadata/ImportAdmissionProperties.java",
                            "com/ses/importcenter/metadata/ImportAdmissionSettingSource.java")));

    /** 本人請求の設定の getter（property の源だけが読む。method 参照も）。 */
    private static final Pattern DSAR_VALUE_GETTER = Pattern.compile(
            "(?:\\.|::)\\s*(getDueDays|getPackageMaxAge|getIdentityRuleRef)\\b");
    /**
     * 本人請求の設定の getter を呼んでよい file。{@code PrivacyRequest#getIdentityRuleRef}（本人確認の時の記録の列）は同名のため、その列を
     * 読む2つの service だけを許す（名前で探す走査の見落としではなく、意味の違う読取り）。
     */
    private static final Set<String> DSAR_VALUE_READERS = Set.of(
            "com/ses/privacy/production/PrivacyFeatureProperties.java",
            "com/ses/privacy/production/dsar/PrivacyDsarSettingSource.java",
            "com/ses/privacy/production/dsar/PrivacyRequestService.java",
            "com/ses/privacy/production/dsar/PrivacyExportPackageService.java");

    /**
     * 設定の property 名の直接の読取り（{@code @Value("${privacy.dsar.due-days…}")}・{@code Environment#getProperty("privacy.dsar…")}・
     * NF06 の名単と、廃止した {@code privacy.approval.*}。review rb-fe-c P3-5）。{@code @ConfigurationProperties(prefix = …)} は数えない。
     */
    static final Pattern PROPERTY_READ = Pattern.compile("(?:@Value\\s*\\(\\s*\"\\$\\{\\s*|getProperty\\s*\\(\\s*\")"
            + "(privacy\\.(?:approval\\.|dsar\\.due-days|dsar\\.package-max-age|dsar\\.identity-rule-ref)[\\w.-]*"
            + "|app\\.import-center\\.admission\\.[\\w.-]*)");

    @Test
    void 設定の値のpropertiesのgetterを呼ぶのはpropertyの源だけである() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path file : javaFiles()) {
            String relative = MAIN.relativize(file).toString().replace('\\', '/');
            String source = stripComments(Files.readString(file, StandardCharsets.UTF_8));
            for (GuardedType guarded : GUARDED) {
                if (guarded.allowed().contains(relative) || !source.contains(guarded.type())) {
                    continue;
                }
                Set<String> variables = declaredNames(source, guarded.type());
                Set<String> holders = holderNames(source, guarded.type());
                variables.addAll(varNames(source, guarded.type(), holders));
                for (String holder : holders) {
                    // ObjectProvider<型>・Optional<型> から取り出して getter を呼ぶ連鎖（p.getIfAvailable().getD06()）
                    Matcher chained = Pattern.compile("\\b" + Pattern.quote(holder) + "\\s*\\.\\s*\\w+\\s*\\([^()]*\\)\\s*\\.\\s*("
                            + guarded.getters() + ")\\s*\\(").matcher(source);
                    while (chained.find()) {
                        violations.add(relative + ": " + holder + "...." + chained.group(1) + "(");
                    }
                }
                for (String variable : variables) {
                    Matcher call = Pattern.compile("\\b" + Pattern.quote(variable) + "\\s*\\.\\s*(" + guarded.getters()
                            + ")\\s*\\(").matcher(source);
                    while (call.find()) {
                        violations.add(relative + ": " + variable + "." + call.group(1) + "(");
                    }
                }
                Matcher reference = Pattern.compile("\\b" + Pattern.quote(guarded.type()) + "\\s*::\\s*(" + guarded.getters()
                        + ")\\b").matcher(source);
                while (reference.find()) {
                    violations.add(relative + ": " + guarded.type() + "::" + reference.group(1));
                }
            }
            if (!DSAR_VALUE_READERS.contains(relative)) {
                Matcher getter = DSAR_VALUE_GETTER.matcher(source);
                while (getter.find()) {
                    violations.add(relative + ": ." + getter.group(1) + "(");
                }
            }
            Matcher property = PROPERTY_READ.matcher(source);
            while (property.find()) {
                violations.add(relative + ": " + property.group(1));
            }
        }
        assertThat(violations).as("設定の値の properties の getter は property の源だけが呼ぶ（他は設定の源の interface を読む）")
                .isEmpty();
    }

    /**
     * 画面で変える設定（取込元の名単・顧客に見せる範囲・本人請求の3つの設定）の読取りを、公開の定数・key の文字列・源の実装の型・設定の
     * 一覧を経るものまで固定する（ENT-FE-C2b・C3）。名単は {@code ImportAdmissionSettingSource}、公開範囲は
     * {@code PortalServiceRequestVisibilityPolicy}、本人請求の設定は {@code PrivacyDsarSettingSource} だけが読む。源の実装
     * （{@code Property}・{@code Database}）を直接受け取る・nested type を wildcard で import すると、dev・test の値を本番で読む・snapshot を
     * 通さずに読む経路ができる。名前だけで探す項目（{@code settingsOf}・{@code settings()}・{@code keys()}）は、無関係の method が同じ名前を
     * 持つと赤くなるが、今の該当は下の許した file だけで、足す時に意味を確かめられるため、そのままにする。
     */
    private static final Map<String, Set<String>> SETTING_ACCESS = settingAccessRules();

    private static Map<String, Set<String>> settingAccessRules() {
        Map<String, Set<String>> rules = new LinkedHashMap<>();
        String catalog = "com/ses/featureenablement/catalog/FeatureEnablementCatalog.java";
        String settingRules = "com/ses/featureenablement/service/FeatureEnablementSettingRules.java";
        rules.put("SETTING_NF06_SOURCE_CODES", Set.of(catalog, settingRules,
                "com/ses/importcenter/metadata/ImportAdmissionSettingSource.java"));
        rules.put("\"nf06\\.import-admission\\.source-codes\"", Set.of(catalog));
        rules.put("SETTING_NF02_VISIBLE_SINCE", Set.of(catalog, settingRules,
                "com/ses/featureenablement/condition/PortalVisibleSinceConditionEvaluator.java",
                // 開放状態の源（DB の源は snapshot の値、property の源は配備の設定の値を返す）
                "com/ses/featureenablement/state/DatabaseFeatureEnablementStateSource.java",
                "com/ses/featureenablement/state/PropertyFeatureEnablementStateSource.java",
                "com/ses/service/servicedesk/PortalServiceRequestVisibilityPolicy.java"));
        rules.put("\"nf02-customer-portal\\.visible-since\"", Set.of(catalog));
        for (String nf07 : List.of("SETTING_NF07_DUE_DAYS", "SETTING_NF07_PACKAGE_MAX_AGE", "SETTING_NF07_IDENTITY_RULE")) {
            rules.put(nf07, Set.of(catalog, settingRules, "com/ses/privacy/production/dsar/PrivacyDsarSettingSource.java"));
        }
        rules.put("\"nf07\\.dsar\\.[a-z-]+\"", Set.of(catalog));
        // 源の実装の型（interface だけを受け取る）と、nested type の import（名前を1つずつでも wildcard でも）
        rules.put("ImportAdmissionSettingSource\\s*\\.\\s*(?:Property|Database)", Set.of(
                "com/ses/importcenter/metadata/ImportAdmissionSettingSourceConfiguration.java"));
        rules.put("PrivacyDsarSettingSource\\s*\\.\\s*(?:Property|Database)", Set.of(
                "com/ses/privacy/production/dsar/PrivacyDsarSettingSourceConfiguration.java",
                // property の源で包む試験用の生成
                "com/ses/privacy/production/PrivacyProductionConfigurationValidator.java"));
        rules.put("import(?: static)? com\\.ses\\.importcenter\\.metadata\\.ImportAdmissionSettingSource\\.", Set.of());
        rules.put("import(?: static)? com\\.ses\\.privacy\\.production\\.dsar\\.PrivacyDsarSettingSource\\.", Set.of());
        // 設定の key の一覧を経る読取り（確認画面・詳細・操作の指紋・目録・設定の画面だけ）
        rules.put("settingsOf", Set.of(catalog, settingRules,
                "com/ses/featureenablement/condition/FeatureOpenFingerprint.java",
                "com/ses/featureenablement/service/FeatureEnablementOpenPreviewService.java",
                "com/ses/featureenablement/service/FeatureEnablementQueryService.java"));
        rules.put("FeatureEnablementSettingRules\\s*(?:\\.|::)\\s*(?:keys|CHANGEABLE_KEYS)", Set.of(
                "com/ses/featureenablement/service/FeatureEnablementSettingChangeService.java"));
        // snapshot の設定の全件（署名の要否の判定だけが使う。値を1件ずつ読むのは源だけ）
        rules.put("(?:(?<=\\.)settings\\s*\\(\\s*\\)|(?<=::)settings(?!\\w))", Set.of(
                "com/ses/featureenablement/condition/FeatureOpenFingerprint.java",
                "com/ses/featureenablement/condition/SignOffConditionEvaluator.java",
                "com/ses/featureenablement/evaluation/FeatureEnablementEvaluationService.java",
                "com/ses/featureenablement/service/FeatureEnablementQueryService.java",
                "com/ses/featureenablement/service/FeatureSignOffTransitions.java"));
        return rules;
    }

    private static List<String> settingAccess(String relative, String source) {
        List<String> found = new ArrayList<>();
        String code = stripComments(source);
        SETTING_ACCESS.forEach((pattern, allowed) -> {
            if (allowed.contains(relative)) {
                return;
            }
            Matcher matcher = Pattern.compile("(?<!\\w)" + pattern).matcher(code);
            while (matcher.find()) {
                found.add(relative + ": " + matcher.group());
            }
        });
        return found;
    }

    @Test
    void 画面で変える設定の読取りは公開の定数と源の実装の型を経るものも許したfileだけである() throws IOException {
        List<String> violations = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Path file : javaFiles()) {
            String relative = MAIN.relativize(file).toString().replace('\\', '/');
            seen.add(relative);
            violations.addAll(settingAccess(relative, Files.readString(file, StandardCharsets.UTF_8)));
        }
        assertThat(violations).as("設定は ImportAdmissionSettingSource・PortalServiceRequestVisibilityPolicy・"
                + "PrivacyDsarSettingSource を経て読む").isEmpty();
        SETTING_ACCESS.values().forEach(allowed -> assertThat(seen).as("許した file が実在する").containsAll(allowed));
    }

    @Test
    void 走査は公開の定数とkeyの文字列と源の実装の型の注入を検出する() {
        for (String source : List.of(
                "snapshot.setting(FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES)",
                "import static com.ses.featureenablement.catalog.FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES;",
                "source.setting(\"nf06.import-admission.source-codes\")",
                "stateSource.setting(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE)",
                "class A { A(ImportAdmissionSettingSource.Property property) { } }",
                "@Autowired ImportAdmissionSettingSource.Database source;",
                "import com.ses.importcenter.metadata.ImportAdmissionSettingSource.Property;",
                "FeatureEnablementCatalog.settingsOf(Feature.NF06).get(0)",
                // ENT-FE-C3: NF07 の設定・nested type の wildcard・設定の一覧・文字列の中の // の後ろ
                "snapshot.setting(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE)",
                "source.setting(\"nf07.dsar.due-days\")",
                "import static com.ses.featureenablement.catalog.FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE;",
                "class A { A(PrivacyDsarSettingSource.Property property) { } }",
                "import com.ses.importcenter.metadata.ImportAdmissionSettingSource.*;",
                "import com.ses.privacy.production.dsar.PrivacyDsarSettingSource.*;",
                "import static com.ses.privacy.production.dsar.PrivacyDsarSettingSource.Database;",
                "FeatureEnablementSettingRules.keys().forEach(key -> read(key))",
                "Stream.of(1).flatMap(FeatureEnablementSettingRules::keys)",
                "snapshot.settings().get(key)", "map(FeatureEnablementSnapshot::settings)",
                "String url = \"https://example.invalid\"; x = snapshot.setting(FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES);")) {
            assertThat(settingAccess("com/ses/other/Reader.java", source)).as(source).isNotEmpty();
        }
        for (String source : List.of(
                "/** SETTING_NF06_SOURCE_CODES */ class A { A(ImportAdmissionSettingSource source) { } }",
                "// snapshot.settings()\nclass A { A(PrivacyDsarSettingSource source) { source.current(); } }",
                "import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;",
                "int settings(int a) { return this.settings(a); }")) {
            assertThat(settingAccess("com/ses/other/Reader.java", source)).as(source).isEmpty();
        }
    }

    @Test
    void 走査はgetterの直接の呼出しを検出する() {
        String sample = "class A { void f(ImportAdmissionProperties admission) { admission.getSourceCodes(); "
                + "x.map(ImportAdmissionProperties::getSourceCodes); } }";
        assertThat(declaredNames(sample, "ImportAdmissionProperties")).containsExactly("admission");
        assertThat(Pattern.compile("\\badmission\\s*\\.\\s*(get\\w+)\\s*\\(").matcher(sample).find()).isTrue();
        assertThat(Pattern.compile("\\bImportAdmissionProperties\\s*::\\s*(get\\w+)\\b").matcher(sample).find()).isTrue();
        for (String read : List.of("features.getDsar().getDueDays()", "dsar.getPackageMaxAge ()",
                "map(PrivacyFeatureProperties.Dsar::getIdentityRuleRef)")) {
            assertThat(DSAR_VALUE_GETTER.matcher(read).find()).as(read).isTrue();
        }
        assertThat(stripComments("/** admission.getSourceCodes() */ int a; // admission.getSourceCodes()"))
                .doesNotContain("getSourceCodes");
    }

    /** 文字列の中の {@code //}・{@code /*} をコメントとして扱わず、同じ行の後ろの読取りを見落とさない（ENT-FE-C3）。 */
    @Test
    void コメントの除去は文字列の中の記号をコメントとして扱わない() {
        assertThat(stripComments("String u = \"https://a\"; read(); // tail\nnext();"))
                .contains("https://a").contains("read();").contains("next();").doesNotContain("tail");
        assertThat(stripComments("String u = \"/*\"; read(); /* gone */ next();"))
                .contains("read();").contains("next();").doesNotContain("gone");
        assertThat(stripComments("char q = '\"'; read(); // tail")).contains("read();").doesNotContain("tail");
        assertThat(stripComments("String u = \"a\\\"//b\"; read(); // tail")).contains("read();").doesNotContain("tail");
        assertThat(stripComments("String u = \"\"\"\n a \"q\" // b\n \"\"\"; read(); // tail")).contains("read();")
                .contains("// b").doesNotContain("tail");
    }

    /** review rb-fe-c P3-5: provider からの連鎖・{@code var}・property 名の直接の読取りも検出する。 */
    @Test
    void 走査はproviderの連鎖とvarとproperty名の読取りも検出する() {
        String chained = "class A { A(ObjectProvider<ImportAdmissionProperties> admissions, Optional<com.x.ImportAdmissionProperties> o) "
                + "{ admissions.getIfAvailable().getSourceCodes(); } }";
        assertThat(holderNames(chained, "ImportAdmissionProperties")).containsExactly("admissions", "o");
        assertThat(Pattern.compile("\\badmissions\\s*\\.\\s*\\w+\\s*\\([^()]*\\)\\s*\\.\\s*(get\\w+)\\s*\\(")
                .matcher(chained).find()).isTrue();

        String declaredVar = "class A { void f(ObjectProvider<ImportAdmissionProperties> p) { var a = p.getObject(); "
                + "var b = new ImportAdmissionProperties(); a.getSourceCodes(); } }";
        assertThat(varNames(declaredVar, "ImportAdmissionProperties",
                holderNames(declaredVar, "ImportAdmissionProperties"))).containsExactly("a", "b");

        assertThat(PROPERTY_READ.matcher("@Value(\"${privacy.approval.d05.decision-id:}\") String id;").find()).isTrue();
        assertThat(PROPERTY_READ.matcher("env.getProperty(\"privacy.dsar.due-days\", Integer.class)").find()).isTrue();
        assertThat(PROPERTY_READ.matcher("env.getProperty(\"privacy.dsar.identity-rule-ref\")").find()).isTrue();
        assertThat(PROPERTY_READ.matcher("@ConfigurationProperties(prefix = \"privacy.dsar\")").find()).isFalse();
        assertThat(PROPERTY_READ.matcher("env.getProperty(\"app.import-center.admission.source-codes\")").find()).isTrue();
    }

    /** {@code ObjectProvider<型> 名前}・{@code Optional<型> 名前} など、型を1つだけ包む generic で宣言した名前。 */
    private static Set<String> holderNames(String source, String type) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("<\\s*(?:\\w+\\.)*" + Pattern.quote(type) + "\\s*>\\s+(\\w+)").matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** {@code var} で宣言した名前のうち、型の生成か包みの取り出しで初期化したもの。 */
    private static Set<String> varNames(String source, String type, Set<String> holders) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("\\bvar\\s+(\\w+)\\s*=\\s*(?:new\\s+(?:\\w+\\.)*" + Pattern.quote(type)
                + "\\s*\\(|(\\w+)\\s*\\.\\s*\\w+\\s*\\()").matcher(source);
        while (matcher.find()) {
            if (matcher.group(2) == null || holders.contains(matcher.group(2))) {
                names.add(matcher.group(1));
            }
        }
        return names;
    }

    /** {@code 型 名前} で宣言した名前（field・変数・引数。generic の型引数の中は数えない）。 */
    private static Set<String> declaredNames(String source, String type) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("(?<![\\w.<])" + Pattern.quote(type) + "\\s+(\\w+)").matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static String stripComments(String source) {
        return JavaSourceText.withoutComments(source);
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> stream = Files.walk(MAIN)) {
            List<Path> files = stream.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            assertThat(files).as("src/main/java を読めること").isNotEmpty();
            return files;
        }
    }

    private record GuardedType(String type, String getters, Set<String> allowed) {
    }
}
