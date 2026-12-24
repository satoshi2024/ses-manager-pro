package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.ContractService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.NotificationFallbackPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** #1219: 終了日を過ぎた稼動中契約の自動終了（確定待ちドラフト除外・通知）。 */
class ContractExpiryServiceImplTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 6, 23);
    private static final LocalDate END = LocalDate.of(2027, 3, 31);

    private ContractMapper contractMapper;
    private EngineerMapper engineerMapper;
    private ContractService contractService;
    private NotificationFallbackPublisher fallbackPublisher;
    private ContractExpiryServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        contractMapper = mock(ContractMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        contractService = mock(ContractService.class);
        fallbackPublisher = mock(NotificationFallbackPublisher.class);
        service = new ContractExpiryServiceImpl(contractMapper, engineerMapper, contractService,
                fallbackPublisher);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private Contract contract(String status, LocalDate endDate, Long salesUserId) {
        Contract c = new Contract();
        c.setId(100L);
        c.setEngineerId(50L);
        c.setStatus(status);
        c.setEndDate(endDate);
        c.setSalesUserId(salesUserId);
        return c;
    }

    @Test
    void 終了日を過ぎた稼動中契約を終了にして担当営業へ通知する() {
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("稼動中", END, 7L));
        when(contractMapper.countPendingRenewalDraftsForTenant(100L, "default")).thenReturn(0L);
        Engineer engineer = new Engineer();
        engineer.setId(50L);
        engineer.setInitialName("AB");
        when(engineerMapper.selectByIdForTenant(50L, "default")).thenReturn(engineer);

        assertTrue(service.expireIfEnded(100L, TODAY));

        // 実終了日は元の終了日のまま（前倒ししない）。要員のBench判定はchangeStatus側。
        verify(contractService).changeStatus(100L, "終了", END);
        verify(fallbackPublisher).publishToUserOrAdmins(eq(7L), eq("CONTRACT_END"), eq("稼動終了"),
                contains("notification.msg.CONTRACT_ENDED"), eq("/contract/detail/100"),
                eq("CONTRACT_END:100:2027-03-31:ended"), eq("contract"));
    }

    @Test
    void 担当営業が居ない契約も管理者フォールバック経路で通知する() {
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("稼動中", END, null));
        when(contractMapper.countPendingRenewalDraftsForTenant(100L, "default")).thenReturn(0L);

        assertTrue(service.expireIfEnded(100L, TODAY));

        verify(contractService).changeStatus(100L, "終了", END);
        verify(fallbackPublisher).publishToUserOrAdmins(isNull(), eq("CONTRACT_END"), any(), any(),
                any(), any(), eq("contract"));
    }

    @Test
    void 確定待ちの更新ドラフトがある契約は終了させない() {
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("稼動中", END, 7L));
        when(contractMapper.countPendingRenewalDraftsForTenant(100L, "default")).thenReturn(1L);

        assertFalse(service.expireIfEnded(100L, TODAY));

        verifyNoInteractions(contractService, fallbackPublisher);
    }

    @Test
    void 終了日当日と終了日前は終了させない() {
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("稼動中", TODAY, 7L));

        assertFalse(service.expireIfEnded(100L, TODAY));

        verifyNoInteractions(contractService, fallbackPublisher);
        verify(contractMapper, never()).countPendingRenewalDraftsForTenant(any(), any());
    }

    @Test
    void 候補選定後に終了日が延長された契約は終了させない() {
        // 行ロック後の再判定で、延長済みの終了日（未来）を見て止まること。
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("稼動中", TODAY.plusMonths(3), 7L));

        assertFalse(service.expireIfEnded(100L, TODAY));

        verifyNoInteractions(contractService, fallbackPublisher);
    }

    @Test
    void 既に終了や解約の契約には触らない() {
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default"))
                .thenReturn(contract("終了", END, 7L));

        assertFalse(service.expireIfEnded(100L, TODAY));

        verifyNoInteractions(contractService, fallbackPublisher);
    }

    @Test
    void 更新判断が継続でも終了日を過ぎれば終了させる() {
        // CONTINUEはエスカレーションの対応済みフラグであり終了日の延長ではない(#1219の判断)。
        Contract c = contract("稼動中", END, 7L);
        c.setRenewalDecision("CONTINUE");
        when(contractMapper.selectByIdForUpdateForTenant(100L, "default")).thenReturn(c);
        when(contractMapper.countPendingRenewalDraftsForTenant(100L, "default")).thenReturn(0L);

        assertTrue(service.expireIfEnded(100L, TODAY));

        verify(contractService).changeStatus(100L, "終了", END);
    }
}
