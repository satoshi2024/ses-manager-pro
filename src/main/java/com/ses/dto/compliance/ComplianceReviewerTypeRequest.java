package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 §5: typed request DTO for reviewer type作成/更新。
 * MapをAPI契約にしない。
 */
@Data
public class ComplianceReviewerTypeRequest {
    @Size(max = 100, message = "error.compliance.validation.typeCodeTooLong")
    private String typeCode;
    @Size(max = 200, message = "error.compliance.validation.displayNameTooLong")
    private String displayName;
    @Size(max = 1000, message = "error.compliance.validation.descriptionTooLong")
    private String description;
    @Size(max = 200, message = "error.compliance.validation.credentialLabelTooLong")
    private String credentialLabel;
    private Boolean credentialRequired;
}
