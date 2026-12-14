package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #409: 受信インボイス一覧の詳細・絞り込み・0件表示・ステータス表示名化。 */
class Issue409InboundInvoiceUiContractTest {

    @Test
    void 一覧に絞り込みと詳細導線があり内部コードをそのまま出さない() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/invoice/inbound.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"inboundStatusFilter\"", "#{inboundInvoice.table.invoiceNumber}",
                "#{inboundInvoice.table.matchStatus}");
        assertThat(html).doesNotContain("bg-dark", "table-dark");

        String js = Files.readString(Path.of("src/main/resources/static/js/modules/inbound-invoice.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("inboundInvoice.empty", "showInboundDetail",
                "inboundInvoice.status.pendingReview", "inboundInvoice.match.matched");
        assertThat(js).doesNotContain("SES.escapeHtml(inv.status)");
    }
}
