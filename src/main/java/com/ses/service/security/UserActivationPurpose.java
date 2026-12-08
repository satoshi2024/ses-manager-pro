package com.ses.service.security;

import java.time.Duration;

/** 設定コードの目的と、期限の長さ。 */
public enum UserActivationPurpose {
    /** 初めての設定（パスワードと認証アプリ）。 */
    INITIAL(Duration.ofHours(72)),
    /** パスワードの再設定（登録済みの人は認証アプリの確認も要る）。 */
    PASSWORD_RESET(Duration.ofHours(24)),
    /** 認証アプリの再設定（今のパスワードも要る）。 */
    MFA_RESET(Duration.ofHours(24)),
    /**
     * 緊急の口座の登録し直し（パスワードと認証アプリの両方。端末の紛失・保持者の交代。ENT-BREAKGLASS-UI B2）。一般の発行
     * （{@link UserActivationService#issue}）では出せず、起票1名と別の管理者1名の承認の後に、承認した管理者へだけ出す
     * （{@code BreakGlassAccountResetService}）。今の登録とパスワードは、使い終えるまで残る。
     */
    BREAK_GLASS_RESET(Duration.ofHours(24));

    private final Duration lifetime;

    UserActivationPurpose(Duration lifetime) {
        this.lifetime = lifetime;
    }

    public Duration lifetime() {
        return lifetime;
    }
}
