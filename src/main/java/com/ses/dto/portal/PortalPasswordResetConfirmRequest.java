package com.ses.dto.portal;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * パスワード再設定の確定リクエスト（#1202）。
 * token・email一致・期限・未使用をすべて検証する（招待受諾と同じ方式）。
 */
@Data
public class PortalPasswordResetConfirmRequest {

    @NotBlank(message = "error.portal.passwordReset.tokenRequired")
    private String token;

    @NotBlank(message = "error.portal.email.required")
    @Email(message = "error.portal.email.invalid")
    private String email;

    @NotBlank(message = "error.portal.password.required")
    @Size(min = 8, max = 72, message = "error.portal.password.length")
    private String password;
}
