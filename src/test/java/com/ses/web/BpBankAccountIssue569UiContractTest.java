package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #569: BP銀行口座の表示名・バッジ色と入力上限の回帰テスト。 */
class BpBankAccountIssue569UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 口座種別と承認状態は表示名と状態別バッジで出す() throws Exception {
        String js = read("static/js/modules/bp-company.js");

        assertThat(js).contains(
                        "bpBankAccountTypeLabel(b.accountType)",
                        "bpBankApprovalLabel(b.approvalStatus)",
                        "bpBankApprovalBadgeClass(b.approvalStatus)",
                        "PENDING: 'bg-warning text-dark'",
                        "APPROVED: 'bg-success'",
                        "REJECTED: 'bg-danger'",
                        "bpCompany.bankAccount.type.",
                        "bpCompany.bankAccount.approval.")
                .doesNotContain("<span class=\"badge bg-success\">${b.approvalStatus}</span>",
                        "${escapeHtml(b.accountType || '')}");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.bankAccount.type.ORDINARY=",
                    "bpCompany.bankAccount.type.CURRENT=",
                    "bpCompany.bankAccount.approval.PENDING=",
                    "bpCompany.bankAccount.approval.APPROVED=",
                    "bpCompany.bankAccount.approval.REJECTED=",
                    "error.bpCompany.bankAccount.bankNameTooLong=",
                    "error.bpCompany.bankAccount.accountNumberRequired=");
        }
        assertThat(read("messages.properties")).contains(
                "bpCompany.bankAccount.type.ORDINARY=普通",
                "bpCompany.bankAccount.approval.PENDING=承認待ち");
        assertThat(read("messages_en.properties")).contains(
                "bpCompany.bankAccount.approval.PENDING=Pending approval");
    }
}
