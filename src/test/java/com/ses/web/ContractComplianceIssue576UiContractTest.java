package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #576: 例外承認のprompt廃止と、担当者・36協定の選択式化。 */
class ContractComplianceIssue576UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 例外承認は日時ピッカー付きモーダルで入力する() throws Exception {
        String js = read("static/js/modules/contract-compliance.js");
        assertThat(js).contains("type=\"datetime-local\"", "cpp-exception-expires",
                        "cpp.finding.expiresAt", "Swal.showValidationMessage")
                .doesNotContain("prompt(", "window.prompt");
    }

    @Test
    void 担当者と36協定は数値ID手入力ではなく選択式で現在値を保持する() throws Exception {
        String html = read("templates/contract/detail.html");
        String js = read("static/js/modules/contract-compliance.js");

        for (String id : List.of("cpp-agreementReferenceId", "cpp-commandPersonContactId",
                "cpp-dispatchResponsibleUserId", "cpp-clientResponsibleContactId")) {
            assertThat(html).contains("<select id=\"" + id + "\"");
            assertThat(html).doesNotContain("type=\"number\" id=\"" + id + "\"");
        }
        assertThat(js).contains("fillSelectOptions('#cpp-commandPersonContactId'",
                "detail.customerContacts", "detail.dispatchResponsibleUsers",
                "detail.overtimeAgreements", "cpp.select.currentValue");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "cpp.select.currentValue=", "cpp.finding.expiresAt=",
                    "contract.compliance.invalidAgreement=");
        }
    }
}
