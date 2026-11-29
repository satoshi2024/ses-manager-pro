package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 理由の要る管理者の操作。 */
public record OperationReasonRequest(
        @NotBlank(message = "{error.adminOperation.reasonRequired}")
        @Size(max = 200, message = "{securitySettings.reset.reasonTooLong}") String reason) {
}
