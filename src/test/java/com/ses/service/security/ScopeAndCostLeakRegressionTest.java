package com.ses.service.security;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.contract.ContractSaveDto;
import com.ses.dto.dashboard.ContractProfitDto;
import com.ses.entity.BankDeposit;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.Menu;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #625・#626・#636・#637・#638 の回帰テスト。
 * 組織scopeが限定されるマネージャーと、原価を見られないHRの視点で、
 * 範囲外データ・原価が返らないことを各経路の母集団条件で確かめる。
 */
class ScopeAndCostLeakRegressionTest {

    /** LambdaQueryWrapper の列指定は MyBatis-Plus の表情報を要する（他の test が先に動いたかどうかに依存させない）。 */
    @org.junit.jupiter.api.BeforeAll
    static void initTableInfo() {
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(Engineer.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), Engineer.class);
        }
    }

    @BeforeEach
    void bindTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    /** 組織scope中のマネージャー（DataScopeも発動し、同じ母集団を返す本番の組み合わせ）。 */
    private record Scope(DataScopeService data, OrganizationScopeService org) {
    }

    private Scope scopedManager(Set<Long> contracts, Set<Long> engineers, Set<Long> invoices) {
        DataScopeService data = mock(DataScopeService.class);
        OrganizationScopeService org = mock(OrganizationScopeService.class);
        lenient().when(data.isScoped()).thenReturn(true);
        lenient().when(org.hasFullAccess()).thenReturn(false);
        lenient().when(data.allowedContractIds(any(LocalDate.class))).thenReturn(contracts);
        lenient().when(data.allowedEngineerIds(any(LocalDate.class))).thenReturn(engineers);
        lenient().when(data.allowedProposalIds(any(LocalDate.class))).thenReturn(Set.of());
        lenient().when(data.allowedCustomerIds(any(LocalDate.class))).thenReturn(Set.of());
        lenient().when(org.allowedContractIds(any(LocalDate.class))).thenReturn(contracts);
        lenient().when(org.allowedEngineerIds(any(LocalDate.class))).thenReturn(engineers);
        lenient().when(org.allowedProposalIds(any(LocalDate.class))).thenReturn(Set.of());
        lenient().when(org.allowedCustomerIds(any(LocalDate.class))).thenReturn(Set.of());
        lenient().when(org.allowedInvoiceIds(any(LocalDate.class))).thenReturn(invoices);
        lenient().when(org.allowedOrganizationIds(any(LocalDate.class))).thenReturn(Set.of(7L));
        lenient().when(org.allowedDirectUserIds(any(LocalDate.class))).thenReturn(Set.of());
        lenient().when(org.intersectWithDataScope(any(), any())).thenAnswer(invocation -> {
            Collection<Long> organizationIds = invocation.getArgument(0);
            Collection<Long> dataIds = invocation.getArgument(1);
            Set<Long> result = new HashSet<>(organizationIds);
            if (dataIds != null) {
                result.retainAll(dataIds);
            }
            return result;
        });
        return new Scope(data, org);
    }

    private void injectScope(Object target, Scope scope) {
        ReflectionTestUtils.setField(target, "dataScopeService", scope.data());
        ReflectionTestUtils.setField(target, "organizationScopeService", scope.org());
    }

    @Test
    void bench一覧はscope内の要員だけをSQLで絞り空scopeは0件() {
        com.ses.mapper.EngineerMapper engineerMapper = mock(com.ses.mapper.EngineerMapper.class);
        var service = new com.ses.service.impl.AnalyticsServiceImpl(engineerMapper,
                mock(com.ses.mapper.ContractMapper.class), mock(com.ses.mapper.EngineerSkillMapper.class),
                mock(com.ses.mapper.EngineerSalesMapper.class), mock(com.ses.service.SystemConfigService.class),
                mock(com.ses.service.UtilizationCalcService.class));
        injectScope(service, scopedManager(Set.of(), Set.of(11L), Set.of()));
        when(engineerMapper.selectList(any())).thenReturn(List.of());

        assertTrue(service.benchList().isEmpty());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<Engineer>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(engineerMapper).selectList(captor.capture());
        // MyBatis-Plus は SQL 生成時に初めてパラメータを詰める。
        assertTrue(captor.getValue().getTargetSql().contains("IN"));
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(11L),
                "Bench一覧のSQLにscope内の要員IDが入ること");

        injectScope(service, scopedManager(Set.of(), Set.of(), Set.of()));
        assertTrue(service.benchList().isEmpty());
    }

    @Test
    void 営業成績はscope内の契約だけを集計し全営業の行を出さない() {
        com.ses.service.SysUserService sysUserService = mock(com.ses.service.SysUserService.class);
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        com.ses.mapper.ProposalMapper proposalMapper = mock(com.ses.mapper.ProposalMapper.class);
        com.ses.mapper.WorkRecordMapper workRecordMapper = mock(com.ses.mapper.WorkRecordMapper.class);
        com.ses.mapper.EngineerSalesMapper engineerSalesMapper = mock(com.ses.mapper.EngineerSalesMapper.class);
        com.ses.mapper.SysUserMapper sysUserMapper = mock(com.ses.mapper.SysUserMapper.class);
        com.ses.service.billing.MonthlyRevenueCalcService revenue =
                mock(com.ses.service.billing.MonthlyRevenueCalcService.class);
        com.ses.service.SystemConfigService config = mock(com.ses.service.SystemConfigService.class);
        var service = new com.ses.service.impl.SalesPerformanceServiceImpl(sysUserService, config,
                contractMapper, proposalMapper, workRecordMapper, engineerSalesMapper, sysUserMapper, revenue);
        injectScope(service, scopedManager(Set.of(10L), Set.of(11L), Set.of()));

        SysUser inScope = new SysUser();
        inScope.setId(1L);
        inScope.setRealName("範囲内営業");
        inScope.setRole("営業");
        SysUser other = new SysUser();
        other.setId(2L);
        other.setRealName("他部門営業");
        other.setRole("営業");
        when(sysUserService.list(any(Wrapper.class))).thenReturn(List.of(inScope, other));
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setSalesUserId(1L);
        contract.setStatus("稼動中");
        when(contractMapper.selectListForTenant(any(), eq("default"))).thenReturn(List.of(contract));
        when(sysUserMapper.selectByIdsIncludingDeleted(any())).thenReturn(List.of(inScope));
        when(engineerSalesMapper.countActivePrimaryGroupBySalesUserScoped(anyList())).thenReturn(List.of());
        when(proposalMapper.selectList(any())).thenReturn(List.of());
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(List.of());
        when(revenue.resolveContractAmountBatch(any(), any(), any())).thenReturn(Map.of());
        lenient().when(config.getString(any(), any())).thenAnswer(i -> i.getArgument(1));
        lenient().when(config.getDecimal(any(), any())).thenAnswer(i -> i.getArgument(1));

        var result = service.calculateMonthlyPerformance("2026-12");

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getSalesUserId());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<Contract>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(contractMapper).selectListForTenant(captor.capture(), eq("default"));
        captor.getValue().getTargetSql(); // SQL 生成時にパラメータが詰まる
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(10L));
        verify(engineerSalesMapper, never()).countActivePrimaryGroupBySalesUser();
    }

    @Test
    void 営業成績のscope時は提案した管理者を営業担当者行にしない() {
        com.ses.service.SysUserService sysUserService = mock(com.ses.service.SysUserService.class);
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        com.ses.mapper.ProposalMapper proposalMapper = mock(com.ses.mapper.ProposalMapper.class);
        com.ses.mapper.WorkRecordMapper workRecordMapper = mock(com.ses.mapper.WorkRecordMapper.class);
        com.ses.mapper.EngineerSalesMapper engineerSalesMapper = mock(com.ses.mapper.EngineerSalesMapper.class);
        com.ses.mapper.SysUserMapper sysUserMapper = mock(com.ses.mapper.SysUserMapper.class);
        com.ses.service.billing.MonthlyRevenueCalcService revenue =
                mock(com.ses.service.billing.MonthlyRevenueCalcService.class);
        com.ses.service.SystemConfigService config = mock(com.ses.service.SystemConfigService.class);
        var service = new com.ses.service.impl.SalesPerformanceServiceImpl(sysUserService, config,
                contractMapper, proposalMapper, workRecordMapper, engineerSalesMapper, sysUserMapper, revenue);
        injectScope(service, scopedManager(Set.of(10L), Set.of(11L), Set.of()));

        SysUser sales = new SysUser();
        sales.setId(1L);
        sales.setRealName("範囲内営業");
        sales.setRole("営業");
        SysUser admin = new SysUser();
        admin.setId(2L);
        admin.setRealName("日常管理者1");
        admin.setRole("管理者");
        when(sysUserService.list(any(Wrapper.class))).thenReturn(List.of(sales));
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setSalesUserId(1L);
        contract.setStatus("稼動中");
        when(contractMapper.selectListForTenant(any(), eq("default"))).thenReturn(List.of(contract));
        when(sysUserMapper.selectByIdsIncludingDeleted(any())).thenReturn(List.of(sales, admin));
        when(engineerSalesMapper.countActivePrimaryGroupBySalesUserScoped(anyList())).thenReturn(List.of());
        com.ses.entity.Proposal byAdmin = new com.ses.entity.Proposal();
        byAdmin.setProposedBy(2L);
        byAdmin.setStatus(com.ses.common.constant.StatusConstants.PROPOSAL_CONTRACTED);
        when(proposalMapper.selectList(any())).thenReturn(List.of(byAdmin));
        when(workRecordMapper.selectConfirmedByWorkMonthsAndContractIdsForTenant(any(), any(), any()))
                .thenReturn(List.of());
        when(revenue.resolveContractAmountBatch(any(), any(), any())).thenReturn(Map.of());
        lenient().when(config.getString(any(), any())).thenAnswer(i -> i.getArgument(1));
        lenient().when(config.getDecimal(any(), any())).thenAnswer(i -> i.getArgument(1));

        var result = service.calculateMonthlyPerformance("2026-12");

        assertEquals(1, result.size(), "管理者アカウントの行を混在させない（#682）");
        assertEquals(1L, result.get(0).getSalesUserId());
    }

    @Test
    void 資金繰りは明示scopeが無くても閲覧者のscopeで計算する() {
        com.ses.mapper.InvoiceMapper invoiceMapper = mock(com.ses.mapper.InvoiceMapper.class);
        com.ses.mapper.BpPaymentMapper bpPaymentMapper = mock(com.ses.mapper.BpPaymentMapper.class);
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        com.ses.service.billing.MonthlyRevenueCalcService revenue =
                mock(com.ses.service.billing.MonthlyRevenueCalcService.class);
        com.ses.service.FreeeIntegrationService freee = mock(com.ses.service.FreeeIntegrationService.class);
        var service = new com.ses.service.impl.CashFlowForecastServiceImpl(invoiceMapper,
                mock(com.ses.mapper.InvoicePaymentMapper.class), bpPaymentMapper, freee,
                mock(com.ses.service.SystemConfigService.class), contractMapper,
                mock(com.ses.mapper.WorkRecordMapper.class), revenue,
                Clock.system(ZoneId.of("Asia/Tokyo")));
        injectScope(service, scopedManager(Set.of(), Set.of(), Set.of()));
        when(freee.connected()).thenReturn(false);
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetailsScoped(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        when(contractMapper.selectListForTenant(any(), eq("default"))).thenReturn(List.of());
        when(revenue.calc(any(), any(), any()))
                .thenReturn(new com.ses.service.billing.MonthlyRevenueCalcService.MonthlyAmount(0, 0, false));

        var result = service.forecast(YearMonth.of(2026, 12), 1, new BigDecimal("999999999"));

        assertEquals(0, result.getReconciliation().getKpiSales().compareTo(BigDecimal.ZERO));
        assertEquals(0, result.getMonths().get(0).getBalance().compareTo(BigDecimal.ZERO),
                "scope中は全社の期首残高を混ぜないこと");
        verify(bpPaymentMapper, never()).selectListWithDetails(any(), any());
    }

    @Test
    void 月次締めの表示はscopeで絞る() {
        com.ses.mapper.WorkRecordMapper workRecordMapper = mock(com.ses.mapper.WorkRecordMapper.class);
        com.ses.mapper.InvoiceMapper invoiceMapper = mock(com.ses.mapper.InvoiceMapper.class);
        com.ses.mapper.BpPaymentMapper bpPaymentMapper = mock(com.ses.mapper.BpPaymentMapper.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.MenuCacheService> menuProvider = mock(ObjectProvider.class);
        var service = new com.ses.service.impl.MonthlyClosingServiceImpl(workRecordMapper, invoiceMapper,
                bpPaymentMapper, mock(com.ses.mapper.MonthlyClosingMapper.class),
                mock(com.ses.mapper.SysUserMapper.class),
                mock(com.ses.service.compliance.LaborComplianceService.class), menuProvider);
        injectScope(service, scopedManager(Set.of(10L), Set.of(11L), Set.of(20L)));
        var legalEntity = mock(com.ses.service.security.LegalEntityContextService.class);
        when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(1L);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntity);
        when(workRecordMapper.selectMonthlyGridScoped(any(), any(), any(), eq(true), any(), any(), any(), any()))
                .thenReturn(List.of());
        when(workRecordMapper.selectUnconfirmedDetailByWorkMonthScoped(any(), any(), any())).thenReturn(List.of());
        when(invoiceMapper.selectUnbilledWorkRecordsAllScoped(any(), any(), any())).thenReturn(List.of());
        when(bpPaymentMapper.selectListWithDetailsScoped(any(), any(), any(), isNull(), isNull(), any()))
                .thenReturn(List.of());
        when(invoiceMapper.selectOutstandingBalancesScoped(any(), eq(1L), any(), isNull())).thenReturn(List.of());

        var summary = service.summary("2026-12");

        assertEquals(0, summary.getUnpaidBpCount());
        assertEquals(0, summary.getOverdueCount());
        verify(workRecordMapper, never()).selectMonthlyGrid(any(), any(), any());
        verify(workRecordMapper, never()).selectUnconfirmedDetailByWorkMonthForTenant(any(), any());
        verify(invoiceMapper, never()).selectUnbilledWorkRecordsAll(any(), any());
        verify(bpPaymentMapper, never()).selectListWithDetailsForTenant(any(), any(), any());
        verify(invoiceMapper, never()).selectOutstandingBalancesForTenant(any(), any());
    }

    @Test
    void 入金消込は範囲内の請求書が候補になる入金だけを見せる() {
        com.ses.mapper.BankDepositMapper depositMapper = mock(com.ses.mapper.BankDepositMapper.class);
        com.ses.mapper.InvoiceMapper invoiceMapper = mock(com.ses.mapper.InvoiceMapper.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService> sync = mock(ObjectProvider.class);
        var service = new com.ses.service.impl.PaymentReconciliationServiceImpl(depositMapper, invoiceMapper,
                mock(com.ses.service.billing.BankDepositSource.class), mock(com.ses.service.InvoiceService.class),
                mock(org.springframework.context.ApplicationContext.class), sync,
                mock(com.ses.service.AuditLogService.class));
        injectScope(service, scopedManager(Set.of(), Set.of(), Set.of()));
        var legalEntity = mock(com.ses.service.security.LegalEntityContextService.class);
        when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(1L);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntity);
        BankDeposit deposit = new BankDeposit();
        deposit.setId(1L);
        deposit.setAmount(new BigDecimal("100000"));
        deposit.setPayerName("他部門の顧客");
        deposit.setStatus("未消込");
        when(depositMapper.selectList(any())).thenReturn(List.of(deposit));
        when(invoiceMapper.selectOutstandingBalancesScoped(eq("default"), eq(1L), any(), isNull())).thenReturn(List.of());

        assertTrue(service.listPending().isEmpty());
        assertTrue(service.listInvoiceOptions().isEmpty());
        verify(invoiceMapper, never()).selectOutstandingBalancesForTenant(any(), any());
    }

    @Test
    void コンプライアンス一覧は空scopeで全社契約を読まない() {
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        var service = new com.ses.service.compliance.LaborComplianceServiceImpl(contractMapper,
                mock(com.ses.mapper.BpPaymentMapper.class), mock(com.ses.mapper.EngineerMapper.class),
                mock(com.ses.mapper.ProjectMapper.class), mock(com.ses.service.SystemConfigService.class),
                mock(org.springframework.context.MessageSource.class),
                mock(com.ses.mapper.ComplianceFindingMapper.class));
        injectScope(service, scopedManager(Set.of(), Set.of(), Set.of()));

        assertTrue(service.findCurrentRisks().isEmpty());
        verify(contractMapper, never()).selectListForTenant(any(), any());
    }

    private AuthorizationService costDenied() {
        AuthorizationService authorization = mock(AuthorizationService.class);
        lenient().when(authorization.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);
        return authorization;
    }

    private Authentication hr() {
        return new UsernamePasswordAuthenticationToken("hr", null,
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
    }

    @Test
    void 利益分析と勤怠グリッドは原価を見られない利用者へ原価と粗利を返さない() {
        com.ses.service.DashboardService dashboard = mock(com.ses.service.DashboardService.class);
        var dashboardController = new com.ses.controller.api.DashboardApiController(dashboard,
                mock(com.ses.service.UtilizationForecastService.class));
        ReflectionTestUtils.setField(dashboardController, "authorizationService", costDenied());
        ContractProfitDto profit = new ContractProfitDto();
        profit.setSellingPrice(800000L);
        profit.setCostPrice(500000L);
        profit.setGrossProfitAmount(300000L);
        profit.setGrossProfitRate("37.5%");
        when(dashboard.getProfitAnalysis()).thenReturn(List.of(profit));

        var profitRow = dashboardController.getProfitAnalysis(null, hr()).getData().get(0);
        assertNull(profitRow.getCostPrice());
        assertNull(profitRow.getGrossProfitAmount());
        assertNull(profitRow.getGrossProfitRate());
        assertEquals(800000L, profitRow.getSellingPrice());

        com.ses.service.WorkRecordService workRecords = mock(com.ses.service.WorkRecordService.class);
        var workController = new com.ses.controller.api.WorkRecordApiController(workRecords,
                mock(com.ses.service.TimesheetPdfService.class));
        ReflectionTestUtils.setField(workController, "authorizationService", costDenied());
        WorkRecordGridDto grid = new WorkRecordGridDto();
        grid.setCostPrice(new BigDecimal("500000"));
        grid.setPaymentAmount(new BigDecimal("500000"));
        grid.setBillingAmount(new BigDecimal("800000"));
        when(workRecords.monthlyGrid("2026-12")).thenReturn(List.of(grid));

        var gridRow = workController.getGrid("2026-12", hr()).getData().get(0);
        assertNull(gridRow.getCostPrice());
        assertNull(gridRow.getPaymentAmount());
        assertEquals(new BigDecimal("800000"), gridRow.getBillingAmount());
    }

    @Test
    void 原価を見られない利用者の契約編集は送った原価を無視する() {
        com.ses.service.ContractService contractService = mock(com.ses.service.ContractService.class);
        com.ses.mapper.ContractMapper contractMapper = mock(com.ses.mapper.ContractMapper.class);
        DataScopeService data = mock(DataScopeService.class);
        OrganizationScopeService org = mock(OrganizationScopeService.class);
        when(data.isScoped()).thenReturn(false);
        when(org.hasFullAccess()).thenReturn(true);
        var controller = new com.ses.controller.api.ContractApiController(contractService,
                mock(com.ses.service.ContractRenewalService.class),
                mock(com.ses.service.RenewalCalendarService.class), contractMapper, data, org, costDenied(),
                mock(org.springframework.context.MessageSource.class),
                mock(com.ses.service.approval.ApprovalTargetAdapterRegistry.class),
                mock(com.ses.mapper.BpOrderMapper.class),
                mock(com.ses.mapper.EngineerMapper.class));
        Contract existing = new Contract();
        existing.setId(5L);
        existing.setCostPrice(new BigDecimal("500000"));
        when(contractMapper.selectByIdForTenant(5L, "default")).thenReturn(existing);
        when(contractService.updateWithBusinessRules(any(Contract.class), any())).thenReturn(List.of());

        ContractSaveDto dto = new ContractSaveDto();
        dto.setEngineerId(1L);
        dto.setProjectId(2L);
        dto.setCustomerId(3L);
        dto.setStartDate(LocalDate.of(2026, 12, 1));
        dto.setSellingPrice(new BigDecimal("800000"));
        dto.setCostPrice(BigDecimal.ONE);
        dto.setVersion(0);

        var result = controller.update(5L, dto, hr());

        ArgumentCaptor<Contract> captor = ArgumentCaptor.forClass(Contract.class);
        verify(contractService).updateWithBusinessRules(captor.capture(), any());
        assertNull(captor.getValue().getCostPrice(),
                "nullで渡し、サービスが行ロック後の旧値で補完すること");
        assertFalse(result.getData().isNegativeProfit());
    }

    @Test
    void コンプライアンスゲートの入口は管理者以外に出さない() {
        com.ses.service.MenuCacheService menus = mock(com.ses.service.MenuCacheService.class);
        Menu gate = new Menu();
        gate.setMenuKey("compliance-gate");
        gate.setApiPrefix("/api/compliance-gate");
        Menu dashboard = new Menu();
        dashboard.setMenuKey("dashboard");
        dashboard.setApiPrefix("/api/dashboard");
        when(menus.getMenuKeysByRole("HR")).thenReturn(List.of("compliance-gate", "dashboard"));
        when(menus.getAllMenus()).thenReturn(List.of(gate, dashboard));
        AuthorizationService authorization = mock(AuthorizationService.class);
        when(authorization.isAllowed(any(), any())).thenReturn(true);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.MenuCacheService> menuProvider = mock(ObjectProvider.class);
        when(menuProvider.getIfAvailable()).thenReturn(menus);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorization);

        // 画面を管理者だけに閉じている規則は SecurityConfig から求める（#1509。個別の除外は持たない）。
        gate.setPathPrefix("/compliance-gate");
        dashboard.setPathPrefix("/dashboard");
        var advice = new com.ses.config.GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider,
                        (authentication, path) -> !"/compliance-gate".equals(path)));

        assertEquals(List.of("dashboard"), advice.allowedMenus(hr(), new org.springframework.mock.web.MockHttpServletRequest()));
    }
}
