package com.ses.service.portal;

import com.ses.entity.PortalUser;

/**
 * ポータルパスワード再設定tokenの発行（#1202）。
 * 本人申請（列挙防止のため応答は一律）と管理者送信の両経路で共用する。
 * tokenは1時間有効・1回限り・hash保存で、発行のたびに旧tokenを失効させる。
 */
public interface PortalPasswordResetService {

    /**
     * 再設定リンクを発行してメール送信する。
     * user・組織が停止中など発行できない場合は何もせず false を返す
     * （本人申請ではこの結果を応答へ出さないこと。列挙防止）。
     *
     * @param requestedBy SELF（本人申請）/ ADMIN（管理者送信）
     * @return 発行して送信を依頼した場合 true
     */
    boolean issueAndSend(PortalUser user, String requestedBy);
}
