package com.ses.service.scheduler;

import com.ses.mapper.ContractMapper;
import com.ses.service.EngineerStatusService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * 解約日を過ぎた解約契約の要員を Bench へ戻す日次バッチ（#630）。
 *
 * <p>解約の承認時点では解約日までの稼動が残るため要員を Bench にしない
 * （{@code EngineerStatusServiceImpl.releaseIfIdle} が解約期間内の契約を数える）。
 * その代わり、解約日の翌日以降にこのバッチが同じ判定を再実行する。候補は
 * 「解約日を過ぎた解約契約を持ち、まだ稼動中の要員」だけで、進行中の提案や
 * 他の稼動中・解約期間内の契約がある要員は releaseIfIdle が Bench にしない。
 * 要員ごとに releaseIfIdle の transaction で処理するため、1件の失敗で
 * 他の要員の更新まで巻き戻さない（例外自体は握り潰さずバッチを失敗させる）。
 */
@Component
@RequiredArgsConstructor
public class CancelledContractEngineerStatusScheduler {

    private final ContractMapper contractMapper;
    private final EngineerStatusService engineerStatusService;
    private final Clock clock;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;

    @Scheduled(cron = "0 10 0 * * *")
    @SchedulerLock(name = "cancelledContractEngineerStatusDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    public void releaseExpiredCancelledContracts() {
        tenantAwareBatchRunner.run(this::releaseForTenant);
    }

    /**
     * 1 tenant 分の処理。tenant context設定済みであること。基準日は releaseIfIdle と
     * 同じ Clock・tenant 時刻帯から取る（候補選定と再判定で日付をずらさない）。
     */
    public int releaseForTenant(String tenantId) {
        LocalDate today = LocalDate.now(clock.withZone(AccountingTenantContextHolder.getZoneId()));
        List<Long> engineerIds = contractMapper
                .selectEngineerIdsWithExpiredCancelledContractForTenant(tenantId, today);
        if (engineerIds == null) {
            return 0;
        }
        engineerIds.forEach(engineerStatusService::releaseIfIdle);
        return engineerIds.size();
    }
}
