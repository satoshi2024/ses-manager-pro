package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #459: MFA初期設定のエラーが設定セクション内に表示される契約。 */
class PortalMfaSetupErrorContractTest {

    @Test
    void mfaSetupErrorsGoToVisibleSection() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/portal/login.html"));
        int section = html.indexOf("id=\"mfaSetupSection\"");
        int error = html.indexOf("id=\"mfaSetupError\"");
        assertTrue(section >= 0 && error > section);
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertTrue(js.contains("showError('mfaSetupError', portalMsg('portal.mfa.codeRequired'"));
        assertTrue(js.contains("handleApiFailure(xhr, 'mfaSetupError')"));
        assertFalse(js.contains("if (!code || !pendingEmail) {\n                    return;"));
    }
}
