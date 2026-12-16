package com.ses.service.security;

/**
 * 管理者を含む変更（役割・状態・削除・権限グループの割当て）が commit された時の通知先（ENT-UI-D）。画面「機能の開放」の撤去により
 * 現在の実装は無い（拡張点として残す）。
 * {@link AdministratorContinuityGuard} が、変更を拒否しなかった transaction の commit の後に1回呼ぶ。
 */
public interface AdministratorChangeListener {

    /**
     * commit の後に、変更した要求の thread で呼ぶ。終わった transaction の接続がまだ thread に結び付いているため、DB の読み書きは別の
     * thread（か、その transaction の外）で行う。例外は変更の結果に影響しない。
     */
    void onAdministratorChangeCommitted();
}
