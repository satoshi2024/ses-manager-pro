package com.ses.common.util;

import com.ses.common.exception.BusinessException;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicyValidator {

    /**
     * 受けるパスワードの長さの上限（UTF-8 の byte 数）。prod の BCrypt は 72 byte より後ろを読まないため、超えた入力を受けると
     * 黙って切り捨てられ、先頭の 72 byte が同じ別の文字列でも login できてしまう。
     */
    public static final int MAX_BYTES = 72;

    /** 設定コードで管理する local の利用者の新しいパスワードの長さの下限（文字数）。 */
    public static final int MIN_LOCAL_LENGTH = 12;

    /** パスワードに含めてはならない、推測されやすい語（小文字で比べる）。 */
    private static final java.util.List<String> WEAK_WORDS = java.util.List.of("password", "passw0rd", "p@ssw0rd", "12345678",
            "qwerty", "asdfgh", "letmein", "welcome", "iloveyou", "administrator", "sesmanager", "ses-manager", "changeme",
            "abcdefgh", "11111111", "00000000");

    private PasswordPolicyValidator() {}

    /**
     * 設定コードで管理する local の利用者が新しく設定するパスワードの検査（ENT-AUTH-E A3）。12文字以上・72 byte 以内、利用者名・弱い語・
     * 同じ文字の繰返しを含まない。既存のパスワードの照合・login には使わない（遡らない）。
     */
    public static void validateLocal(String password, String username) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_LOCAL_LENGTH) {
            throw BusinessException.of("error.passwordPolicy.localLength", MIN_LOCAL_LENGTH);
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw BusinessException.of("error.passwordPolicy.tooLong");
        }
        String lower = java.text.Normalizer.normalize(password, java.text.Normalizer.Form.NFKC).toLowerCase(java.util.Locale.ROOT);
        String name = username == null ? "" : java.text.Normalizer.normalize(username, java.text.Normalizer.Form.NFKC).trim()
                .toLowerCase(java.util.Locale.ROOT);
        if (name.length() >= 3 && lower.contains(name) || WEAK_WORDS.stream().anyMatch(lower::contains)
                || lower.codePoints().distinct().count() < 5) {
            throw BusinessException.of("error.passwordPolicy.localWeak");
        }
    }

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


