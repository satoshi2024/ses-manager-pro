package com.ses.config;

import com.ses.backup.quiesce.BackupQuiesceMetrics;
import com.ses.backup.quiesce.BackupQuiesceTaskDecorator;
import com.ses.backup.quiesce.BackupWriteGate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 非同期処理用スレッドプール設定。
 * Webhook通知転送等の@Asyncメソッドが、通知バッチの本処理をブロックしないよう
 * 専用スレッドプールで実行されるようにする。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    // 専用executor（notificationOutboxExecutor）追加後も、@Asyncの既定と無指定注入は従来どおりこちら。
    @org.springframework.context.annotation.Primary
    @Bean(name = "taskExecutor")
    public ThreadPoolTaskExecutor taskExecutor(
            @Value("${app.async.core-pool-size:4}") int corePoolSize,
            @Value("${app.async.max-pool-size:16}") int maxPoolSize,
            @Value("${app.async.queue-capacity:200}") int queueCapacity,
            ObjectProvider<BackupWriteGate> backupWriteGate,
            ObjectProvider<BackupQuiesceMetrics> backupQuiesceMetrics) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("async-notify-");
        // 取込の解析(@Async)はAI応答待ちで数秒かかる。既定の AbortPolicy のままだと
        // キュー満杯時に RejectedExecutionException となり、ジョブが「取込待ち」のまま
        // 永久に放置される。呼び出し元スレッドで実行して取りこぼさない。
        // backup の書込み静止（RB-QUIESCE BWQ-006）: CallerRunsPolicy と同じに呼出し元で実行し、executor の停止の後に捨てる task は
        // 投入時に数えた permit を返す。
        executor.setRejectedExecutionHandler(BackupQuiesceTaskDecorator.rejectedExecutionHandler());
        // 投入時に async の permit を数え（静止の排水の対象）、閉じた後の投入は待たずに保留する（design.md §6.7）
        executor.setTaskDecorator(new BackupQuiesceTaskDecorator(backupWriteGate::getIfAvailable,
                backupQuiesceMetrics::getIfAvailable));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    /**
     * 通知outboxの即時配達専用executor（#1244）。
     *
     * <p>配達は独立transactionでDB接続を1本持ち、Webhook送信（最大3秒）の間も保持するため、
     * 同時実行を2本に限って業務requestの接続を圧迫しない。queueが満杯の時は呼び出し元
     * （commit直後で元の接続をまだ持つrequest thread）で実行せず捨てる。outbox行は
     * PENDINGで永続化済みのため、定時配達（{@code NotificationOutboxScheduler}、毎分）が
     * 必ず拾い直す。backup書込み静止のpermit数えはtaskExecutorと同じdecoratorで行う。</p>
     */
    @Bean(name = "notificationOutboxExecutor")
    public ThreadPoolTaskExecutor notificationOutboxExecutor(
            ObjectProvider<BackupWriteGate> backupWriteGate,
            ObjectProvider<BackupQuiesceMetrics> backupQuiesceMetrics) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("notification-outbox-");
        executor.setRejectedExecutionHandler(BackupQuiesceTaskDecorator.discardingRejectedExecutionHandler());
        executor.setTaskDecorator(new BackupQuiesceTaskDecorator(backupWriteGate::getIfAvailable,
                backupQuiesceMetrics::getIfAvailable));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
