package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * login の確認コードの入力（{@code /api/security/mfa/verify} だけ。登録と直前の確認は {@link MfaCodeRequest}）。{@link #toString()} には値を
 * 出さない（log・例外の文言）。
 *
 * @param rememberDevice この端末での確認コードの省略を選んだか（無ければ選んでいない。受けるかは server が決める。#1527）
 */
public record MfaVerifyRequest(
        @NotBlank(message = "error.mfa.codeRequired")
        @Size(max = MfaCodeRequest.MAX_LENGTH, message = "error.mfa.invalidCode") String code,
        Boolean rememberDevice) {

    @Override
    public String toString() {
        return "MfaVerifyRequest[]";
    }
}
