package com.ses.service.changerequest.impl;

import com.ses.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** #494: 不正な変更申請payloadを下書き作成時点で400にする。 */
class EngineerChangeRequestValidatePayloadTest {

    private final EngineerChangeRequestServiceImpl service = new EngineerChangeRequestServiceImpl(
            null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null, null, null, null);

    private void assertBad(String type, Map<String, Object> payload) {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.validatePayload(type, payload));
        assertEquals(400, e.getCode());
    }

    @Test
    void プロフィールの不正値を拒否する() {
        assertBad("profile.change", Map.of("email", "not-an-email"));
        assertBad("profile.change", Map.of("phone", "abc-phone"));
        assertBad("profile.change", Map.of("experienceYears", -5));
        assertBad("profile.change", Map.of("fullName", "あ".repeat(200)));
        assertBad("profile.change", Map.of("expectedUnitPrice", -10000));
        assertDoesNotThrow(() -> service.validatePayload("profile.change",
                Map.of("email", "a@example.com", "phone", "090-1234-5678", "experienceYears", 5)));
    }

    @Test
    void スキルと職務経歴の不正値を拒否する() {
        assertBad("skill.change", Map.of("skills",
                List.of(Map.of("skillId", 1, "proficiency", "初級", "experienceYears", -3))));
        assertBad("career.change", Map.of("careers", List.of(Map.of(
                "projectName", "案件", "periodFrom", "2026-12-01", "periodTo", "2025-01-01", "teamSize", 5))));
        assertBad("career.change", Map.of("careers", List.of(Map.of(
                "projectName", "案件", "teamSize", -5))));
        assertBad("career.change", Map.of("careers", List.of(Map.of(
                "projectName", "案件", "teamSize", 0))));
        assertDoesNotThrow(() -> service.validatePayload("career.change", Map.of("careers",
                List.of(Map.of("projectName", "案件", "periodFrom", "2025-01-01",
                        "periodTo", "2026-12-01", "teamSize", 5)))));
    }
}
