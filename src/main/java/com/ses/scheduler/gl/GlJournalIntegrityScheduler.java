package com.ses.scheduler.gl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.gl.GlJournalIntegrityService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 確定仕訳の貸借一致を毎日点検するバッチ（#1567 三重防御の第3層）。
 * 機能スイッチ {@code app.general-ledger.enabled} が OFF の間は何もしない。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class GlJournalIntegrityScheduler {

    private final GeneralLedgerProperties properties;
    private final AccountingTenantInventoryProperties tenantInventory;
    private final GlJournalIntegrityService integrityService;

    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Tokyo")
    @SchedulerLock(name = "glJournalIntegrityCheck", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void runDailyCheck() {
        if (!properties.isEnabled()) {
            return;
        }
        for (String tenantId : tenantInventory.normalizedIds()) {
            try {
                AccountingTenantContextHolder.runWithTenant(tenantId,
                        () -> integrityService.checkTenant(tenantId, true));
            } catch (Exception e) {
                log.error("仕訳整合点検バッチで例外が発生しました: tenant={}", tenantId, e);
            }
        }
    }
}
