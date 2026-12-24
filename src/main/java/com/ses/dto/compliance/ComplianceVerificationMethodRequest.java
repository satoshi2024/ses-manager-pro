package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * R23-P1-01 §3.8（P0-3）: verification method request。
 */
@Data
public class ComplianceVerificationMethodRequest {
    @Size(max = 50, message = "error.compliance.validation.methodCodeTooLong")
    private String methodCode;
    @Size(max = 200, message = "error.compliance.validation.methodNameTooLong")
    private String methodName;
    @Size(max = 1000, message = "error.compliance.validation.descriptionTooLong")
    private String description;
    private Boolean enabled;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
}
