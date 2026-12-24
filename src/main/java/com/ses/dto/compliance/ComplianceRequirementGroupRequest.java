package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 P0-1: requirement group作成request。
 */
@Data
public class ComplianceRequirementGroupRequest {
    @Size(max = 100, message = "error.compliance.validation.groupCodeTooLong")
    private String groupCode;
    @Size(max = 200, message = "error.compliance.validation.displayNameTooLong")
    private String displayName;
    @jakarta.validation.constraints.Positive(message = "error.compliance.validation.minimumDistinctReviewersPositive")
    private Integer minimumDistinctReviewers;
}
