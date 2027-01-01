package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.IntegrationJob;
import com.ses.entity.IntegrationJobEvent;
import com.ses.service.accounting.impl.SalesInvoiceIntegrationServiceImpl;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1719 review B組（低7）: 待機超過（RATE_LIMIT_WAIT_EXCEEDED）で終わった入金消込の
 * 反映ジョブを、待機だけなら要対応に誤って印付けず、以前に結果不明の試行があれば
 * 反映された可能性を漏らさないこと。
 */
@ExtendWith(MockitoExtension.class)
class Pr1719ReviewBTest {

    @Mock private IntegrationJobService jobService;

    private SalesInvoiceIntegrationServiceImpl service() {
        return new SalesInvoiceIntegrationServiceImpl(
                null, null, null, null, null, jobService, null,
                null, null, new ObjectMapper(), null, null, null, null, null);
    }

    private IntegrationJob waitExceededJob(int attemptCount) {
        return IntegrationJob.builder()
                .id(1719L).jobType("DEPOSIT_RECONCILE_SYNC").targetType("BANK_DEPOSIT").targetId(50L)
                .status("FAILED").attemptCount(attemptCount)
                .errorCode("RATE_LIMIT_WAIT_EXCEEDED")
                .build();
    }

    private String releaseAndCaptureReason(IntegrationJob job, List<IntegrationJobEvent> events) {
        when(jobService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(job));
        when(jobService.listEvents(job.getId())).thenReturn(events);
        when(jobService.cancelBySystem(eq(job), any(), any())).thenReturn(true);
        String warning = service().releaseDepositReconcile(50L, null);
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(jobService).cancelBySystem(eq(job), reason.capture(), any());
        assertThat(reason.getValue()).isNotBlank();
        return warning + "|" + reason.getValue();
    }

    private static IntegrationJobEvent event(String toStatus) {
        return IntegrationJobEvent.builder().jobId(1719L).toStatus(toStatus).build();
    }

    @Test
    @DisplayName("待機だけの待機超過は要対応に印付けない")
    void waitOnlyWaitExceeded_notMarkedActionRequired() {
        String result = releaseAndCaptureReason(waitExceededJob(0),
                List.of(event("PENDING"), event("RUNNING"), event("FAILED")));
        assertThat(result).isEqualTo("null|DEPOSIT_RECONCILE_STALE");
    }

    @Test
    @DisplayName("結果不明の試行の後の待機超過は反映の可能性を残す")
    void resultUnknownThenWaitExceeded_keepsUncertainty() {
        String result = releaseAndCaptureReason(waitExceededJob(1),
                List.of(event("PENDING"), event("RUNNING"),
                        event(IntegrationJobService.RESULT_UNKNOWN_EVENT), event("FAILED")));
        assertThat(result).isEqualTo(
                SalesInvoiceIntegrationService.RELEASE_WARNING_UNCERTAIN
                        + "|DEPOSIT_RECONCILE_ACTION_REQUIRED");
    }

    @Test
    @DisplayName("確定的な拒否の後の待機超過は要対応に印付けない")
    void definitiveThenWaitExceeded_notMarkedActionRequired() {
        String result = releaseAndCaptureReason(waitExceededJob(1),
                List.of(event("PENDING"), event("RUNNING"), event("FAILED"),
                        event("PENDING"), event("RUNNING"), event("FAILED")));
        assertThat(result).isEqualTo("null|DEPOSIT_RECONCILE_STALE");
    }
}
