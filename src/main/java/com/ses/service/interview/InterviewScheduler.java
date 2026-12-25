package com.ses.service.interview;

import lombok.RequiredArgsConstructor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;

/** 面談の前日/直前通知とカレンダー同期jobの定期実行（#1255/#1256）。 */
@Service
@RequiredArgsConstructor
public class InterviewScheduler {

    private final InterviewService interviewService;
    private final CalendarConnectionService calendarConnectionService;
    private final Clock clock;

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Tokyo")
    @SchedulerLock(name = "interviewReminders", lockAtLeastFor = "PT10S", lockAtMostFor = "PT5M")
    public void reminders() {
        interviewService.dispatchReminders(LocalDateTime.now(clock));
    }

    @Scheduled(cron = "30 * * * * *", zone = "Asia/Tokyo")
    @SchedulerLock(name = "calendarSyncJobs", lockAtLeastFor = "PT10S", lockAtMostFor = "PT10M")
    public void syncJobs() {
        calendarConnectionService.processSyncJobs(LocalDateTime.now(clock));
    }
}
