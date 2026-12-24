package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 P0-4: reviewer subject作成request（person-stable正本・§9）。
 */
@Data
public class ComplianceSubjectRequest {
    @Size(max = 100, message = "error.compliance.validation.subjectCodeTooLong")
    private String subjectCode;
    @Size(max = 200, message = "error.compliance.validation.displayNameTooLong")
    private String displayName;
    @Size(max = 200, message = "error.compliance.validation.organizationNameTooLong")
    private String organizationName;
}
