package com.ses.service.ai;

import com.ses.config.AiConfig;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AI の外部送信の承認の規則（決定 ID の形と仮の値、署名日・失効日の判定）を値で固定する。以前は NF07 の決定の束縛と同じ規則であることを
 * 比べて固定していたが、NF07 の束縛を撤去した（ENT-FE-C3）ため、外部送信の側で独立に守る。外部送信の承認は NF07 の開閉と無関係で、緩めない。
 */
class AiExternalSendApprovalRuleContractTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 14);

    @Test
    void 決定IDの形式とplaceholderの判定() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("D01-NF07-2026-0001", "valid");
        expected.put("", "missing");
        expected.put("   ", "missing");
        expected.put("abc", "format");
        expected.put("-D01-2026", "format");
        expected.put("D01 2026 0001", "format");
        expected.put("D01/2026/0001", "format");
        expected.put("D01-TBD-0001", "placeholder");
        expected.put("pending-0001", "placeholder");
        expected.put("Unknown-2026", "placeholder");
        expected.put("D01-DRAFT-1", "placeholder");
        expected.put("XXXX-0001", "placeholder");
        expected.put("CHANGE-ME-01", "placeholder");
        expected.put("NONE", "placeholder");
        expected.put("null", "placeholder");
        expected.put("N-A", "format");
        expected.put("D01-2026-ＡＢ", "format");
        expected.put("D01:2026.0001_a", "valid");
        expected.put("a".repeat(64), "valid");
        expected.put("a".repeat(65), "format");
        expected.forEach((candidate, kind) -> {
            AiConfig config = AiExternalSendApprovalFixtures.approvedConfig(TODAY);
            config.getExternalSendApproval().setDecisionId(candidate);
            assertThat(classify(AiExternalSendApproval.evaluate(config, TODAY).violations()))
                    .as("決定ID「%s」", candidate).isEqualTo(kind);
        });
    }

    @Test
    void 署名日と失効日の判定() {
        Map<List<String>, Set<String>> expected = new LinkedHashMap<>();
        expected.put(List.of("2026-11-01", "2027-10-31"), Set.of());
        expected.put(List.of("2026-11-15", "2027-05-31"), Set.of("signedOn.future"));
        expected.put(List.of("2025-11-01", "2026-11-14"), Set.of("expiresOn.expired", "expiresOn.tooLong"));
        expected.put(List.of("2026-11-10", "2026-11-10"), Set.of("expiresOn.expired", "expiresOn.notAfterSignedOn"));
        expected.put(List.of("2026-11-10", "2026-11-09"), Set.of("expiresOn.expired", "expiresOn.notAfterSignedOn"));
        expected.put(List.of("2026-11-01", "2027-11-02"), Set.of());
        expected.put(List.of("2026-11-01", "2027-11-03"), Set.of("expiresOn.tooLong"));
        expected.put(List.of("2026/11/01", "2027-05-31"), Set.of("signedOn.format"));
        expected.put(List.of("", "2027-05-31"), Set.of("signedOn.missing"));
        expected.put(List.of("2026-11-01", ""), Set.of("expiresOn.missing"));
        expected.forEach((dates, codes) -> {
            AiConfig config = AiExternalSendApprovalFixtures.approvedConfig(TODAY);
            config.getExternalSendApproval().setSignedOn(dates.get(0));
            config.getExternalSendApproval().setExpiresOn(dates.get(1));
            Set<String> found = new TreeSet<>();
            AiExternalSendApproval.evaluate(config, TODAY).violations().stream()
                    .filter(code -> code.startsWith("signedOn.") || code.startsWith("expiresOn.")).forEach(found::add);
            assertThat(found).as("署名日・失効日 %s", dates).isEqualTo(codes);
        });
    }

    private static String classify(List<String> violations) {
        for (String kind : List.of("missing", "format", "placeholder")) {
            if (violations.contains("decisionId." + kind)) {
                return kind;
            }
        }
        return "valid";
    }
}
