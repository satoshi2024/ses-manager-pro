package com.ses.service.impl;

import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProposalMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;



@ExtendWith(MockitoExtension.class)
class EngineerStatusServiceImplTest {

    @Mock
    private EngineerMapper engineerMapper;

    @Mock
    private ProposalMapper proposalMapper;

    @Mock
    private ContractMapper contractMapper;

    private EngineerStatusServiceImpl engineerStatusService;

    private Engineer engineer;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        engineerStatusService = new EngineerStatusServiceImpl(engineerMapper, proposalMapper, contractMapper);
        engineer = new Engineer();
        engineer.setId(1L);
        engineer.setStatus("Bench");
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void testOnProposalCreated() {
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        
        engineerStatusService.onProposalCreated(1L);

        assertEquals("提案中", engineer.getStatus());
        verify(engineerMapper).updateById(engineer);
    }

    @Test
    void testOnProposalCreated_NotBench() {
        engineer.setStatus("稼動中");
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        
        engineerStatusService.onProposalCreated(1L);

        assertEquals("稼動中", engineer.getStatus());
        verify(engineerMapper, never()).updateById(any(Engineer.class));
    }

    @Test
    void testOnContractActive() {
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        
        engineerStatusService.onContractActive(1L);

        assertEquals("稼動中", engineer.getStatus());
        verify(engineerMapper).updateById(engineer);
    }

    @Test
    void testReleaseIfIdle_HasProposals() {
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(1L);

        engineerStatusService.releaseIfIdle(1L);

        verify(engineerMapper, never()).updateById(any(Engineer.class));
    }

    @Test
    void releaseIfIdle_稼動契約が無く提案だけ残れば提案中にする() {
        // #1219: 契約満了後に進行中提案がある要員が「稼動中」のまま残っていた。
        engineer.setStatus("稼動中");
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(1L);
        when(contractMapper.countActiveByEngineerForTenant(eq(1L), any())).thenReturn(0L);
        when(contractMapper.countCancelledInPeriodByEngineerForTenant(eq(1L), any(), any()))
                .thenReturn(0L);

        engineerStatusService.releaseIfIdle(1L);

        assertEquals("提案中", engineer.getStatus());
        verify(engineerMapper).updateById(engineer);
    }

    @Test
    void testReleaseIfIdle_HasContracts() {
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(0L);
        when(contractMapper.countActiveByEngineerForTenant(eq(1L), any())).thenReturn(1L);

        engineerStatusService.releaseIfIdle(1L);

        verify(engineerMapper, never()).updateById(any(Engineer.class));
    }

    @Test
    void releaseIfIdle_解約日が先の解約契約があればBenchにしない() {
        // #630: 解約日2027-01-31の解約を2026-12-14に承認した時点でBenchになっていた。
        engineer.setStatus("稼動中");
        EngineerStatusServiceImpl service = new EngineerStatusServiceImpl(engineerMapper, proposalMapper,
                contractMapper, java.time.Clock.fixed(
                        java.time.LocalDate.of(2026, 12, 14).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant(),
                        java.time.ZoneId.of("Asia/Tokyo")));
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(0L);
        when(contractMapper.countActiveByEngineerForTenant(eq(1L), any())).thenReturn(0L);
        when(contractMapper.countCancelledInPeriodByEngineerForTenant(
                1L, "default", java.time.LocalDate.of(2026, 12, 14))).thenReturn(1L);

        service.releaseIfIdle(1L);

        assertEquals("稼動中", engineer.getStatus());
        verify(engineerMapper, never()).updateById(any(Engineer.class));
    }

    @Test
    void releaseIfIdle_解約日を過ぎればBenchに戻す() {
        engineer.setStatus("稼動中");
        EngineerStatusServiceImpl service = new EngineerStatusServiceImpl(engineerMapper, proposalMapper,
                contractMapper, java.time.Clock.fixed(
                        java.time.LocalDate.of(2027, 2, 1).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant(),
                        java.time.ZoneId.of("Asia/Tokyo")));
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(0L);
        when(contractMapper.countActiveByEngineerForTenant(eq(1L), any())).thenReturn(0L);
        when(contractMapper.countCancelledInPeriodByEngineerForTenant(
                1L, "default", java.time.LocalDate.of(2027, 2, 1))).thenReturn(0L);

        service.releaseIfIdle(1L);

        assertEquals("Bench", engineer.getStatus());
        verify(engineerMapper).updateById(engineer);
    }

    @Test
    void testReleaseIfIdle_Idle() {
        engineer.setStatus("提案中");
        when(engineerMapper.selectByIdForUpdateForTenant(eq(1L), any())).thenReturn(engineer);
        when(proposalMapper.selectCount(any())).thenReturn(0L);
        when(contractMapper.countActiveByEngineerForTenant(eq(1L), any())).thenReturn(0L);

        engineerStatusService.releaseIfIdle(1L);

        assertEquals("Bench", engineer.getStatus());
        verify(engineerMapper).updateById(engineer);
    }
}
