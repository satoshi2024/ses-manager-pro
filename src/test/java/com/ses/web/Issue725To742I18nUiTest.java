package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #725/#726/#727/#729/#738 の表示i18n回帰テスト。
 * 画面JS・テンプレートがDBの日本語値や固定文言をそのまま出さず、文言キー経由になっていることを固定する。
 */
class Issue725To742I18nUiTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String name) throws Exception {
        Properties properties = new Properties();
        try (var in = Issue725To742I18nUiTest.class.getClassLoader().getResourceAsStream(name)) {
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @Test
    void issue725組織所属のロール名を表示言語へ写す() throws Exception {
        String js = read("src/main/resources/static/js/modules/organization.js");
        assertTrue(js.contains("SES.i18n.e('userRole', user.role)"), js);
        assertFalse(js.contains("' (' + user.role + ')'"), js);
        assertEquals("Administrator", bundle("messages_en.properties").getProperty("enum.userRole.admin"));
    }

    @Test
    void issue726保全解除文言が二人の確認設定で切り替わる() throws Exception {
        String html = read("src/main/resources/templates/privacy/holds.html");
        for (String key : new String[]{"privacyHold.release.description", "privacyHold.release.notOpen",
                "privacyHold.release.bindingHint", "privacyHold.release.templateHint",
                "privacyHold.notes.noRelease"}) {
            assertTrue(html.contains("${privacyTwoPersonRuleEnabled} ? #{" + key + "} : #{" + key + ".single}"),
                    key + " の切替が無い");
        }
        String controller = read("src/main/java/com/ses/controller/page/PrivacyHoldPageController.java");
        assertTrue(controller.contains("privacyFeatureProperties.twoPersonRuleEnabled().getAsBoolean()"), controller);

        Properties ja = bundle("messages.properties");
        Properties en = bundle("messages_en.properties");
        // 既定（1名運用）の文言は2名必須と言わない。true側の従来文言は残す。
        assertFalse(ja.getProperty("privacyHold.release.description.single").contains("2名"));
        assertTrue(ja.getProperty("privacyHold.notes.noRelease.single").contains("1名で解除できます"));
        assertFalse(en.getProperty("privacyHold.release.description.single").contains("two people"));
        assertTrue(ja.getProperty("privacyHold.release.description").contains("2名"));
    }

    @Test
    void issue727退社済みフィルタの既定ラベルが動作と一致する() throws Exception {
        String html = read("src/main/resources/templates/engineer/list.html");
        assertTrue(html.contains("<option value=\"\" th:text=\"#{engineer.resigned.filter.exclude}\">"), html);
        assertEquals("表示しない", bundle("messages.properties").getProperty("engineer.resigned.filter.exclude"));
        assertEquals("すべて（退社済み含む）", bundle("messages.properties").getProperty("engineer.resigned.filter.include"));
        assertEquals("Hide resigned", bundle("messages_en.properties").getProperty("engineer.resigned.filter.exclude"));
        assertEquals("All (incl. resigned)", bundle("messages_en.properties").getProperty("engineer.resigned.filter.include"));
    }

    @Test
    void issue729外部アカウント画面が全面i18n化されている() throws Exception {
        String html = read("src/main/resources/templates/asset/accounts.html");
        for (String key : new String[]{"asset.accounts.title", "asset.tab.ledger", "asset.tab.inventory",
                "asset.tab.accounts", "asset.accounts.licenseSummary", "asset.accounts.accountList",
                "asset.accounts.allSystems", "asset.accounts.col.system",
                "asset.accounts.col.accountIdentifier", "asset.accounts.action.confirmRevoke"}) {
            if (key.equals("asset.accounts.action.confirmRevoke")) {
                continue; // ボタンはJS生成側で検証する
            }
            assertTrue(html.contains("#{" + key + "}"), key + " がテンプレートに無い");
        }
        assertFalse(html.contains("<title>外部アカウント"), html);
        assertFalse(html.contains("<th>システム</th>"), html);
        assertFalse(html.contains("<option value=\"\">全外部システム</option>"), html);

        String js = read("src/main/resources/static/js/modules/asset-accounts.js");
        assertTrue(js.contains("asset.accounts.action.confirmRevoke"), js);
        assertTrue(js.contains("labelOf('asset.accounts.status.', code)"), js);
        assertTrue(js.contains("labelOf('asset.accounts.syncStatus.', code)"), js);
        assertFalse(js.contains("ACCOUNT_STATUS_LABELS"), js);
        assertFalse(js.contains(">失効確認</button>"), js);
        assertEquals("Confirm revoke",
                bundle("messages_en.properties").getProperty("asset.accounts.action.confirmRevoke"));
        assertEquals("External Account & License Management",
                bundle("messages_en.properties").getProperty("asset.accounts.title"));
    }

    @Test
    void issue738契約選択のステータスとテンプレート種別を表示言語へ写す() throws Exception {
        String js = read("src/main/resources/static/js/modules/contract-document.js");
        assertTrue(js.contains("SES.i18n.e('contractStatus', c.status)"), js);
        assertTrue(js.contains("SES.i18n.e('contractType', t.contractType)"), js);
        assertFalse(js.contains("escapeHtml(t.contractType)"), js);

        String mapper = read("src/main/java/com/ses/mapper/ContractMapper.java");
        assertTrue(mapper.contains("AS contractNo"), mapper);
        assertTrue(mapper.contains("mc.company_name AS customerName"), mapper);
        assertTrue(mapper.contains("e.full_name AS engineerName"), mapper);
        assertEquals("Active", bundle("messages_en.properties").getProperty("enum.contractStatus.active"));
        assertEquals("Quasi-mandate", bundle("messages_en.properties").getProperty("enum.contractType.ses"));
    }
}
