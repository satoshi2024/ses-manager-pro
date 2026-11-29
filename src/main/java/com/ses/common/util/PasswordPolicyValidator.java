package com.ses.common.util;

import com.ses.common.exception.BusinessException;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicyValidator {

    /**
     * 受けるパスワードの長さの上限（UTF-8 の byte 数）。prod の BCrypt は 72 byte より後ろを読まないため、超えた入力を受けると
     * 黙って切り捨てられ、先頭の 72 byte が同じ別の文字列でも login できてしまう。
     */
    public static final int MAX_BYTES = 72;

    private PasswordPolicyValidator() {}

    /**
     * 新しく設定するパスワードの検査。8文字以上・英字と数字を含み、UTF-8 で {@value #MAX_BYTES} byte 以内。違反は BusinessException。
     * 設定の時だけに使い、既存のパスワードの照合・login には使わない。
     */
    public static void validate(String password) {
        if (password == null || password.length() < 8
                || !password.matches(".*[A-Za-z].*") || !password.matches(".*[0-9].*")) {
            throw BusinessException.of("error.passwordPolicy");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw BusinessException.of("error.passwordPolicy.tooLong");
        }
    }
}


