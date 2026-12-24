package com.ses.service.health;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 健康管理の期限通知（#1261〜#1263）。通知の中身は「健康管理のお知らせがあります」だけ。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HealthNotificationScheduler {

    private final HealthServiceImpl healthService;

    @Scheduled(cron = "0 20 3 * * ?", zone = "Asia/Tokyo")
    @SchedulerLock(name = "healthNotificationDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT20M")
    public void dispatchToday() {
        int sent = healthService.dispatchNotifications();
        log.debug("健康管理の通知判定完了: sent={}", sent);
    }
}
