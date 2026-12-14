package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #458: マイポータル共通部の文言が多言語化されている契約。 */
class MyPortalI18nContractTest {

    @Test
    void sidebarHeaderAndDashboardUseMessageKeys() throws Exception {
        String sidebar = Files.readString(Path.of("src/main/resources/templates/layout/sidebar.html"));
        assertTrue(sidebar.contains("#{menu.myAssetsAccounts}"));
        assertFalse(sidebar.contains("<span>貸与資産・アカウント</span>"));
        String header = Files.readString(Path.of("src/main/resources/templates/layout/header.html"));
        assertTrue(header.contains("#{pwa.status.online}"));
        String common = Files.readString(Path.of("src/main/resources/static/js/common.js"));
        assertTrue(common.contains("SES.i18n.t('pwa.status.online'"));
        String dashboard = Files.readString(Path.of("src/main/resources/static/js/modules/my-dashboard.js"));
        assertTrue(dashboard.contains("engineerStatusLabel(data.status)"));
        assertTrue(dashboard.contains("'engineer.status.active'"));
        String advice = Files.readString(Path.of("src/main/java/com/ses/config/GlobalControllerAdvice.java"));
        assertTrue(advice.contains("\"user.role.member\""));
    }
}
