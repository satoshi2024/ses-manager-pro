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
 * #471: BPポータルの一覧・ボタン・空表示・モーダル・口座種別は portal.js / HTML の
 * 日本語ハードコードではなく、画面が server locale で解決する文言を使う。
 */
@DisplayName("#471 BPポータル i18n contract")
class PortalBpI18nContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("portal.jsが引くportal.* keyをBP画面が全て渡し、4言語bundleに存在する")
    void allPortalKeysArePassedByBpTemplateAndExistInBundles() throws Exception {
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

        String template = read("templates/portal/bp/index.html");
        for (String key : used) {
            assertTrue(template.contains("'" + key + "':"), "BP画面がkeyを渡すこと: " + key);
        }
        used.addAll(authOnlyKeys);
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties"}) {
            String text = read(bundle);
            for (String key : used) {
                assertTrue(text.contains("\n" + key + "="), bundle + " にkeyがあること: " + key);
            }
        }
        assertTrue(template.contains("th:text=\"#{portal.bp.bank.type.ordinary}\""),
                "口座種別（普通）はth:textで多言語化すること");
        assertTrue(template.contains("th:text=\"#{portal.bp.bank.type.current}\""),
                "口座種別（当座）はth:textで多言語化すること");
    }

    @Test
    @DisplayName("BP画面JSに日本語の表示文言が残っていない（ステータス比較値は除く）")
    void bpPageHasNoHardcodedJapaneseLabels() throws Exception {
        String js = read("static/portal/js/portal.js");
        String bp = js.substring(js.indexOf("initBpPage"));
        bp = bp.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//.*", "");
        bp = bp.replaceAll("===?\\s*'[^']*'", "");
        assertFalse(Pattern.compile("[\\u3040-\\u30ff\\u4e00-\\u9fff]").matcher(bp).find(),
                "BP画面の表示文言はPORTAL_MESSAGES経由にすること");
    }
}
