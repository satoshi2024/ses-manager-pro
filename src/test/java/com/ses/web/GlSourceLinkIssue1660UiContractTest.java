package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1660: BP支払・入金履歴と仕訳の双方向リンク。
 * 仕訳が無い行・会計スイッチOFFではリンクを出さない（glEntryExists と表示条件で固定）。
 */
class GlSourceLinkIssue1660UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    private static String readJava(String relative) throws Exception {
        return Files.readString(Path.of("src/main/java").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 仕訳詳細からBP支払へ辿れる() throws Exception {
        String js = read("static/js/modules/gl-entries.js");
        assertThat(js).contains(
                "e.sourceType === 'BP_PAYMENT'",
                "/invoice?tab=bp-payment&bpPaymentId=",
                "gl.entry.sourceBpPayment",
                "/api/general-ledger/entries/by-bp-payment/",
                "/api/general-ledger/entries/by-invoice-payment/");
    }

    @Test
    void BP支払と入金履歴から仕訳へ辿れ仕訳が無い行には出ない() throws Exception {
        String js = read("static/js/modules/invoice.js");
        assertThat(js).contains(
                "showGl && bp.glEntryExists",
                "/general-ledger/entries?bpPaymentId=${bp.id}",
                "isGlLedgerVisible() && p.glEntryExists",
                "/general-ledger/entries?invoicePaymentId=${p.id}",
                "isGlLedgerVisible() && inv.glEntryExists");
    }

    @Test
    void 逆引きAPIは許可法人内だけを探し有無判定はスイッチOFFで出さない() throws Exception {
        String glApi = readJava("com/ses/controller/api/gl/GlAutoPostingApiController.java");
        assertThat(glApi).contains(
                "\"/entries/by-bp-payment/{bpPaymentId}\"",
                "\"/entries/by-invoice-payment/{paymentId}\"",
                "allowedEntityIdsForSourceLink",
                "SRC_BP_PAYMENT");

        String invoiceApi = readJava("com/ses/controller/api/InvoiceApiController.java");
        assertThat(invoiceApi).contains(
                "markBpPaymentGlEntryExists",
                "markPaymentGlEntryExists",
                "markInvoiceGlEntryExists",
                "!generalLedgerProperties.isEnabled()");
    }

    @Test
    void BP支払リンク文言は4言語そろう() throws Exception {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains("gl.entry.sourceBpPayment=");
        }
    }
}
