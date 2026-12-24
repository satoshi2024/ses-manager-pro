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
        // パスワード再設定・変更画面だけが使うkeyは、その画面が渡す（BP・顧客画面では使わない）
        Set<String> authOnlyKeys = Set.of("portal.passwordReset.invalidUrl",
                "portal.passwordReset.failed", "portal.changePassword.failed");
        used.removeAll(authOnlyKeys);
        String resetTemplate = read("templates/portal/reset-password.html");
        assertTrue(resetTemplate.contains("'portal.passwordReset.invalidUrl':")
                && resetTemplate.contains("'portal.passwordReset.failed':"),
                "再設定画面がkeyを渡すこと");
        assertTrue(read("templates/portal/change-password.html")
                .contains("'portal.changePassword.failed':"), "変更画面がkeyを渡すこと");
        assertFalse(used.isEmpty());

        String template = read("templates/portal/customer/index.html");
        for (String key : used) {
            assertTrue(template.contains("'" + key + "':"), "顧客画面がkeyを渡すこと: " + key);
        }
        used.addAll(authOnlyKeys);
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String text = read(bundle);
            for (String key : used) {
                assertTrue(text.contains("\n" + key + "="), bundle + " にkeyがあること: " + key);
            }
        }
    }

    @Test
    @DisplayName("一部返還はportalStatusLabel対応表と4言語bundleで表示名を持つ")
    void partiallyReturnedStatusHasPortalLabel() throws Exception {
        // PR #961 中3: 未対応だと中・韓・英の顧客にも日本語の「一部返還」が出る。
        String js = read("static/portal/js/portal.js");
        assertTrue(js.contains("'一部返還': 'portal.status.partiallyReturned'"));
        assertTrue(read("messages.properties")
                .contains("\nportal.status.partiallyReturned=一部返還\n"));
        assertTrue(read("messages_en.properties")
                .contains("\nportal.status.partiallyReturned=Partially returned\n"));
        String zh = read("messages_zh_CN.properties");
        assertTrue(zh.contains("\nportal.status.partiallyReturned=部分返还\n"), zh);
        String ko = read("messages_ko.properties");
        assertTrue(ko.contains("\nportal.status.partiallyReturned=부분 반환\n"), ko);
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
