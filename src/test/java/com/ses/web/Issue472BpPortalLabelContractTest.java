package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #472: 空き要員スキルはJSON生文字列でなく整形表示し、口座承認状態は表示名で出す。 */
@DisplayName("#472 BPポータル表示名 contract")
class Issue472BpPortalLabelContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("スキル一覧はformatPortalSkills経由で描画しJSON生文字列を出さない")
    void skillsAreFormatted() throws Exception {
        String js = read("static/portal/js/portal.js");
        assertTrue(js.contains("escapeHtml(formatPortalSkills(a.skillsJson))"));
        assertFalse(js.contains("escapeHtml(a.skillsJson || '')"));
        assertTrue(js.contains("JSON.parse(skillsJson)"), "JSON配列を解析して整形すること");
    }

    @Test
    @DisplayName("口座承認状態は表示名key経由で描画し内部コードを出さない")
    void approvalStatusUsesLabel() throws Exception {
        String js = read("static/portal/js/portal.js");
        assertTrue(js.contains("escapeHtml(portalApprovalLabel(b.approvalStatus))"));
        assertFalse(js.contains("escapeHtml(b.approvalStatus || '')"));
        String template = read("templates/portal/bp/index.html");
        for (String key : new String[]{"portal.bp.bank.approval.pending",
                "portal.bp.bank.approval.approved", "portal.bp.bank.approval.rejected"}) {
            assertTrue(template.contains("'" + key + "':"), "BP画面がkeyを渡すこと: " + key);
            for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                    "messages_zh_CN.properties", "messages_ko.properties"}) {
                assertTrue(read(bundle).contains("\n" + key + "="), bundle + " にkeyがあること: " + key);
            }
        }
    }
}
