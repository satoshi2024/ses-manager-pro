package com.ses.dto.compliance;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * R23-P1-01 §5: typed request DTO for reviewer verification revoke。
 * MapをAPI契約にしない。revoked_byはセッションから取得。
 */
@Data
public class ComplianceVerificationRevokeRequest {
    private Long targetVerificationEventId;
    private String reason;
    // idempotency_key VARCHAR(200)。超過はDBエラー500にせず項目別400にする（#1445）。
    @Size(max = 200, message = "compliance.gate.idempotencyKeyTooLong")
    private String idempotencyKey;
}
