package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1690（PR #1702 review 中2）: BPポータルの空き要員編集は、画面を開いた時の版を
 * 保存時に送り返す。版が届く前に保存させないことも含めて固定する。
 */
class PortalBpAvailabilityVersionJsTest {

    @Test
    void editSendsVersionCapturedWhenModalOpened() throws Exception {
        String js = new String(new ClassPathResource("static/portal/js/portal.js")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(js.contains("availabilityEditVersion = item.version"),
                "編集画面を開いた時の版を保持する");
        assertTrue(js.contains("version: id ? availabilityEditVersion : null"),
                "編集の保存に開いた時の版を添える");
        assertTrue(js.contains("$('#availabilitySaveButton').prop('disabled', true)"),
                "版と現在値が届く前に保存させない");
    }
}
