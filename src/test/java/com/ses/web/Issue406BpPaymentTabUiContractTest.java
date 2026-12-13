package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #406: BP支払タブの自動読込・Enter検索・0件表示。 */
class Issue406BpPaymentTabUiContractTest {

    @Test
    void タブ表示で自動読込しEnter検索と0件表示がある() throws IOException {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/invoice.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("getElementById('bp-payment-tab')?.addEventListener('shown.bs.tab', loadBpPayments)");
        assertThat(js).contains("getElementById('bpSearchForm')?.addEventListener('submit'");
        assertThat(js).contains("invoice.bpPayment.empty");

        String html = Files.readString(Path.of("src/main/resources/templates/invoice/list.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("<form id=\"bpSearchForm\"");
        assertThat(html).contains("type=\"submit\" id=\"btnSearchBpPayment\"");
    }
}
