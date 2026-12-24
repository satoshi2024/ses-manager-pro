package com.ses.dto.portal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * ログイン中のパスワード変更リクエスト（#1202）。
 * 現在のパスワードの照合を必須にし、変更後は全sessionを失効させる。
 */
@Data
public class PortalChangePasswordRequest {

    @NotBlank(message = "error.portal.password.required")
    private String currentPassword;

    @NotBlank(message = "error.portal.password.required")
    @Size(min = 8, max = 72, message = "error.portal.password.length")
    private String newPassword;
}
