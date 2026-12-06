package com.ses.service.security;

/**
 * アカウントロック（ログイン失敗回数管理）サービス。
 */
public interface AccountLockService {

    /** ログイン失敗回数の上限（この回数に達するとロック） */
    int MAX_FAILED = 5;

    /** ロック時間（分） */
    int LOCK_MINUTES = 30;

    /**
     * ログイン失敗を記録する。上限到達でアカウントをロックする。
     */
    void onLoginFailure(String username);

    /** 信頼済みuser IDとtenantに対する失敗を記録する（PWA再認証などログイン名非依存の入口用）。 */
    void onLoginFailure(Long userId, String tenantId);

    /**
     * ログイン成功時に失敗回数・ロックをリセットする。
     */
    void onLoginSuccess(String username);

    /** 管理者の解除・設定コードの完了。失敗回数・ロックを消す。 */
    void release(Long userId);
}
