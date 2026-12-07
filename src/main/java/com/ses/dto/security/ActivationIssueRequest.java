package com.ses.dto.security;

import com.ses.service.security.UserActivationPurpose;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 設定コードの発行。 */
public record ActivationIssueRequest(
        @NotNull(message = "{error.activation.purposeRequired}") UserActivationPurpose purpose,
        @Size(max = 200, message = "{securitySettings.reset.reasonTooLong}") String reason) {
}
