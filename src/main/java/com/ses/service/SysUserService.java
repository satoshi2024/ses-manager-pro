package com.ses.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.ses.entity.SysUser;
import org.springframework.security.core.Authentication;

/**
 * システムユーザーサービスインターフェース
 */
public interface SysUserService extends IService<SysUser> {

    /** ユーザー登録（権限グループ割当を含む）。 */
    void createUser(SysUser sysUser, Authentication authentication);

    /** ユーザー更新（ロール変更時の権限・scope失効を含む）。 */
    void updateUser(Long id, SysUser sysUser, Authentication authentication);

    /** 有効/無効切替（無効化時の所属クローズ・session失効を含む）。 */
    void updateUserStatus(Long id, Integer status, Authentication authentication);

    /** ユーザー削除（所属クローズ・session失効を含む）。 */
    void deleteUser(Long id, Authentication authentication);

    /**
     * 本人のパスワード変更。password（符号化済み）と初回パスワード変更要求（0へ戻す）の2列だけを更新する。
     * 認可列を書かないためactor epochは進めない（NF01計画 §4.1）。対象が無ければ404。
     *
     * <p>パスワードがloginに使える利用者（local loginが有効、またはbreak-glass・初期管理者の口座）とbootstrap sessionでは、今のsession
     * 以外のsessionを同じtransactionで失効させる（古いパスワードで入ったsessionを残さない。失効できなければ変更もしない）。</p>
     *
     * <p>利用者行をlockした後、行のパスワードが照合の時のもの（{@code verifiedPasswordHash}）と違えば409（照合の後に別の要求が変えた）。</p>
     *
     * @param verifiedPasswordHash 現在のパスワードの照合に使った行の {@code password}
     * @param currentSessionHash 今の永続sessionのhash（{@code PersistentSessionService.SESSION_HASH_ATTRIBUTE}）。追跡されていなければ
     *                           null で、その利用者のsessionを全て失効させる
     * @param bootstrapSession   本番初回bootstrap sessionの本人の変更か
     */
    void changeOwnPassword(Long userId, String verifiedPasswordHash, String encodedPassword, String currentSessionHash,
                           boolean bootstrapSession);
}
