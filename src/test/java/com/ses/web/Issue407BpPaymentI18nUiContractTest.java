package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #407: 階層追加モーダルの多言語化と支払状態変更のSwal化。 */
class Issue407BpPaymentI18nUiContractTest {

    @Test
    void モーダル文言はi18nキーで支払状態変更はSwalを使う() throws IOException {
        String html = Files.readString(Path.of("src/main/resources/templates/invoice/list.html"),
                StandardCharsets.UTF_8);
        assertThat(html).contains("#{invoice.bpPayment.layerAdd}", "#{invoice.bpPayment.layerOrder}",
                "#{invoice.bpPayment.payeeBpCompany}", "#{invoice.bpPayment.amountYen}",
                "#{invoice.bpPayment.remarks}");
        assertThat(html).doesNotContain("<h5 class=\"modal-title\">階層追加</h5>");

        String js = Files.readString(Path.of("src/main/resources/static/js/modules/invoice.js"),
                StandardCharsets.UTF_8);
        String fn = js.substring(js.indexOf("async function updateBpPaymentStatus"));
        fn = fn.substring(0, fn.indexOf("\n}\n"));
        assertThat(fn).contains("Swal.fire", "input: 'date'", "inputValidator");
        assertThat(fn).doesNotContain("prompt(", "confirm(", "alert(");
        assertThat(js).contains("invoice.bpPayment.layerAdd");
    }
}
