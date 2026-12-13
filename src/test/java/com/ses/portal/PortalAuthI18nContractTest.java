package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #461: ポータル認証の検証エラーが多言語化され、受諾完了案内が出る契約。 */
class PortalAuthI18nContractTest {

    @Test
    void loginAndAcceptUseLocalizedMessagesAndAcceptedNotice() throws Exception {
        String login = Files.readString(Path.of("src/main/resources/templates/portal/login.html"));
        assertTrue(login.contains("id=\"acceptedNotice\""));
        assertTrue(login.contains("${param.accepted != null}"));
        assertTrue(login.contains("#{portal.login.accepted}"));
        assertTrue(login.contains("window.PORTAL_MESSAGES"));
        String accept = Files.readString(
                Path.of("src/main/resources/templates/portal/accept-invitation.html"));
        assertTrue(accept.contains("'portal.accept.passwordMismatch'"));
        String js = Files.readString(Path.of("src/main/resources/static/portal/js/portal.js"));
        assertTrue(js.contains("portalMsg('portal.login.required'"));
        assertTrue(js.contains("portalMsg('portal.accept.allRequired'"));
        assertFalse(js.contains("showError('loginError', 'メールアドレス"));
        assertFalse(js.contains("showError('acceptError', 'すべての項目"));
    }
}
