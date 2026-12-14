package com.ses.service.impl;

import com.ses.dto.candidate.CandidateStageChangeDto;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** #453: 理由・備考501文字以上が500ではなく検証エラーになること。 */
class CandidateStageChangeDtoValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private CandidateStageChangeDto dto(String reason, String remarks) {
        CandidateStageChangeDto dto = new CandidateStageChangeDto();
        dto.setStage("書類選考");
        dto.setExpectedVersion(1);
        dto.setReason(reason);
        dto.setRemarks(remarks);
        return dto;
    }

    private Set<String> messages(CandidateStageChangeDto dto) {
        return validator.validate(dto).stream().map(v -> v.getMessage()).collect(Collectors.toSet());
    }

    @Test
    void over500CharsRejected() {
        assertTrue(messages(dto("あ".repeat(501), null))
                .contains("error.candidate.validation.stageReasonTooLong"));
        assertTrue(messages(dto(null, "あ".repeat(600)))
                .contains("error.candidate.validation.stageRemarksTooLong"));
    }

    @Test
    void exactly500CharsAccepted() {
        assertTrue(messages(dto("あ".repeat(500), "い".repeat(500))).isEmpty());
    }
}
