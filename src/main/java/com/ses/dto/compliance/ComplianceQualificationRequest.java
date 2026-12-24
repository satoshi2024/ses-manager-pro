package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 P0-4: subject×資格association request（§9・G2-SUBJECT-01）。
 * registration identifierはmaskedのみ（full値はverification event側でAES-GCM暗号化）。
 */
@Data
public class ComplianceQualificationRequest {
    private Long reviewerTypeId;
    @Size(max = 255, message = "error.compliance.validation.registrationIdentifierMaskedSnapshotTooLong")
    private String registrationIdentifierMaskedSnapshot;
    @Size(max = 200, message = "error.compliance.validation.registrationIdentifierLabelTooLong")
    private String registrationIdentifierLabel;
}
