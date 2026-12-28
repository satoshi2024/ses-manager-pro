package com.ses.scheduler.gl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.gl.GlEntryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.YearMonth;

/**
 * 毎月の定期仕訳ひな形から下書きを自動生成するバッチ（#1567）。
 * 機能スイッチ {@code app.general-ledger.enabled} が OFF の間は何もしない。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class GlRecurringDraftScheduler {

    private final GeneralLedgerProperties properties;
    private final AccountingTenantInventoryProperties tenantInventory;
    private final GlEntryService entryService;
    private final Clock clock;

    @Scheduled(cron = "0 10 1 1 * *", zone = "Asia/Tokyo")
    @SchedulerLock(name = "glRecurringDraftGeneration", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void runMonthlyGeneration() {
        if (!properties.isEnabled()) {
            return;
        }
        String workMonth = YearMonth.now(clock).toString();
        for (String tenantId : tenantInventory.normalizedIds()) {
            try {
                AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
                    int count = entryService.generateMonthlyRecurringDraftsForTenant(tenantId, workMonth);
                    if (count > 0) {
                        log.info("毎月の定期仕訳下書きを作成しました: tenant={} month={} count={}",
                                tenantId, workMonth, count);
                    }
                });
            } catch (Exception e) {
                log.error("毎月の定期仕訳下書き作成バッチで例外が発生しました: tenant={} month={}",
                        tenantId, workMonth, e);
            }
        }
    }
}
