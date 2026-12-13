package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #385/#386: catalog（V196・V198 の固定のデータの種類と、文書種別ごとの DOCUMENT:&lt;種別&gt;）の全件に、
 * 4言語の表示名（{@code privacyDataElement.*}）があること。表示名が無い種類が画面に内部コードだけで
 * 出ることを防ぐ。文書種別は migration の {@code m_document_type} への INSERT から読む。
 */
class PrivacyDataElementLabelTest {

    private static final List<String> BUNDLES = List.of("messages.properties", "messages_en.properties",
            "messages_zh_CN.properties", "messages_ko.properties");
    private static final Pattern FIXED_ELEMENT = Pattern.compile(
            "(?:SELECT|UNION ALL SELECT) '([A-Z][A-Z0-9_]*)'(?: AS data_element_id|,)");
    private static final Pattern DOCUMENT_TYPE = Pattern.compile(
            "\\('([A-Z][A-Z0-9_]*)',\\s*'[^']*',\\s*'(?:OUTGOING|INCOMING|INTERNAL)'"
                    + "|SELECT '([A-Z][A-Z0-9_]*)', '[^']*', '(?:OUTGOING|INCOMING|INTERNAL)'");

    @Test
    void catalogの全データ種類に4言語の表示名がある() throws IOException {
        Set<String> keys = new LinkedHashSet<>();
        for (String seed : List.of("V196__nf07_privacy_data_element_catalog_seed.sql",
                "V198__nf01_dual_confirmation_privacy_catalog.sql")) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration", seed), StandardCharsets.UTF_8);
            Matcher matcher = FIXED_ELEMENT.matcher(sql);
            while (matcher.find()) {
                keys.add("privacyDataElement." + matcher.group(1));
            }
        }
        // 文書種別（m_document_type へ入れる種別）の DOCUMENT:<種別>
        try (Stream<Path> migrations = Files.list(Path.of("src/main/resources/db/migration"))) {
            for (Path migration : migrations.filter(p -> p.toString().endsWith(".sql")).sorted().toList()) {
                String sql = Files.readString(migration, StandardCharsets.UTF_8);
                if (!sql.contains("m_document_type")) {
                    continue;
                }
                Matcher matcher = DOCUMENT_TYPE.matcher(sql);
                while (matcher.find()) {
                    String code = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                    keys.add("privacyDataElement.DOCUMENT." + code);
                }
            }
        }
        assertThat(keys).as("catalog のデータの種類").hasSizeGreaterThanOrEqualTo(60);
        for (String bundle : BUNDLES) {
            Properties properties = new Properties();
            try (var reader = Files.newBufferedReader(Path.of("src/main/resources", bundle),
                    StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : keys) {
                assertThat(properties.getProperty(key)).as(bundle + " " + key).isNotBlank();
            }
            assertThat(properties.getProperty("privacyDataElement.unknown")).as(bundle).isNotBlank();
        }
    }
}
