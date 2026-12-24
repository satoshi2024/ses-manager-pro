package com.ses.service.scheduler;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractExpiryService;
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

/** #1219: 終了日を過ぎた契約を日次で自動終了へ回す回帰。 */
class ContractExpirySchedulerTest {

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final LocalDate TODAY = LocalDate.of(2027, 6, 23);

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private Contract candidate(Long id) {
        Contract c = new Contract();
        c.setId(id);
        c.setStatus("稼動中");
        c.setEndDate(LocalDate.of(2027, 3, 31));
        return c;
    }

    private ContractExpiryScheduler scheduler(ContractMapper contractMapper,
                                              ContractExpiryService expiryService) {
        return new ContractExpiryScheduler(contractMapper, expiryService,
                Clock.fixed(TODAY.atStartOfDay(TOKYO).toInstant(), TOKYO),
                mock(TenantAwareBatchRunner.class));
    }

    @Test
    void 終了日を過ぎた契約ごとに自動終了を実行する() {
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        ContractExpiryService expiryService = mock(ContractExpiryService.class);
        when(contractMapper.selectExpiredActiveForTenant("default", TODAY))
                .thenReturn(List.of(candidate(11L), candidate(12L)));
        when(expiryService.expireIfEnded(11L, TODAY)).thenReturn(true);
        when(expiryService.expireIfEnded(12L, TODAY)).thenReturn(true);

        assertEquals(2, scheduler(contractMapper, expiryService).expireForTenant("default"));

        verify(expiryService).expireIfEnded(11L, TODAY);
        verify(expiryService).expireIfEnded(12L, TODAY);
    }

    @Test
    void 候補が無ければ何もしない() {
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        ContractExpiryService expiryService = mock(ContractExpiryService.class);
        when(contractMapper.selectExpiredActiveForTenant("default", TODAY)).thenReturn(List.of());

        assertEquals(0, scheduler(contractMapper, expiryService).expireForTenant("default"));

        verifyNoInteractions(expiryService);
    }

    @Test
    void 一件の失敗で後続の契約を止めない() {
        AccountingTenantContextHolder.setTenantId("default");
        ContractMapper contractMapper = mock(ContractMapper.class);
        ContractExpiryService expiryService = mock(ContractExpiryService.class);
        when(contractMapper.selectExpiredActiveForTenant("default", TODAY))
                .thenReturn(List.of(candidate(11L), candidate(12L), candidate(13L)));
        doThrow(new IllegalStateException("壊れた契約データ"))
                .when(expiryService).expireIfEnded(11L, TODAY);
        when(expiryService.expireIfEnded(12L, TODAY)).thenReturn(true);
        // 13は確定待ちドラフト有り等で対象外(false)。件数に数えない。
        when(expiryService.expireIfEnded(13L, TODAY)).thenReturn(false);

        assertEquals(1, scheduler(contractMapper, expiryService).expireForTenant("default"),
                "終了させた件数だけを返すこと");

        verify(expiryService).expireIfEnded(12L, TODAY);
        verify(expiryService).expireIfEnded(13L, TODAY);
    }
}
