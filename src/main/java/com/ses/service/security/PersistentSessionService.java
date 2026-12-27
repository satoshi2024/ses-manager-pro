package com.ses.service.security;

import com.ses.dto.security.SessionSummary;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;

import java.util.List;

/** DBに失効状態を持つsession metadataサービス。 */
public interface PersistentSessionService {

    String TRACKED_ATTRIBUTE = "SES_SESSION_TRACKED";
    String SESSION_HASH_ATTRIBUTE = "SES_SESSION_HASH";

    /**
     * 第二要素が必須でないloginの成立時に、永続sessionを登録する（利用者行のlockの下）。
     *
     * @throws StaleLoginCredentialException パスワードの照合の後に、その利用者のパスワードが変わっていた場合
     */
    void register(HttpServletRequest request, Authentication authentication);

    /**
     * 第一要素だけが済んだloginを「第二要素の前」として登録する（{@code pending} の期限で切れ、同時sessionの上限に数えない）。
     * {@link #completeSecondFactor} で通常のsessionにする。行の種類は引数だけで決め、sessionの印を読み直さない（並んだ別のloginの
     * 確認の末尾が印を消しても、通常の行として登録しない。ENT-AUTH-D2 P3-2）。
     *
     * @param pending このloginの「第二要素の前」の印（本人のもの。nullは不可）
     * @throws StaleLoginCredentialException パスワードの照合の後に、その利用者のパスワードが変わっていた場合
     */
    void register(HttpServletRequest request, Authentication authentication, SecondFactorPending pending);

    /**
     * 覚えた端末のlogin（確認コードを省略する。#1527）を、第二要素が済んだloginと同じ行として登録する。利用者の行と端末の版の行のlockの下で、
     * 端末が取り消されていない・ロールが変わっていない・パスワードの変更を求められていないことをもう一度確かめる（端末は、パスワードの照合の
     * 前に確かめたもの）。
     *
     * @param deviceGeneration 確かめた端末の版
     * @return 登録したか。falseなら何も登録していない（呼出元が、今までどおり6桁を求める）
     * @throws StaleLoginCredentialException パスワードの照合の後に、その利用者のパスワードが変わっていた場合
     */
    boolean registerRememberedDevice(HttpServletRequest request, Authentication authentication, int deviceGeneration);

    /**
     * 第一要素だけで登録したsession（{@link SecondFactorPending} の印のあるlogin）を、第二要素が済んだsessionにする（利用者行のlockの下）。
     * ここで初めて同時sessionの上限に数え、有効期間を通常の長さにする。
     *
     * @param sessionHash 確認を始めた時に読んだ、そのloginの行のhandle（{@link #SESSION_HASH_ATTRIBUTE}）。sessionから読み直さない
     *                    （同じsessionで後から行われたloginの行を、先のloginの確認で済ませない）
     * @throws SecondFactorAlreadyCompletedException 並んだ別の要求が、同じ行を既に済ませている場合
     * @throws StaleLoginCredentialException 登録した行が失効・期限切れ・別の利用者のもの、または利用者が無効になっている場合
     */
    void completeSecondFactor(Authentication authentication, String sessionHash);

    boolean validateAndTouch(HttpServletRequest request, Authentication authentication);

    List<SessionSummary> list(Authentication authentication, HttpServletRequest request);

    void revoke(Long sessionId, Long userId, String currentHash, String reason);

    void revokeOthers(Long userId, String currentHash, String reason);

    void revokeAllForUser(Long userId, String reason);

    /**
     * 指定の本人のloginの行（{@link #SESSION_HASH_ATTRIBUTE} のhandle）を失効する。sessionからhandleを読み直さない（同じsessionの後の
     * loginの行を失効させない。ENT-AUTH-D2 P3-2）。
     */
    void revokeLogin(Authentication authentication, String sessionHash, String reason);

    /** 第二要素の前のlogin（パスワードだけが済んだ）の今の件数（本人の安全の設定に出す）。 */
    int countPendingLogins(Long userId);

    /** logout処理でHTTP session破棄前に現在行を失効する。 */
    void revokeCurrent(HttpServletRequest request, Authentication authentication, String reason);

    /**
     * HTTP session の属性「backup の静止中の最終利用」（RB-QUIESCE U-14。design.md §6.4）。静止中に通した要求の時刻を書き、
     * 解除の後の最初の要求の idle の判定に使ってから消す。
     */
    String QUIESCE_LAST_USE_ATTRIBUTE = "backupQuiesceLastUse";

    /**
     * backup の書込み静止の間の logout（U-8）で、解除の後に失効を書くための値を logout の時点で取っておく（DB へは書かない）。
     * 失効させる行が無い（永続 session が無効・未追跡の session・利用者が不明）なら null。
     */
    default CapturedRevocation captureCurrent(HttpServletRequest request, Authentication authentication, String reason) {
        return null;
    }

    /** {@link #captureCurrent} で取っておいた値で、現在行を logout の時点の時刻で失効する（解除後の書込み）。 */
    default void revokeCaptured(CapturedRevocation captured) {
        throw new UnsupportedOperationException("取っておいた値での失効に対応していません");
    }

    /** 解除の後に書く失効の値（session ID の生の値と IP は持たない）。 */
    record CapturedRevocation(String tenantId, String sessionHash, Long userId, java.time.LocalDateTime revokedAt,
                              String reason) {

        /** log へ出す要約（user ID・session hash の先頭 8 文字・時刻）。 */
        public String summary() {
            String hash = sessionHash == null ? "-" : sessionHash.substring(0, Math.min(8, sessionHash.length()));
            return "logout の失効（user=" + userId + "、session=" + hash + "、時刻=" + revokedAt + "）";
        }
    }
}
