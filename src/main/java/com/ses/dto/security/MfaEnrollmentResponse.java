package com.ses.dto.security;

import java.util.List;

/**
 * 認証アプリの登録の応答（保存させない）。{@link #toString()} には secret・QR・回復コードを出さない。
 *
 * @param enabled       登録が済んだか
 * @param secret        手入力の key（登録を始めた時だけ）
 * @param qrSvg         QR の SVG（登録を始めた時だけ）
 * @param recoveryCodes 回復コード（登録が済んだ時と作り直した時だけ）
 */
public record MfaEnrollmentResponse(boolean enabled, String secret, String qrSvg, List<String> recoveryCodes) {

    @Override
    public String toString() {
        return "MfaEnrollmentResponse[enabled=" + enabled + "]";
    }
}
