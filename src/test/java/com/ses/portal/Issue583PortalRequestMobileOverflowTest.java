package com.ses.portal;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #583: スマホ幅で問い合わせカードが横方向にオーバーフローしない契約。 */
class Issue583PortalRequestMobileOverflowTest {

    @Test
    void requestCardContentShrinksWithinViewport() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/portal/js/portal-service-desk.js"));
        assertTrue(js.contains("<div style=\"min-width: 0; flex: 1 1 auto;\">"), js);
        assertTrue(js.contains("style=\"max-width: min(600px, 100%);\""), js);
        assertFalse(js.contains("style=\"max-width: 600px;\""), js);
    }
}
