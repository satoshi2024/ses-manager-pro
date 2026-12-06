package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 本人の設定の画面の入力。{@link #toString()} に何も出さない。 */
public record ActivationRequest(
        @NotBlank(message = "{error.activation.invalid}") @Size(max = 64, message = "{error.activation.invalid}") String code,
        @Size(max = 1024, message = "{error.password.currentInvalid}") String currentPassword,
        @Size(max = 1024, message = "{error.passwordPolicy.tooLong}") String newPassword,
        @Size(max = 16, message = "{error.mfa.invalidCode}") String confirmationCode) {

    @Override
    public String toString() {
        return "ActivationRequest[]";
    }
}
