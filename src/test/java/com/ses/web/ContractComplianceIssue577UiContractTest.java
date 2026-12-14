package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #577: コンプライアンス指摘の内部コード表示名化と、状態・交付方法の多言語化。 */
class ContractComplianceIssue577UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 指摘コードはすべて表示名を持ち重複は対象で区別する() throws Exception {
        String js = read("static/js/modules/contract-compliance.js");

        for (String code : List.of("MISSING_DOCUMENT_DELIVERY", "MISSING_INSURANCE_CONFIRMATION",
                "MISSING_DISPATCH_RESPONSIBLE", "MISSING_CLIENT_RESPONSIBLE", "MISSING_COMMAND_PERSON",
                "MISSING_ORGANIZATION_LIMITATION_DATE", "MISSING_WORKPLACE_LIMITATION_DATE",
                "MISSING_INSTRUCTION_ROUTE", "SETTLEMENT_MISMATCH")) {
            assertThat(js).as(code).contains(code + ": { key:");
        }
        assertThat(js).contains("findingCodeLabel(f)", "findingTargetLabel(finding)",
                        "DOC:EMPLOYMENT_CONDITIONS_STATEMENT", "cpp.insurance.health")
                .doesNotContain("FINDING_CODE_LABELS[f.code] || f.code",
                        "label: '未対応'", "<code class=\"text-muted small\">");
    }

    @Test
    void 状態と交付方法は表示言語に合わせる() throws Exception {
        String js = read("static/js/modules/contract-compliance.js");
        String html = read("templates/contract/detail.html");

        assertThat(js).contains("compliance.status.open", "compliance.status.waived",
                "cpp.document.status.delivered");
        for (String method : List.of("EMAIL", "PORTAL", "PAPER", "OTHER")) {
            assertThat(html).contains("#{cpp.document.method." + method + "}");
        }

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "compliance.status.waived=", "cpp.finding.code.unknown=",
                    "cpp.insurance.health=", "cpp.document.method.EMAIL=",
                    "cpp.document.status.delivered=");
        }
        assertThat(read("messages_en.properties")).contains(
                "cpp.document.method.EMAIL=Email",
                "cpp.document.status.delivered=Delivered");
    }
}
