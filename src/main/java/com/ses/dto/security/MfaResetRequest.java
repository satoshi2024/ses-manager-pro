package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 管理者による認証アプリの登録の解除。理由は監査に残す。 */
public record MfaResetRequest(
        @NotBlank(message = "{securitySettings.reset.reasonRequired}")
        @Size(max = 200, message = "{securitySettings.reset.reasonTooLong}") String reason) {
}
