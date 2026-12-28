package com.ses.scheduler.gl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 自動仕訳の未処理依頼（PENDING）を定期回収するスケジューラ（#1570）。
 * ShedLockの制約上、戻り値は必ず {@code void} とする。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GlAutoPostingScheduler {

    private final GeneralLedgerProperties properties;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;
    private final GlAutoPostingService autoPostingService;

    @Scheduled(fixedDelay = 60_000L)
    @SchedulerLock(name = "glAutoPostingDispatch", lockAtLeastFor = "PT10S", lockAtMostFor = "PT5M")
    public void dispatchPendingRequests() {
        if (!properties.isEnabled()) {
            return;
        }
        tenantAwareBatchRunner.runAndSum(tenantId -> {
            int count = autoPostingService.processPendingForTenant(tenantId, 100);
            if (count > 0) {
                log.info("[会計自動仕訳] 未処理依頼を処理しました: tenant={} count={}", tenantId, count);
            }
            return count;
        });
    }
}
