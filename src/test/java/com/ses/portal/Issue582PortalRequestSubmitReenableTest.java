package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #582: 起票成功後に「起票する」ボタンが無効のまま残らない契約。 */
class Issue582PortalRequestSubmitReenableTest {

    @Test
    void submitButtonIsReenabledAfterCreateAndOnModalReopen() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/portal/js/portal-service-desk.js"));
        int finish = js.indexOf("function finishCreate()");
        assertTrue(finish >= 0, js);
        assertTrue(js.substring(finish, finish + 300)
                .contains("$('#btnSubmitPortalReq').prop('disabled', false);"), js);
        int show = js.indexOf("$('#portalNewRequestModal').on('show.bs.modal'");
        assertTrue(show >= 0, js);
        assertTrue(js.substring(show, show + 400)
                .contains("$('#btnSubmitPortalReq').prop('disabled', false);"), js);
    }
}
