package com.ses.crm;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #452: スマホ幅で操作ボタン・ステータスが見切れないレイアウト契約。 */
class LeadMobileLayoutContractTest {

    @Test
    void actionsWrapAndSourceColumnHidesOnSmallScreens() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/crm/leads.html"));
        assertTrue(html.contains("lead-table"));
        assertTrue(html.contains("d-none d-md-table-cell"));
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/crm-leads.js"));
        assertTrue(js.contains("lead-actions d-flex flex-wrap"));
        assertFalse(js.contains("text-end text-nowrap"));
    }
}
