package com.ses.service.health;

import com.ses.service.scheduler.TenantAwareBatchRunner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicInteger;

/** 健康管理の期限通知（#1261〜#1263）。通知の中身は「健康管理のお知らせがあります」だけ。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthNotificationScheduler {

    private final HealthServiceImpl healthService;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;

    @Scheduled(cron = "0 20 3 * * ?", zone = "Asia/Tokyo")
    @SchedulerLock(name = "healthNotificationDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT20M")
    public void dispatchToday() {
        // #1469: HTTP sessionが無い定期実行ではtenant contextを明示しないと
        // 通知送信がTENANT_CONTEXT_REQUIREDで全件失敗する。他の日次バッチと同じく
        // inventoryのtenantごとに囲み、1 tenantの失敗で残りを止めない。
        AtomicInteger sent = new AtomicInteger();
        tenantAwareBatchRunner.runContinuingOnFailure(
                tenant -> sent.addAndGet(healthService.dispatchNotifications()));
        log.debug("健康管理の通知判定完了: sent={}", sent.get());
    }
}
