package com.ses.service.security;

import java.time.Duration;

/** 設定コードの目的と、期限の長さ。 */
public enum UserActivationPurpose {
    /** 初めての設定（パスワードと認証アプリ）。 */
    INITIAL(Duration.ofHours(72)),
    /** パスワードの再設定（登録済みの人は認証アプリの確認も要る）。 */
    PASSWORD_RESET(Duration.ofHours(24)),
    /** 認証アプリの再設定（今のパスワードも要る）。 */
    MFA_RESET(Duration.ofHours(24));

    private final Duration lifetime;

    UserActivationPurpose(Duration lifetime) {
        this.lifetime = lifetime;
    }

    public Duration lifetime() {
        return lifetime;
    }
}
