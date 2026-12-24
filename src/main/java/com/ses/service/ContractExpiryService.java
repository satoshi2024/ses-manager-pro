package com.ses.service;

import java.time.LocalDate;

/**
 * 終了日を過ぎた稼動中契約の自動終了（#1219）。
 */
public interface ContractExpiryService {

    /**
     * 契約1件を、終了日を過ぎていて確定待ちの更新ドラフトが無ければ「終了」へ遷移させる。
     *
     * <p>候補選定（{@code ContractMapper.selectExpiredActiveForTenant}）の後に状態が
     * 変わっている可能性があるため、契約行ロックを取得したうえで再判定する。
     * 要員の Bench 戻しは遷移に伴い {@code EngineerStatusService.releaseIfIdle} が行い、
     * 他の稼動中契約・進行中提案・解約期間内の契約がある要員は Bench にならない。
     *
     * @param contractId 対象契約
     * @param today      tenant の時刻帯での基準日
     * @return 終了へ遷移させたら true（対象外・既に遷移済み・確定待ちドラフト有りは false）
     */
    boolean expireIfEnded(Long contractId, LocalDate today);
}
