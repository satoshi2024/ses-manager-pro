package com.ses.scheduler.gl;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.gl.eltax.GlEltaxAssetNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/**
 * 償却資産申告の12月通知（AC-16 #1580）。毎年12月の毎日09:00 JSTに動く。
 * 通知は dedupe キーで受信者ごとに年1回に抑えるため、12月1日の停止・
 * スイッチOFF・送信失敗があっても、12月中なら翌日以降に取り戻せる。
 * 機能スイッチOFFの間は何もしない。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class GlEltaxAssetNotificationScheduler {

    private final GeneralLedgerProperties properties;
    private final AccountingTenantInventoryProperties tenantInventory;
    private final GlEltaxAssetNotificationService notificationService;
    private final Clock clock;

    @Scheduled(cron = "0 0 9 * 12 *", zone = "Asia/Tokyo")
    @SchedulerLock(name = "glEltaxAssetNotification", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void runDecemberNotification() {
        if (!properties.isEnabled()) {
            return;
        }
        int year = LocalDate.now(clock).getYear();
        for (String tenantId : tenantInventory.normalizedIds()) {
            try {
                AccountingTenantContextHolder.runWithTenant(tenantId, () -> {
                    int count = notificationService.notifyForTenant(tenantId, year);
                    if (count > 0) {
                        log.info("償却資産申告の12月通知を送りました: tenant={} year={} recipients={}",
                                tenantId, year, count);
                    }
                });
            } catch (Exception e) {
                log.error("償却資産申告の12月通知で例外が発生しました: tenant={} year={}", tenantId, year, e);
            }
        }
    }
}
