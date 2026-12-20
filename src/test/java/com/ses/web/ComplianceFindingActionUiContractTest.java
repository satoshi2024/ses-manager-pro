package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #843: 「対応開始」は IN_PROGRESS へ、「確認済にする」は ACKNOWLEDGED へ遷移する契約。 */
class ComplianceFindingActionUiContractTest {

    @Test
    void startButtonCallsInProgressAndAckButtonCallsAck() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/contract-compliance.js"));
        assertTrue(js.contains("cpp.finding.start"));
        assertTrue(js.contains("ContractCompliance.startFinding("));
        assertTrue(js.contains("/in-progress"));
        assertTrue(js.contains("cpp.finding.startDone"));
        assertTrue(js.contains("cpp.finding.ack"));
        assertTrue(js.contains("/ack"));
        // 対応開始の表示条件はサーバの遷移許可（OPEN / ACKNOWLEDGED）と一致する
        assertTrue(js.contains("const canStart = f.status === 'OPEN' || f.status === 'ACKNOWLEDGED'"));
        assertFalse(js.contains("cpp.finding.ack', '対応開始'"));
    }

    @Test
    void startAndAckLabelsExistInAllLanguages() throws Exception {
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = Files.readString(Path.of("src/main/resources/" + file));
            assertTrue(messages.contains("cpp.finding.start="), file);
            assertTrue(messages.contains("cpp.finding.startDone="), file);
            assertTrue(messages.contains("cpp.finding.ack="), file);
            assertTrue(messages.contains("cpp.finding.ackDone="), file);
        }
    }
}
