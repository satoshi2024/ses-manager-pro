package com.ses.config.feature;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.mapper.EngineerCertificationMapper;
import com.ses.mapper.ReportScheduleMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.certification.CertificationExpiryNotificationScheduler;
import com.ses.service.certification.CertificationExpiryNotificationService;
import com.ses.service.certification.CertificationExpiryService;
import com.ses.service.certification.CertificationNotificationPopulationResolver;
import com.ses.service.lifecycle.LifecycleSlaService;
import com.ses.service.report.ReportDeliveryService;
import com.ses.service.report.ReportRecipientPreviewService;
import com.ses.service.report.ReportSnapshotService;
import com.ses.service.scheduler.LifecycleSlaScheduler;
import com.ses.service.scheduler.ManagementReportScheduler;
import com.ses.service.scheduler.ReportScheduleClaimService;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;

import static com.ses.config.feature.FeatureSwitchTestSupport.disabledOnly;
import static com.ses.config.feature.FeatureSwitchTestSupport.enabledOnly;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 機能スイッチOFF時に各NF schedulerの {@code @Scheduled} 入口が何もしないこと、
 * ONにした機能のschedulerだけが従来どおり動くことを検証する（DB・ShedLock不要）。
 * 手動/テスト用entry（processSlaCheck等）は対象外で、既存テストの呼出し経路を変えない。
 */
class FeatureSwitchSchedulerGateTest {

    @Test
    void NF01_OFFなら外部失効outboxもtenant巡回を始めずONなら実行する() {
        var dispatcher = mock(com.ses.service.ExternalAccountRevocationDispatcher.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);
        var scheduler = new com.ses.service.lifecycle.ExternalAccountRevocationScheduler(
                dispatcher, runner, disabledOnly(Feature.NF01));
        scheduler.dispatchRevocations();
        verifyNoInteractions(dispatcher, runner);
        inject(scheduler, enabledOnly(Feature.NF01));
        scheduler.dispatchRevocations();
        verify(runner).run(any());
    }

    @Test
    void NF01_OFFならライフサイクルSLA監視は何もせずONなら実行する() {
        LifecycleSlaService slaService = mock(LifecycleSlaService.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);
        LifecycleSlaScheduler scheduler = new LifecycleSlaScheduler(slaService, runner);

        inject(scheduler, disabledOnly(Feature.NF01));
        scheduler.runSlaCheck();
        verifyNoInteractions(slaService, runner);

        inject(scheduler, enabledOnly(Feature.NF01));
        scheduler.runSlaCheck();
        verify(runner).runAndSum(any());
    }

    @Test
    void NF03_OFFなら資格期限通知は何もせずONなら実行する() {
        EngineerCertificationMapper certificationMapper = mock(EngineerCertificationMapper.class);
        NotificationService notificationService = mock(NotificationService.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);
        CertificationExpiryNotificationScheduler scheduler = new CertificationExpiryNotificationScheduler(
                certificationMapper, mock(CertificationExpiryService.class),
                mock(CertificationNotificationPopulationResolver.class),
                mock(CertificationExpiryNotificationService.class), notificationService, Clock.systemUTC(),
                new AccountingTenantInventoryProperties(), mock(AccountingTimezoneResolver.class));
        ReflectionTestUtils.setField(scheduler, "tenantAwareBatchRunner", runner);

        inject(scheduler, disabledOnly(Feature.NF03));
        scheduler.dispatchToday();
        verifyNoInteractions(certificationMapper, notificationService, runner);

        inject(scheduler, enabledOnly(Feature.NF03));
        scheduler.dispatchToday();
        verify(runner).runAndSum(any());
    }

    @Test
    void NF10_OFFなら定期管理レポートのdispatchはclaimも開始せずONなら実行する() {
        ReportScheduleMapper scheduleMapper = mock(ReportScheduleMapper.class);
        ReportScheduleClaimService claimService = mock(ReportScheduleClaimService.class);
        ReportSnapshotService snapshotService = mock(ReportSnapshotService.class);
        ReportDeliveryService deliveryService = mock(ReportDeliveryService.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);
        ManagementReportScheduler scheduler = new ManagementReportScheduler(scheduleMapper, claimService,
                Clock.systemUTC(), snapshotService, deliveryService, mock(MonthlyClosingService.class),
                mock(AccountingTimezoneResolver.class), runner, mock(ReportRecipientPreviewService.class),
                new ObjectMapper());

        inject(scheduler, disabledOnly(Feature.NF10));
        scheduler.dispatchDue();
        verifyNoInteractions(scheduleMapper, claimService, snapshotService, deliveryService, runner);

        inject(scheduler, enabledOnly(Feature.NF10));
        scheduler.dispatchDue();
        verify(runner).run(any());
    }

    @Test
    void FeatureSwitches未注入のscheduler単体は従来どおり実行する() {
        LifecycleSlaService slaService = mock(LifecycleSlaService.class);
        TenantAwareBatchRunner runner = mock(TenantAwareBatchRunner.class);

        // Spring管理外でnewした既存単体テストの経路（featureSwitches=null）を変えない。
        new LifecycleSlaScheduler(slaService, runner).runSlaCheck();
        verify(runner).runAndSum(any());
        assertThat(FeatureSwitches.allows(null, Feature.NF01)).isTrue();
        assertThat(FeatureSwitches.allows(FeatureSwitchTestSupport.allOff(), Feature.NF01)).isFalse();
    }

    @Test
    void NF10_ONでscheduler_OFFなら起動時にWARNを1行出しそれ以外では出さない() {
        Logger logger = (Logger) LoggerFactory.getLogger(Nf10SchedulerDisabledWarning.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            // NF10 ON + scheduler OFF: WARN 1 行（固定コード付き）。起動は止めない
            new Nf10SchedulerDisabledWarning(enabledOnly(Feature.NF10),
                    new MockEnvironment().withProperty("app.scheduling.enabled", "false"))
                    .warnIfSchedulerDisabled();
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
            assertThat(appender.list.get(0).getFormattedMessage())
                    .contains(Nf10SchedulerDisabledWarning.LOG_CODE)
                    .contains("APP_SCHEDULING_ENABLED=true")
                    .doesNotContain("\n");
            appender.list.clear();

            // NF10 ON + scheduler ON / 未設定（SchedulingConfig は未設定を有効とみなす）: 出さない
            new Nf10SchedulerDisabledWarning(enabledOnly(Feature.NF10),
                    new MockEnvironment().withProperty("app.scheduling.enabled", "true"))
                    .warnIfSchedulerDisabled();
            new Nf10SchedulerDisabledWarning(enabledOnly(Feature.NF10), new MockEnvironment())
                    .warnIfSchedulerDisabled();
            // NF10 OFF + scheduler OFF: 出さない
            new Nf10SchedulerDisabledWarning(disabledOnly(Feature.NF10),
                    new MockEnvironment().withProperty("app.scheduling.enabled", "false"))
                    .warnIfSchedulerDisabled();
            assertThat(appender.list).isEmpty();
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static void inject(Object scheduler, FeatureSwitches switches) {
        ReflectionTestUtils.setField(scheduler, "featureSwitches", switches);
    }
}
