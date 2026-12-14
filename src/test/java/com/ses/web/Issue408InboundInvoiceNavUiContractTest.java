package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #408: 受信インボイス画面へのサイドバー導線（m_menu の inbound-invoice 権限で表示）。 */
class Issue408InboundInvoiceNavUiContractTest {

    @Test
    void サイドバーに受信インボイスリンクがある() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/layout/sidebar.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("allowedMenus.contains('inbound-invoice')",
                "@{/inbound-invoice}", "#{menu.inboundInvoice}");
    }
}
