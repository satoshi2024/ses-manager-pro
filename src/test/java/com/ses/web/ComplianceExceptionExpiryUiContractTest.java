package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #844: 例外承認の有効期限（exceptionExpiresAt）が契約詳細とコンプライアンス一覧に表示される契約。 */
class ComplianceExceptionExpiryUiContractTest {

    @Test
    void contractDetailDeadlineColumnShowsExceptionExpiry() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/contract-compliance.js"));
        assertTrue(js.contains("f.status === 'EXCEPTION_APPROVED' && f.exceptionExpiresAt"));
        assertTrue(js.contains("cpp.finding.expiresAt"));
        assertTrue(js.contains("deadlineLines"));
    }

    @Test
    void complianceListShowsExceptionExpiry() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/compliance.js"));
        assertTrue(js.contains("f.status === 'EXCEPTION_APPROVED' && f.exceptionExpiresAt"));
        assertTrue(js.contains("cpp.finding.expiresAt"));
    }
}
