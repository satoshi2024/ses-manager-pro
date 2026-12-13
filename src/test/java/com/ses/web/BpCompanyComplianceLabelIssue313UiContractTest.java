package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #313 BP会社一覧の法適用表示名の回帰テスト。 */
class BpCompanyComplianceLabelIssue313UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 適用対象外は取適法ではなく適用対象外と表示する() throws Exception {
        String js = read("static/js/modules/bp-company.js");

        assertThat(js).contains("bpComplianceLabel(c.complianceApplicability)",
                        "FREELANCE_ACT: ['status-info', 'フリーランス法']",
                        "SUBCOMMITTEE_ACT: ['status-primary', '取適法']",
                        "EXEMPT: ['status-secondary', '適用対象外']",
                        "bpCompany.compliance.unchecked")
                // 旧実装（FREELANCE_ACT 以外はすべて取適法）が残っていないこと
                .doesNotContain("c.complianceApplicability === 'FREELANCE_ACT' ?");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.compliance.FREELANCE_ACT=",
                    "bpCompany.compliance.SUBCOMMITTEE_ACT=",
                    "bpCompany.compliance.EXEMPT=",
                    "bpCompany.compliance.unchecked=");
        }
        assertThat(read("messages.properties")).contains(
                "bpCompany.compliance.EXEMPT=適用対象外",
                "bpCompany.compliance.SUBCOMMITTEE_ACT=取適法",
                "bpCompany.compliance.FREELANCE_ACT=フリーランス法",
                "bpCompany.compliance.unchecked=未確認");
    }
}
