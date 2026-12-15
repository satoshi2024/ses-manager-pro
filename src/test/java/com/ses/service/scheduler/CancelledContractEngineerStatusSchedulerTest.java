package com.ses.service.scheduler;

import com.ses.mapper.ContractMapper;
import com.ses.service.EngineerStatusService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** #630: 解約日を過ぎた要員だけを日次で Bench 判定へ回す回帰。 */
class CancelledContractEngineerStatusSchedulerTest {

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 解約日を過ぎた要員ごとにBench判定を再実行する() {
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        EngineerStatusService engineerStatusService = mock(EngineerStatusService.class);
        LocalDate today = LocalDate.of(2027, 2, 1);
        when(contractMapper.selectEngineerIdsWithExpiredCancelledContractForTenant("default", today))
                .thenReturn(List.of(11L, 12L));
        CancelledContractEngineerStatusScheduler scheduler = new CancelledContractEngineerStatusScheduler(
                contractMapper, engineerStatusService,
                Clock.fixed(today.atStartOfDay(TOKYO).toInstant(), TOKYO),
                mock(TenantAwareBatchRunner.class));

        assertEquals(2, scheduler.releaseForTenant("default"));

        verify(engineerStatusService).releaseIfIdle(11L);
        verify(engineerStatusService).releaseIfIdle(12L);
    }

    @Test
    void 候補が無ければ要員ステータスに触らない() {
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        EngineerStatusService engineerStatusService = mock(EngineerStatusService.class);
        LocalDate today = LocalDate.of(2026, 12, 14);
        when(contractMapper.selectEngineerIdsWithExpiredCancelledContractForTenant("default", today))
                .thenReturn(List.of());
        CancelledContractEngineerStatusScheduler scheduler = new CancelledContractEngineerStatusScheduler(
                contractMapper, engineerStatusService,
                Clock.fixed(today.atStartOfDay(TOKYO).toInstant(), TOKYO),
                mock(TenantAwareBatchRunner.class));

        assertEquals(0, scheduler.releaseForTenant("default"));

        verifyNoInteractions(engineerStatusService);
    }

    @Test
    void 一件の失敗で後続の要員を止めない() {
        // #630: 例外で全体を止めると、壊れた1件の後ろの要員が毎日 Bench へ戻らない。
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        EngineerStatusService engineerStatusService = mock(EngineerStatusService.class);
        LocalDate today = LocalDate.of(2027, 2, 1);
        when(contractMapper.selectEngineerIdsWithExpiredCancelledContractForTenant("default", today))
                .thenReturn(List.of(11L, 12L, 13L));
        doThrow(new IllegalStateException("壊れた要員データ"))
                .when(engineerStatusService).releaseIfIdle(11L);
        CancelledContractEngineerStatusScheduler scheduler = new CancelledContractEngineerStatusScheduler(
                contractMapper, engineerStatusService,
                Clock.fixed(today.atStartOfDay(TOKYO).toInstant(), TOKYO),
                mock(TenantAwareBatchRunner.class));

        assertEquals(2, scheduler.releaseForTenant("default"), "成功した件数だけを返すこと");

        verify(engineerStatusService).releaseIfIdle(12L);
        verify(engineerStatusService).releaseIfIdle(13L);
    }
}
