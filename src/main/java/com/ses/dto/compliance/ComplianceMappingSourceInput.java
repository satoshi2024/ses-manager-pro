package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/**
 * G2 mapping version作成のsource入力（Phase A step 3）。
 */
@Data
public class ComplianceMappingSourceInput {
    @Size(max = 100, message = "error.compliance.validation.mappingSourceCodeTooLong")
    private String sourceCode;
    @Size(max = 1000, message = "error.compliance.validation.sourceUrlTooLong")
    private String sourceUrl;
    @Size(max = 100, message = "error.compliance.validation.sourceVersionTooLong")
    private String sourceVersion;
    private LocalDate confirmedOn;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
}
