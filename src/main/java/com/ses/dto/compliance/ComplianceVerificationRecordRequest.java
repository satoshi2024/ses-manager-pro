package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * R23-P1-01 §5: typed request DTO for reviewer verification record。
 * MapをAPI契約にしない。checked_byはセッションから取得（SecurityUtils.currentUserId）。
 */
@Data
public class ComplianceVerificationRecordRequest {
    private Long submittedReviewEventId;
    private Long reviewerSubjectId;
    private Long reviewerTypeId;
    @Size(max = 20, message = "error.compliance.validation.verificationKindTooLong")
    private String verificationKind;
    @Size(max = 20, message = "error.compliance.validation.resultTooLong")
    private String result;
    @Size(max = 50, message = "error.compliance.validation.methodCodeTooLong")
    private String methodCode;
    @Size(max = 50, message = "error.compliance.validation.authoritySourceCodeTooLong")
    private String authoritySourceCode;
    @Size(max = 200, message = "error.compliance.validation.authoritySourceNameTooLong")
    private String authoritySourceName;
    @Size(max = 1000, message = "error.compliance.validation.officialUrlReferenceTooLong")
    private String officialUrlReference;
    private String registrationIdentifier;
    private LocalDateTime checkedAt;
    private LocalDateTime sourceDataAsOf;
    private Integer maxAgeDays;
    private LocalDateTime validUntil;
    private Long evidenceDocumentId;
    private Long evidenceDocumentVersionId;
    @Size(max = 50, message = "error.compliance.validation.reviewPolicyVersionTooLong")
    private String reviewPolicyVersion;
    private String reviewPolicyHash;
    private Long mappingId;
    @Size(max = 50, message = "error.compliance.validation.mappingVersionTooLong")
    private String mappingVersion;
    private String mappingHash;
    private Long externalReviewEventId;
    @Size(max = 36, message = "error.compliance.validation.externalReviewChainIdTooLong")
    private String externalReviewChainId;
    @Size(max = 200, message = "error.compliance.validation.idempotencyKeyTooLong")
    private String idempotencyKey;
}
