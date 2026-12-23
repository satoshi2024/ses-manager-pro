package com.ses.web;

import com.ses.privacy.production.provider.PrivacyReadOnlyQuery;
import com.ses.privacy.production.provider.ProductionPrivacyProvider;
import com.ses.privacy.production.provider.ProviderDataElement;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * #385/#386/#1030: 画面に出るデータの種類の全件に、4言語の表示名（{@code privacyDataElement.*}）があること。
 * 表示名が無い種類は「名称未登録」（{@code privacyDataElement.unknown}）と出るため、ここで漏れを見つける。
 *
 * <p>全件は次の2つの和集合。migration の番号や種類の名前をここに書き並べない（種類を足した時に漏れるため）。</p>
 * <ul>
 *   <li>catalog: 全 migration の {@code m_pii_data_element} への INSERT（後の DELETE で消した種類を除く）と、
 *       {@code m_document_type} への INSERT から作る {@code DOCUMENT:<文書種別>}</li>
 *   <li>本番の provider（{@link ProductionPrivacyProvider} の全実装）が宣言する種類</li>
 * </ul>
 */
class PrivacyDataElementLabelTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
    private static final List<String> BUNDLES = List.of("messages.properties", "messages_en.properties",
            "messages_zh_CN.properties", "messages_ko.properties");
    private static final Pattern VERSION = Pattern.compile("^V([0-9]+(?:[._][0-9]+)*)__.+\\.sql$");
    private static final Pattern CATALOG_CHANGE = Pattern.compile(
            "(INSERT\\s+INTO|DELETE\\s+FROM)\\s+m_pii_data_element\\b[^;]*;", Pattern.CASE_INSENSITIVE);
    /** 固定の種類: {@code SELECT 'X' AS data_element_id}・{@code UNION ALL SELECT 'X',}・{@code SELECT t.tenant_id, 'X',}。 */
    private static final Pattern FIXED_ELEMENT = Pattern.compile(
            "SELECT\\s+(?:t\\.tenant_id,\\s*)?'([A-Z][A-Z0-9_]*(?::[A-Z0-9_]+)?)'(?:\\s+AS\\s+data_element_id|\\s*,)");
    private static final Pattern DELETED_ELEMENTS = Pattern.compile("data_element_id\\s+IN\\s*\\(([^)]*)\\)");
    private static final Pattern QUOTED = Pattern.compile("'([^']*)'");
    private static final Pattern DOCUMENT_TYPE = Pattern.compile(
            "\\('([A-Z][A-Z0-9_]*)',\\s*'[^']*',\\s*'(?:OUTGOING|INCOMING|INTERNAL)'"
                    + "|SELECT '([A-Z][A-Z0-9_]*)', '[^']*', '(?:OUTGOING|INCOMING|INTERNAL)'");

    @Test
    void 画面に出る全データ種類に4言語の表示名がある() throws Exception {
        Set<String> catalog = catalogElementIds();
        assertThat(catalog).as("catalog のデータの種類").hasSizeGreaterThanOrEqualTo(60)
                .contains("CERTIFICATION_PII", "DOCUMENT:CONTRACT");

        Set<String> ids = new TreeSet<>(catalog);
        for (ProductionPrivacyProvider provider : providers()) {
            for (ProviderDataElement element : provider.dataElements()) {
                if (element.prefixMatch()) {
                    // 接頭辞の宣言は画面に出ない。画面に出るのは、その接頭辞で始まる個別の種類（catalog の行）。
                    assertThat(catalog).as(provider.providerId() + " の接頭辞 " + element.dataElementId())
                            .anyMatch(id -> id.startsWith(element.dataElementId()));
                    ids.addAll(element.excludedIds());
                } else {
                    ids.add(element.dataElementId());
                }
            }
        }

        for (String bundle : BUNDLES) {
            Properties properties = load(bundle);
            assertThat(ids).as(bundle + " に privacyDataElement.* の表示名が無いデータの種類")
                    .allSatisfy(id -> assertThat(properties.getProperty(messageKey(id))).as(messageKey(id)).isNotBlank());
            assertThat(properties.getProperty("privacyDataElement.unknown")).as(bundle).isNotBlank();
        }
    }

    /** {@link #messageKey} が画面の規則と同じで、未知の種類は「名称未登録」へ倒すこと。 */
    @Test
    void 画面のkeyの規則と未知の種類の表示を保つ() throws IOException {
        for (String script : List.of("privacy-holds.js", "privacy-policies.js")) {
            assertThat(Files.readString(Path.of("src/main/resources/static/js/modules", script), StandardCharsets.UTF_8))
                    .as(script).contains("t('privacyDataElement.' + String(id).replace(':', '.'), "
                            + "t('privacyDataElement.unknown'))");
        }
    }

    /** 画面（elementLabel）と同じ規則: 最初の「:」だけを「.」に置き換える。 */
    private static String messageKey(String id) {
        return "privacyDataElement." + id.replaceFirst(":", ".");
    }

    private static Set<String> catalogElementIds() throws IOException {
        Set<String> ids = new TreeSet<>();
        for (Path migration : migrationsInVersionOrder()) {
            String sql = Files.readString(migration, StandardCharsets.UTF_8).replaceAll("(?m)--.*$", "");
            Matcher change = CATALOG_CHANGE.matcher(sql);
            while (change.find()) {
                String statement = change.group();
                String source = migration.getFileName() + " の m_pii_data_element の変更から種類を読めること";
                if (change.group(1).toUpperCase(java.util.Locale.ROOT).startsWith("DELETE")) {
                    Matcher deleted = DELETED_ELEMENTS.matcher(statement);
                    assertThat(deleted.find()).as(source).isTrue();
                    QUOTED.matcher(deleted.group(1)).results().forEach(id -> ids.remove(id.group(1)));
                    continue;
                }
                List<String> fixed = FIXED_ELEMENT.matcher(statement).results().map(id -> id.group(1)).toList();
                // 文書種別から作る行（CONCAT）は、下で m_document_type の全種別として読む。
                assertThat(!fixed.isEmpty() || statement.contains("CONCAT('DOCUMENT:'")).as(source).isTrue();
                ids.addAll(fixed);
            }
            if (sql.contains("m_document_type")) {
                Matcher type = DOCUMENT_TYPE.matcher(sql);
                while (type.find()) {
                    ids.add("DOCUMENT:" + (type.group(1) != null ? type.group(1) : type.group(2)));
                }
            }
        }
        return ids;
    }

    private static List<Path> migrationsInVersionOrder() throws IOException {
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            return files.filter(file -> VERSION.matcher(file.getFileName().toString()).matches())
                    .sorted(Comparator.comparing(PrivacyDataElementLabelTest::version)).toList();
        }
    }

    private static MigrationVersion version(Path file) {
        Matcher matcher = VERSION.matcher(file.getFileName().toString());
        assertThat(matcher.matches()).isTrue();
        return MigrationVersion.fromVersion(matcher.group(1));
    }

    /** 本番の provider の全実装（component scan と同じ範囲から探すので、足した実装も自動で対象になる）。 */
    private static List<ProductionPrivacyProvider> providers() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(true);
        scanner.resetFilters(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(ProductionPrivacyProvider.class));
        List<ProductionPrivacyProvider> providers = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("com.ses.privacy.production.provider")) {
            Class<?> type = Class.forName(definition.getBeanClassName());
            providers.add((ProductionPrivacyProvider) type.getConstructor(PrivacyReadOnlyQuery.class)
                    .newInstance(mock(PrivacyReadOnlyQuery.class)));
        }
        assertThat(providers).as("本番の provider").hasSizeGreaterThanOrEqualTo(6);
        return providers;
    }

    private static Properties load(String bundle) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources", bundle), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
