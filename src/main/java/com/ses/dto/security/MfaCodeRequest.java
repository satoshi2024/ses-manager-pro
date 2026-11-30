package com.ses.dto.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 確認コードの入力。{@link #toString()} には値を出さない（log・例外の文言）。 */
public record MfaCodeRequest(
        @NotBlank(message = "MFAコードは必須です")
        @Size(max = MfaCodeRequest.MAX_LENGTH, message = "{error.mfa.invalidCode}") String code) {

    /** 回復コード（区切りを含めて19文字）に余裕を持たせた上限。 */
    static final int MAX_LENGTH = 64;

    @Override
    public String toString() {
        return "MfaCodeRequest[]";
    }
}
