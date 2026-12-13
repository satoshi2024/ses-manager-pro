package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #464: 顧客ポータルの一覧・ボタン・空表示・モーダル文言は portal.js の日本語
 * ハードコードではなく、画面が server locale で解決して渡す PORTAL_MESSAGES を引く。
 */
@DisplayName("#464 顧客ポータル i18n contract")
class PortalCustomerI18nContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("portal.jsが引くportal.* keyを顧客画面が全て渡し、4言語bundleに存在する")
    void allPortalKeysArePassedByCustomerTemplateAndExistInBundles() throws Exception {
        String js = read("static/portal/js/portal.js");
        Set<String> used = new HashSet<>();
        Matcher m = Pattern.compile("'(portal\\.[A-Za-z0-9_.]+)'").matcher(js);
        while (m.find()) {
            used.add(m.group(1));
        }
        assertFalse(used.isEmpty());

        String template = read("templates/portal/customer/index.html");
        for (String key : used) {
            assertTrue(template.contains("'" + key + "':"), "顧客画面がkeyを渡すこと: " + key);
        }
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String text = read(bundle);
            for (String key : used) {
                assertTrue(text.contains("\n" + key + "="), bundle + " にkeyがあること: " + key);
            }
        }
    }

    @Test
    @DisplayName("顧客画面JSに日本語の表示文言が残っていない（ステータス比較値は除く）")
    void customerPageHasNoHardcodedJapaneseLabels() throws Exception {
        String js = read("static/portal/js/portal.js");
        String customer = js.substring(js.indexOf("initCustomerPage"), js.indexOf("initBpPage"));
        customer = customer.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//.*", "");
        // DB保存値との比較（a.status === '提出済'）だけは表示文言ではないため除く
        customer = customer.replaceAll("===\\s*'[^']*'", "");
        assertFalse(Pattern.compile("[\\u3040-\\u30ff\\u4e00-\\u9fff]").matcher(customer).find(),
                "顧客画面の表示文言はPORTAL_MESSAGES経由にすること");
    }
}
