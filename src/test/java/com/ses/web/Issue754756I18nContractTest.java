package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #753/#754/#756: zh-CN/ko の英語残存、統一エラー画面・検索欄・ポータルの
 * html[lang]、ダッシュボード単位の多言語化契約。
 */
class Issue754756I18nContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** #753: compliance タブ7件と break-glass が zh-CN/ko で英語のまま残っていないこと。 */
    @Test
    void complianceTabsAndBreakGlassAreTranslatedInZhAndKo() throws Exception {
        Properties en = load("en");
        List<String> keys = List.of(
                "compliance.gate.tab.mapping",
                "compliance.gate.tab.reviewerType",
                "compliance.gate.tab.policy",
                "compliance.gate.tab.assignment",
                "compliance.gate.tab.approval",
                "compliance.gate.tab.externalReview",
                "compliance.gate.tab.eventHistory",
                "error.breakGlass.scopeViolation");
        for (String lang : List.of("zh_CN", "ko")) {
            Properties bundle = load(lang);
            for (String key : keys) {
                assertNotEquals(en.getProperty(key), bundle.getProperty(key),
                        lang + " の " + key + " が英語のまま残っています");
            }
        }
    }

    /** #754: エラー画面とポータルの html[lang] が表示言語に追従し、ボタンがキー参照であること。 */
    @Test
    void errorAndPortalTemplatesUseDynamicLang() throws Exception {
        String error = Files.readString(RESOURCES.resolve("templates/error.html"), StandardCharsets.UTF_8);
        assertTrue(error.contains("th:lang=\"${#locale.toLanguageTag()}\""));
        assertFalse(error.contains("<html lang=\"ja\""));
        assertTrue(error.contains("#{errorPage.toDashboard}"));
        assertTrue(error.contains("#{errorPage.toLogin}"));

        try (var stream = Files.walk(RESOURCES.resolve("templates/portal"))) {
            List<Path> portalTemplates = stream.filter(p -> p.toString().endsWith(".html")).toList();
            assertFalse(portalTemplates.isEmpty());
            for (Path template : portalTemplates) {
                String html = Files.readString(template, StandardCharsets.UTF_8);
                assertFalse(html.contains("<html lang=\"ja\""),
                        template + " の html[lang] が ja 固定です");
                assertTrue(html.contains("th:lang=\"${#locale.toLanguageTag()}\""),
                        template + " の html[lang] が動的ではありません");
            }
        }
    }

    /** #754: 見積・法定文書台帳の検索欄 placeholder がキー参照であること。 */
    @Test
    void quotationAndDocumentPlaceholdersUseMessageKeys() throws Exception {
        String quotation = Files.readString(
                RESOURCES.resolve("templates/quotation/list.html"), StandardCharsets.UTF_8);
        assertTrue(quotation.contains("th:placeholder=\"#{quotation.search.placeholder}\""));

        String document = Files.readString(
                RESOURCES.resolve("templates/document/list.html"), StandardCharsets.UTF_8);
        assertTrue(document.contains("th:placeholder=\"#{document.search.counterpartyPlaceholder}\""));
        assertTrue(document.contains("th:placeholder=\"#{document.search.maxAmountPlaceholder}\""));
    }

    /** #756: 検収平均日数の単位が JS の日本語固定ではなく文言キーで組み立てられること。 */
    @Test
    void dashboardAcceptanceDaysUnitUsesMessageKey() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/dashboard.js"), StandardCharsets.UTF_8);
        assertTrue(js.contains("SES.i18n.t('dashboard.kpi.avg_acceptance_days_value'"));
        assertFalse(js.contains("avgAcceptanceDays + '日'"),
                "検収平均日数の単位が日本語固定のままです");
    }

    private Properties load(String lang) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(
                RESOURCES.resolve("messages_" + lang + ".properties"), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
