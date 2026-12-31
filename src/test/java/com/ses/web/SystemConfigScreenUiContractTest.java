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
        // #1669: provider系の設定説明は、選べる値（enum）をすべて説明する。ledgerの欠落で
        // 切り替え確認表が求める値が画面から分からなくなっていた。
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            String expense = props.getProperty("systemConfig.desc.expense.accounting.provider");
            assertTrue(expense != null && expense.contains("freee") && expense.contains("ledger")
                    && expense.contains("manual") && expense.contains("mock"),
                    bundle + " expense.accounting.provider の説明に選べる値が欠けている: " + expense);
            String attendance = props.getProperty("systemConfig.desc.attendance.sync.provider");
            assertTrue(attendance != null && attendance.contains("mock") && attendance.contains("freee"),
                    bundle + " attendance.sync.provider の説明が無い/値が欠けている: " + attendance);
        }
        assertTrue("消費税率".equals(ja.getProperty("systemConfig.desc.billing.tax-rate")));
        assertTrue("Consumption tax rate".equals(load("messages_en.properties").getProperty("systemConfig.desc.billing.tax-rate")));
    }

    /** #545: 不正値の400は設定キーと許容範囲を案内し、画面はその行を強調する。スマホ幅は縦積みにする。 */
    @Test
    void invalidValueMessageNamesKeyAndRowIsHighlightedAndMobileStacks() throws Exception {
        org.springframework.context.support.ResourceBundleMessageSource source =
                new org.springframework.context.support.ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        String ja = com.ses.common.exception.SafeErrorPolicy.resolveBusinessMessage(
                com.ses.common.exception.BusinessException.of(400, "error.config.invalidValue.min", "compliance.max-tier", "0"),
                source, java.util.Locale.JAPANESE);
        org.junit.jupiter.api.Assertions.assertEquals("「compliance.max-tier」は0以上で入力してください", ja);
        String en = com.ses.common.exception.SafeErrorPolicy.resolveBusinessMessage(
                com.ses.common.exception.BusinessException.of(400, "error.config.invalidValue.range", "billing.tax-rate", "0", "1"),
                source, java.util.Locale.ENGLISH);
        org.junit.jupiter.api.Assertions.assertEquals("\"billing.tax-rate\" must be between 0 and 1", en);
        String choice = com.ses.common.exception.SafeErrorPolicy.resolveBusinessMessage(
                com.ses.common.exception.BusinessException.of(400, "error.config.invalidValue.choice",
                        "commission.base-type", "売上 / 粗利"), source, java.util.Locale.JAPANESE);
        org.junit.jupiter.api.Assertions.assertEquals(
                "「commission.base-type」の値が不正です。次のいずれかを入力してください: 売上 / 粗利", choice);
        String unsafe = com.ses.common.exception.SafeErrorPolicy.resolveBusinessMessage(
                com.ses.common.exception.BusinessException.of(400, "error.config.invalidValue.timezone",
                        "accounting.timezone.<script>"), source, java.util.Locale.JAPANESE);
        assertFalse(unsafe.contains("<script>"), "識別子以外の文字を含む差し込み値は通さない");

        String js = read("static/js/modules/system-config.js");
        assertTrue(js.contains("function markInvalidConfig(message)")
                && js.contains("'「' + key + '」'") && js.contains("'\"' + key + '\"'")
                && js.contains("addClass('is-invalid')"));
        String html = read("templates/system-config/list.html");
        assertTrue(html.contains("system-config-table") && html.contains("@media (max-width: 768px)")
                && html.contains(".system-config-table thead { display: none; }"));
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
