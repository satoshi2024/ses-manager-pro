package com.ses.dto.security;

import com.ses.service.security.UserActivationPurpose;

import java.time.LocalDateTime;

/**
 * 発行した設定コード（この応答だけに載せる。保存させない）。{@link #toString()} にコードと path を出さない。
 *
 * @param code      設定コード
 * @param path      本人が開く path（コードは fragment。server の log・Referer に出ない）
 * @param purpose   目的
 * @param expiresAt 期限
 */
public record ActivationIssuedResponse(String code, String path, UserActivationPurpose purpose, LocalDateTime expiresAt) {

    @Override
    public String toString() {
        return "ActivationIssuedResponse[purpose=" + purpose + "]";
    }
}
