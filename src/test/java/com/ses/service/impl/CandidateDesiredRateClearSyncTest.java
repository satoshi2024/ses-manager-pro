package com.ses.service.impl;

import com.ses.entity.Candidate;
import com.ses.entity.Engineer;
import com.ses.mapper.CandidateActivityMapper;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 候補者の希望単価クリアが変換済み要員へ同期することのテスト。 */
class CandidateDesiredRateClearSyncTest {

    private final CandidateMapper candidateMapper = mock(CandidateMapper.class);
    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private CandidateServiceImpl service;
    private Engineer engineer;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new CandidateServiceImpl(mock(CandidateActivityMapper.class), engineerMapper);
        ReflectionTestUtils.setField(service, "baseMapper", candidateMapper);
        Candidate existing = new Candidate();
        existing.setId(10L);
        existing.setVersion(2);
        existing.setConvertedEngineerId(20L);
        existing.setDesiredRate(new BigDecimal("700000"));
        when(candidateMapper.selectByIdForUpdateForTenant(10L, "default")).thenReturn(existing);
        when(candidateMapper.updateByIdForTenant(any(Candidate.class), eq("default"), eq(2), any()))
                .thenReturn(1);
        when(candidateMapper.updateByIdForTenant(any(Candidate.class), eq("default"), eq(2)))
                .thenReturn(1);
        engineer = new Engineer();
        engineer.setId(20L);
        engineer.setVersion(5);
        engineer.setExpectedUnitPrice(new BigDecimal("700000"));
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(engineer);
        when(engineerMapper.updateByIdForTenant(any(Engineer.class), eq("default"), eq(5))).thenReturn(1);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 希望単価を明示的に空にすると変換済み要員の希望単価もNULLになる() {
        Candidate update = new Candidate();
        update.setDesiredRate(null);

        assertThat(service.updateForCurrentTenant(10L, update, 2, Set.of("desiredRate"))).isTrue();

        ArgumentCaptor<Engineer> captor = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerMapper).updateByIdForTenant(captor.capture(), eq("default"), eq(5));
        assertThat(captor.getValue().getExpectedUnitPrice()).isNull();
    }

    @Test
    void 希望単価が未送信なら要員側を触らない() {
        Candidate update = new Candidate();
        update.setDesiredRate(null);

        assertThat(service.updateForCurrentTenant(10L, update, 2, Set.of())).isTrue();

        verify(engineerMapper, never()).updateByIdForTenant(any(), any(), any());
        assertThat(engineer.getExpectedUnitPrice()).isEqualByComparingTo("700000");
    }
}
