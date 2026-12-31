package com.ses.service.attendance;

import com.ses.common.audit.ExecutionActorContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 外部勤怠同期の裏ジョブワーカー（#1715）。
 *
 * <p>画面は受付だけをしてすぐ返り、このWorkerが人ごとの行を順に処理する。
 * 画面を閉じても最後まで進み、アプリを再起動しても未完了の人だけを続きから進める
 * （送信済みの人には送らない）。制限（429・制限の可能性がある403）で待っている
 * 実行は、再開予定時刻が来てから続きを進める。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AttendanceSyncWorker {

    private final AttendanceSyncService attendanceSyncService;

    @Scheduled(fixedDelay = 5000)
    @SchedulerLock(name = "attendanceSyncProcessDueRuns", lockAtLeastFor = "PT1S", lockAtMostFor = "PT10M")
    public void processDueRuns() {
        ExecutionActorContext.runAsSystem("attendance-sync-worker", "SCHEDULER_POLL", () -> {
            try {
                int processed = attendanceSyncService.processDueRuns(5);
                if (processed > 0) {
                    log.info("外部勤怠同期の裏ジョブを処理しました: 件数={}", processed);
                }
            } catch (Exception e) {
                log.error("外部勤怠同期の裏ジョブ処理に失敗: exceptionClass={}",
                        e.getClass().getSimpleName());
            }
        });
    }
}
