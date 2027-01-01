package com.ses.service.impl;

import com.ses.entity.Contract;
import com.ses.entity.EngineerSales;
import com.ses.entity.Proposal;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SalesActivityMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DataScopeServiceImplTest {

    @Mock private SystemConfigService systemConfigService;
    @Mock private EngineerSalesMapper engineerSalesMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private ProposalMapper proposalMapper;
    @Mock private ProjectMapper projectMapper;

    @Mock private SalesActivityMapper salesActivityMapper;
    @Mock private ObjectProvider<com.ses.service.security.OrganizationScopeService> organizationScopeServiceProvider;
    @Mock private ObjectProvider<com.ses.service.EngineerAccountLinkService> engineerAccountLinkServiceProvider;

    @InjectMocks
    private DataScopeServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void isScoped_configFalseは常に非スコープ() {
        when(systemConfigService.getString(anyString(), any())).thenReturn("false");
        assertFalse(service.isScoped(), "config=false ならロールに関係なく非スコープ");
    }

    @Test
    void computeEngineerIds_現任担当のみ() {
        EngineerSales es = new EngineerSales();
        es.setEngineerId(5L);
        when(engineerSalesMapper.selectList(any())).thenReturn(List.of(es));
        Set<Long> ids = service.computeEngineerIds(9L);
        assertEquals(Set.of(5L), ids);
    }

    @Test
    void computeEngineerIds_userNullは空() {
        assertTrue(service.computeEngineerIds(null).isEmpty());
    }

    @Test
    void computeContractIds_自分と未帰属を含む() {
        Contract c1 = new Contract(); c1.setId(1L);
        Contract c2 = new Contract(); c2.setId(2L);
        // Wrapper 条件（sales_user_id=me OR NULL）はマッパーが解決する前提。ここでは返却分を検証。
        when(contractMapper.selectList(any())).thenReturn(List.of(c1, c2));
        when(contractMapper.selectListForTenant(any(), any())).thenReturn(List.of(c1, c2));
        Set<Long> ids = service.computeContractIds(9L);
        assertEquals(Set.of(1L, 2L), ids);
    }

    @Test
    void computeProposalIds_自分と担当要員の提案() {
        EngineerSales es = new EngineerSales();
        es.setEngineerId(5L);
        when(engineerSalesMapper.selectList(any())).thenReturn(List.of(es));
        Proposal p = new Proposal();
        p.setId(11L);
        when(proposalMapper.selectList(any())).thenReturn(List.of(p));
        Set<Long> ids = service.computeProposalIds(9L);
        assertEquals(Set.of(11L), ids);
    }

    /** #1770: 集計の数字の範囲は営業だけに、設定が false でない限り効く（行が無い環境も絞る）。 */
    @Test
    void 集計の範囲は営業だけで設定がfalseの時だけ戻る() {
        when(systemConfigService.getString(anyString(), any())).thenAnswer(call -> call.getArgument(1));
        try {
            signIn("営業");
            assertTrue(service.isSalesFigureScoped(), "既定は本人の担当分だけ");
            assertFalse(service.isScoped(), "一覧の範囲は変えない");
            when(systemConfigService.getString("scope.sales-own-figures-only", "true")).thenReturn("false");
            assertFalse(service.isSalesFigureScoped());
            when(systemConfigService.getString("scope.sales-own-figures-only", "true")).thenReturn("true");
            for (String role : List.of("HR", "マネージャー", "管理者", "要員")) {
                signIn(role);
                assertFalse(service.isSalesFigureScoped(), role);
            }
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    private static void signIn(String role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("u", null,
                        List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role))));
    }

    /** #1770: 集計は一覧の範囲と本人の担当分の重なりになる（範囲を広げない）。 */
    @Test
    void 集計の範囲は一覧の範囲を広げない() {
        com.ses.service.security.DataScopeService scope = org.mockito.Mockito.mock(
                com.ses.service.security.DataScopeService.class);
        java.time.LocalDate today = java.time.LocalDate.now();
        assertNull(com.ses.service.security.EffectiveScopeIds.figureContractIds(scope, null, today), "制限なし");
        when(scope.isSalesFigureScoped()).thenReturn(true);
        when(scope.ownFigureContractIds()).thenReturn(Set.of(1L, 2L));
        assertEquals(Set.of(1L, 2L), com.ses.service.security.EffectiveScopeIds.figureContractIds(scope, null, today));
        when(scope.isScoped()).thenReturn(true);
        when(scope.allowedContractIds(today)).thenReturn(Set.of(2L, 3L));
        assertEquals(Set.of(2L), com.ses.service.security.EffectiveScopeIds.figureContractIds(scope, null, today));
    }
}
