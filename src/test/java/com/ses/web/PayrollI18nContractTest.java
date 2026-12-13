package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** #402: 給与画面の文言が日本語ハードコードでなく i18n key 経由で、4言語そろっていること。 */
class PayrollI18nContractTest {

    private static final Pattern KEY = Pattern.compile("(?<![A-Za-z0-9_.])(payroll\\.[A-Za-z0-9_.]+)");

    @Test
    void 給与画面で使うkeyは4言語すべてに定義され英語は日本語と異なる() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/payroll/index.html"));
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/payroll.js"));
        assertThat(html).contains("th:text=\"#{payroll.title}\"");
        assertThat(html).contains("th:text=\"#{payroll.connection.heading}\"");
        assertThat(html).contains("th:text=\"#{payroll.statement.heading}\"");

        Set<String> keys = new TreeSet<>();
        for (String source : new String[]{html, js}) {
            Matcher matcher = KEY.matcher(source);
            while (matcher.find()) {
                String key = matcher.group(1);
                // 組合せkey（payroll.category. + 区分）は末尾の区分名まで含めて別途確認する
                if (!key.endsWith(".") && !key.equals("payroll.js")) {
                    keys.add(key);
                }
            }
        }
        keys.add("payroll.category.PAYMENT");
        keys.add("payroll.category.DEDUCTION");
        keys.add("payroll.category.EMPLOYER_SHARE");
        keys.add("payroll.category.ALLOWANCE");
        assertThat(keys.size()).isGreaterThan(50);

        Properties ja = bundle("messages.properties");
        Properties en = bundle("messages_en.properties");
        for (String name : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            Properties properties = bundle(name);
            for (String key : keys) {
                assertThat(properties.getProperty(key)).as(name + " " + key).isNotBlank();
            }
        }
        assertThat(en.getProperty("payroll.title")).isNotEqualTo(ja.getProperty("payroll.title"));
        assertThat(en.getProperty("payroll.status.misconfigured"))
                .isNotEqualTo(ja.getProperty("payroll.status.misconfigured"));
    }

    private static Properties bundle(String name) throws Exception {
        Properties properties = new Properties();
        try (var reader = new InputStreamReader(
                Files.newInputStream(Path.of("src/main/resources", name)), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
