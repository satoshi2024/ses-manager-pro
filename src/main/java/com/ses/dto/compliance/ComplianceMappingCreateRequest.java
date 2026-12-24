package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/**
 * R23-P1-01 §5: typed request DTO for mapping version作成。
 * MapをAPI契約にしない（既存Base APIのMap/entity契約の置換）。
 */
@Data
public class ComplianceMappingCreateRequest {
    @Size(max = 100, message = "error.compliance.validation.mappingCodeTooLong")
    private String mappingCode;
    @Size(max = 50, message = "error.compliance.validation.mappingVersionTooLong")
    private String mappingVersion;
    private LocalDate effectiveFrom;
    private LocalDate effectiveTo;
    @jakarta.validation.Valid
    private List<ComplianceMappingSourceInput> sources;
}
