package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #584: 添付アップロード成功後に古いエラーメッセージが残らない契約。 */
class Issue584PortalAttachmentErrorClearTest {

    @Test
    void attachmentErrorIsClearedOnRetryAndSuccess() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/portal/js/portal-service-desk.js"));
        int handler = js.indexOf("$('#btnUploadPortalAttachment').on('click'");
        assertTrue(handler >= 0, js);
        String block = js.substring(handler, handler + 700);
        int clearBeforeUpload = block.indexOf("$('#portalAttachmentError').addClass('d-none').text('');");
        int upload = block.indexOf("uploadAttachment(");
        assertTrue(clearBeforeUpload >= 0 && clearBeforeUpload < upload, block);
        assertTrue(block.indexOf("addClass('d-none')", upload) > upload,
                "成功callbackでもエラーを消すこと: " + block);
        assertTrue(js.contains("$('#portalAttachmentFile').on('change'"), js);
    }
}
