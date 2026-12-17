package com.ses.service;

import com.ses.entity.Engineer;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerFollowupMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.impl.RetentionRiskServiceImpl;
import com.ses.service.impl.UtilizationCalcServiceImpl;
import com.ses.service.security.ResignedEngineerVisibility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #697: 退社済み（resigned_at 非NULL）の表示可否・KPI母数・離職リスクからの除外。 */
class ResignedEngineerExclusionTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "user", "password", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    @Test
    void 退社済みを表示できるのは管理者と人事だけ() {
        authenticate("管理者");
        assertTrue(ResignedEngineerVisibility.includeResigned(true));
        assertFalse(ResignedEngineerVisibility.includeResigned(false));
        assertFalse(ResignedEngineerVisibility.includeResigned(null));

        authenticate("HR");
        assertTrue(ResignedEngineerVisibility.includeResigned(true));

        authenticate("営業");
        assertFalse(ResignedEngineerVisibility.includeResigned(true));

        SecurityContextHolder.clearContext();
        assertFalse(ResignedEngineerVisibility.includeResigned(true));
    }

    @Test
    void 稼働率の母数は退社した月以降だけ退社済みを外す() {
        UtilizationCalcServiceImpl calc = new UtilizationCalcServiceImpl();
        Engineer active = engineer(1L, null);
        Engineer resigned = engineer(2L, LocalDate.of(2026, 12, 10));

        // 退社前の月は従来どおり数える。
        assertEquals(2, calc.calc(YearMonth.of(2026, 11), List.of(active, resigned), Map.of(), false).getTotalCount());
        // 退社した月とそれ以降は外す。
        assertEquals(1, calc.calc(YearMonth.of(2026, 12), List.of(active, resigned), Map.of(), false).getTotalCount());
        assertEquals(1, calc.calc(YearMonth.of(2027, 1), List.of(active, resigned), Map.of(), false).getTotalCount());
    }

    @Test
    void 退社済みの離職リスクは対象外で0になる() {
        AccountingTenantContextHolder.setTenantId("default");
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        ContractMapper contractMapper = mock(ContractMapper.class);
        EngineerFollowupMapper followupMapper = mock(EngineerFollowupMapper.class);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
        when(contractMapper.selectListForTenant(any(), anyString())).thenReturn(List.of());
        when(followupMapper.selectList(any())).thenReturn(List.of());

        Engineer resigned = engineer(2L, LocalDate.now().minusDays(1));
        resigned.setStatus("Bench");
        when(engineerMapper.selectById(2L)).thenReturn(resigned);

        RetentionRiskServiceImpl service =
                new RetentionRiskServiceImpl(engineerMapper, contractMapper, followupMapper, config);
        assertEquals(0, service.score(2L).getScore());
        assertFalse(service.score(2L).isHighRisk());
    }

    private Engineer engineer(Long id, LocalDate resignedAt) {
        Engineer engineer = new Engineer();
        engineer.setId(id);
        engineer.setFullName("要員" + id);
        engineer.setStatus("稼動中");
        engineer.setResignedAt(resignedAt);
        return engineer;
    }
}
