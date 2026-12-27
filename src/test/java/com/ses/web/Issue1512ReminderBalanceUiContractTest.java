package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1512: 督促画面（1件・一括）で送る前に請求額・入金済み・残高が見える。
 * #1532: 契約の稼働開始の事前確認がBP会社権限のAPIを直接呼ばない
 * （HRで403の知らせが出て事前確認も働かなかった）。
 */
class Issue1512ReminderBalanceUiContractTest {

    @Test
    void 督促画面に残高表があり単件と一括の両方で読み込む() throws Exception {
        String template = Files.readString(
                Path.of("src/main/resources/templates/invoice/list.html"), StandardCharsets.UTF_8);
        assertThat(template).contains("id=\"reminderBalanceTable\"",
                "#{invoice.reminder.paidTotal}", "#{invoice.payment.balance}",
                "id=\"reminderBalanceTotalRow\"");

        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/invoice.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("function loadReminderBalances(invoiceIds)",
                "/api/invoices/reminder-balances?invoiceIds=",
                "loadReminderBalances([invoiceId])",
                "loadReminderBalances(selectedInvoiceIds)",
                // 開き直し後に古い応答が届いても前の残高を出さない
                "reminderBalanceRequestSeq",
                "seq !== reminderBalanceRequestSeq");
        assertThat(template).contains("id=\"reminderBalanceWrap\"");
    }

    @Test
    void 契約の事前確認は契約配下のAPIだけを使う() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/contract.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("/bp-compliance-precheck");
        assertThat(js).doesNotContain("/api/bp-affiliations/engineer/",
                "/compliance-check'");
    }
}
