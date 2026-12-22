package com.ses.service;

import com.ses.dto.closing.MonthlyClosingSummaryDto;

/**
 * 月次締めチェックリストサービス。
 */
public interface MonthlyClosingService {

    /** 対象月の5項目の件数と明細を集計する。 */
    MonthlyClosingSummaryDto summary(String month);

    /** 締めを記録する。(a)-(d)=0 を再検証し、管理者/マネージャーのみ許可。 */
    void confirmClosing(String month, Long userId, String role);

    /** 締めを解除する。管理者/マネージャーのみ許可。 */
    void reopenClosing(String month, Long userId, String role);

    /**
     * 締めが現在の状態で成立するかだけを検査する（未入力・未確定・未請求・未払BPが
     * 残っていないこと、会計照合に未解消差異が無いこと。締め済み月は
     * {@link #confirmClosing} と同じく冪等に通す）。承認申請の受付時に同じ検査を
     * して、条件を満たさない申請を作らないため（#631）。承認時の
     * {@link #confirmClosing} もロック取得後に同じ検査を再実行する。
     * 実行者ロールは承認時にしか分からないためここでは見ない。
     */
    void validateConfirmClosing(String month);

    /**
     * 締め解除が現在の状態で成立するかだけを検査する（対象月が締め済みであること）。
     * 承認申請の受付時用（#631）。承認時の {@link #reopenClosing} も再検査する。
     */
    void validateReopenClosing(String month);

    /** 対象月が締め済みか。 */
    boolean isClosed(String month);

    /**
     * 対象月が更新可能（未締め）であることを保証する共通ガード。
     * t_monthly_closing の対象行を FOR UPDATE でロックしたうえで判定するため、confirm と保護対象更新
     * （工数保存・請求取消等）を直列化する。呼び出し側の @Transactional 内で使用すること。
     * 締め済みなら例外を送出する。tenant 欠落は fail-closed。
     */
    void assertOpenForUpdate(String month);

    /**
     * {@link #assertOpenForUpdate(String)} のtenant明示版。休暇のように対象要員の
     * tenantを優先し、NULLのときだけ認証tenantへfallbackして解決したtenantを
     * 渡す経路（承認adapter等）から使う。tenantが空ならfail-closedで例外を送出する。
     */
    void assertOpenForUpdate(String tenantId, String month);

    /**
     * 対象月の締め行を FOR UPDATE でロックしたうえで、締め済みかどうかを返す（#858-11）。
     * 締め済みでも例外にせず、呼び出し側が返還起因の再請求振替など例外処理を決める。
     * ロックは呼び出し側トランザクションの終わりまで保持され、confirm と直列化する。
     */
    boolean lockAndIsClosed(String month);
}
