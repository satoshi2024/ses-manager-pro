package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** システム設定画面（/system-config）の多言語表示とエラー案内・スマホ幅の契約。 */
class SystemConfigScreenUiContractTest {

    /** #544: 日本語以外では設定の説明を systemConfig.desc.<キー> の翻訳で表示し、翻訳にかなを残さない。 */
    @Test
    void descriptionsAreTranslatedOutsideJapanese() throws Exception {
        String js = read("static/js/modules/system-config.js");
        assertTrue(js.contains("function configDescription(key, rawDesc)")
                && js.contains("'systemConfig.desc.' + key")
                && js.contains("configDescription(c.configKey, rawDesc)"));
        assertTrue(js.contains("data-raw-desc=\"${escapeHtml(rawDesc)}\""), "保存時はDBの説明を送り返す");

        Properties ja = load("messages.properties");
        for (String bundle : new String[]{"messages_en.properties", "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            long count = props.stringPropertyNames().stream().filter(k -> k.startsWith("systemConfig.desc.")).count();
            assertTrue(count >= 50, bundle + " の説明翻訳が不足: " + count);
            props.stringPropertyNames().stream().filter(k -> k.startsWith("systemConfig.desc.")).forEach(k -> {
                String value = props.getProperty(k);
                assertFalse(value.equals(ja.getProperty(k)), bundle + " " + k + " が日本語のコピー");
                assertFalse(value.matches(".*[\\u3040-\\u30ff].*"), bundle + " " + k + " にかなが残っている: " + value);
            });
        }
        assertTrue("消費税率".equals(ja.getProperty("systemConfig.desc.billing.tax-rate")));
        assertTrue("Consumption tax rate".equals(load("messages_en.properties").getProperty("systemConfig.desc.billing.tax-rate")));
    }

    private static Properties load(String path) throws Exception {
        Properties props = new Properties();
        try (var reader = new InputStreamReader(new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }

    private static String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
