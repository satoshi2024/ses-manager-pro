package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理者による認証アプリの登録の解除。理由は監査に残す。
 *
 * @param reason             理由
 * @param confirmedRemaining 解除すると緊急の口座の条件を割る時に、確かめた「解除した後の数」（割らない時は不要）
 */
public record MfaResetRequest(
        @NotBlank(message = "{securitySettings.reset.reasonRequired}")
        @Size(max = 200, message = "{securitySettings.reset.reasonTooLong}") String reason,
        Integer confirmedRemaining) {

    public MfaResetRequest(String reason) {
        this(reason, null);
    }
}
