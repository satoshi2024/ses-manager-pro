package com.ses.dto.candidate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 候補者ステージ変更入力。expectedVersionは必須。 */
@Data
public class CandidateStageChangeDto {
    @NotBlank
    private String stage;
    @NotNull
    private Integer expectedVersion;
    @Size(max = 500, message = "error.candidate.validation.stageReasonTooLong")
    private String reason;
    @Size(max = 500, message = "error.candidate.validation.stageRemarksTooLong")
    private String remarks;
}
