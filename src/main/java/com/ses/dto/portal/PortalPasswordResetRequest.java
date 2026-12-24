package com.ses.dto.portal;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * パスワード再設定の申請リクエスト（#1202）。
 * 登録有無を応答で区別しない（列挙防止）ため、検証は形式だけに留める。
 */
@Data
public class PortalPasswordResetRequest {

    @NotBlank(message = "error.portal.email.required")
    @Email(message = "error.portal.email.invalid")
    private String email;
}
