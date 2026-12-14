package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #579: MFAコード欄表示後の空欄送信はAPI再送せずエラーを表示する契約。 */
class Issue579PortalMfaEmptyCodeTest {

    @Test
    void emptyMfaCodeIsRejectedClientSideBeforeLoginRequest() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        int guard = js.indexOf("if (mfaCodeVisible && !mfaCode)");
        int post = js.indexOf("postJson('/api/portal/auth/login'");
        assertTrue(guard >= 0, js);
        assertTrue(post > guard, "空欄チェックはログインAPI送信より前でなければならない");
        String guardBlock = js.substring(guard, post);
        assertTrue(guardBlock.contains("showError('loginError', portalMsg('portal.mfa.codeRequired'"), guardBlock);
        assertTrue(guardBlock.contains("return;"), guardBlock);
        // サーバーが再度MFA_REQUIREDを返した場合も無反応にしない。
        assertTrue(js.contains("if (mfaCodeVisible) {\n                                showError('loginError'"), js);
    }
}
