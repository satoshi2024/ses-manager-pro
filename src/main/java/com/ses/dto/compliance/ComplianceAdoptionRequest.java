package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 §5: typed request DTO for adoption（approve/reject/revoke）。
 * MapをAPI契約にしない。adopted_byはセッションから取得（SecurityUtils.currentUserId）。
 */
@Data
public class ComplianceAdoptionRequest {
    private Long identityVerificationEventId;
    private Long qualificationVerificationEventId;
    private Long activeStatusVerificationEventId;
    private Long authorshipVerificationEventId;
    private Long evidenceDocumentId;
    private Long evidenceDocumentVersionId;
    private String reason;
    // idempotency_key VARCHAR(200)。超過はDBエラー500にせず項目別400にする（#1445）。
    @Size(max = 200, message = "compliance.gate.idempotencyKeyTooLong")
    private String idempotencyKey;
}
