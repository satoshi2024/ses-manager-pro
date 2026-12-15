package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #586: 証憑ボタンは確認前だけに出し、許可外形式は送信前に弾く契約。 */
class Issue586CertificationEvidenceUiTest {

    @Test
    void evidenceButtonOnlyForPreVerificationStatesAndTypeCheckedClientSide() throws Exception {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/my-certification-learning-skill-gap.js"));
        assertTrue(js.contains("(state === 'DRAFT' || state === 'SUBMITTED')"), js);
        assertTrue(js.contains("(record.recordState === 'DRAFT' || record.recordState === 'SUBMITTED')"), js);
        assertFalse(js.contains("state !== 'CANCELLED' && state !== 'REJECTED'"), js);
        assertTrue(js.contains("t('myCertGap.evidence.invalidType')"), js);
        for (String file : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String catalog = Files.readString(Path.of("src/main/resources", file));
            assertTrue(catalog.contains("myCertGap.evidence.invalidType="), file);
            assertTrue(catalog.contains("certification.evidence.uploadNotAllowed="), file);
        }
    }
}
