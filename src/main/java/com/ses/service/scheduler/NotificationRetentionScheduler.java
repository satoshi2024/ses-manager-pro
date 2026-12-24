package com.ses.service.scheduler;

import com.ses.mapper.NotificationMapper;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 古い既読お知らせの定期削除（#1248）。
 *
 * <p>お知らせは夜間の期限通知などで増え続け、消す仕組みが無かった。保持期間
 * （{@code app.notification.retention-days}、既定180日）を過ぎた「既読」の行だけを
 * 毎日消す。未読・口座の安全（ACCOUNT_SECURITY）を消さない判定は
 * {@link NotificationMapper#purgeReadOlderThan} 側の fail-safe 条件が担う。
 * 設定ミスで直近分まで消えないよう、保持期間は最短30日に丸める。</p>
 */
@Slf4j
@Component
public class NotificationRetentionScheduler {

    static final int MIN_RETENTION_DAYS = 30;
    static final int BATCH = 1000;
    /** 1回の起動で消す上限（BATCH 件ずつ。残りは次の日）。 */
    static final int MAX_BATCHES = 200;

    private final NotificationMapper notificationMapper;
    private final Clock clock;
    private final int retentionDays;

    public NotificationRetentionScheduler(
            NotificationMapper notificationMapper,
            Clock clock,
            @Value("${app.notification.retention-days:180}") int retentionDays) {
        this.notificationMapper = notificationMapper;
        this.clock = clock;
        this.retentionDays = Math.max(MIN_RETENTION_DAYS, retentionDays);
    }

    @Scheduled(cron = "${app.notification.cleanup-cron:0 40 3 * * *}", zone = "Asia/Tokyo")
    @SchedulerLock(name = "notificationRetentionCleanup", lockAtLeastFor = "PT1M", lockAtMostFor = "PT15M")
    public void cleanupExpired() {
        LocalDateTime cutoff = LocalDateTime.now(clock).minusDays(retentionDays);
        int total = 0;
        try {
            int rounds = 0;
            int deleted;
            do {
                deleted = notificationMapper.purgeReadOlderThan(cutoff, BATCH);
                total += deleted;
            } while (deleted == BATCH && ++rounds < MAX_BATCHES);
        } catch (RuntimeException e) {
            log.warn("[お知らせ] 古い既読お知らせを掃除できません: exceptionClass={} deleted={}",
                    e.getClass().getSimpleName(), total);
            return;
        }
        if (total > 0) {
            log.info("[お知らせ] 保持期間（{}日）を過ぎた既読お知らせを {} 件消しました", retentionDays, total);
        }
    }
}
