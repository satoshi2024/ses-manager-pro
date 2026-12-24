package com.ses.service.scheduler;

import com.ses.service.labor.LaborDeadlineService;
import com.ses.service.labor.LaborNoticeService;
import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 労働条件通知書の渡し漏れ（#1258）と雇用契約の期限（#1259）を毎日知らせる。
 * 本人へは自動で送らず、HR（45日前で判断が無ければ管理者も）へだけ出す。
 */
@Component
@RequiredArgsConstructor
public class LaborConditionScheduler {

    private final LaborNoticeService laborNoticeService;
    private final LaborDeadlineService laborDeadlineService;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;

    @Scheduled(cron = "0 15 8 * * *")
    @SchedulerLock(name = "laborConditionRemindersDaily", lockAtLeastFor = "PT1M",
            lockAtMostFor = "PT30M")
    public void runDaily() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Tokyo"));
        tenantAwareBatchRunner.runContinuingOnFailure(tenant -> {
            laborNoticeService.runUndeliveredReminders(today);
            laborDeadlineService.runDeadlineReminders(today);
        });
    }
}
