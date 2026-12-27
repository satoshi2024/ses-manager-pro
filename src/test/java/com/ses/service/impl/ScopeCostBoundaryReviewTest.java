package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.WorkRecordGridDto;
import com.ses.dto.invoice.BpPaymentListDto;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #626・営業DataScope: 月次締めの未払BP支払額を原価を見られない利用者へ返さず、
 * 組織scopeが無い営業でも勤怠は担当契約の scoped SQL で読む。
 */
class ScopeCostBoundaryReviewTest {

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    // ===== #626 月次締め =====

    private MonthlyClosingServiceImpl closingService(BpPaymentMapper bpPaymentMapper,
                                                     AuthorizationService authorizationService) {
        WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
        InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
        lenient().when(workRecordMapper.selectMonthlyGrid(any(), any(), any())).thenReturn(List.of());
        lenient().when(workRecordMapper.selectUnconfirmedDetailByWorkMonthForTenant(any(), any()))
                .thenReturn(List.of());
        lenient().when(invoiceMapper.selectUnbilledWorkRecordsAll(any(), any())).thenReturn(List.of());
        lenient().when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of());
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.MenuCacheService> menuProvider = mock(ObjectProvider.class);
        MonthlyClosingServiceImpl service = new MonthlyClosingServiceImpl(workRecordMapper, invoiceMapper,
                bpPaymentMapper, mock(com.ses.mapper.MonthlyClosingMapper.class),
                mock(com.ses.mapper.SysUserMapper.class),
                mock(com.ses.service.compliance.LaborComplianceService.class), menuProvider);
        ReflectionTestUtils.setField(service, "authorizationService", authorizationService);
        var legalEntity = mock(com.ses.service.security.LegalEntityContextService.class);
        lenient().when(legalEntity.resolveLegalEntityIdForRead()).thenReturn(1L);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntity);
        return service;
    }

    private static BpPaymentListDto unpaidBp() {
        BpPaymentListDto row = new BpPaymentListDto();
        row.setId(30L);
        row.setEngineerName("要員A");
        row.setAmount(new BigDecimal("800000"));
        row.setStatus("未払");
        return row;
    }

    @Test
    void 原価を見られない利用者へ未払BPの支払額を返さず件数だけ残す() {
        BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
        when(bpPaymentMapper.selectListWithDetailsForTenant(any(), any(), any()))
                .thenReturn(List.of(unpaidBp()));
        AuthorizationService denied = mock(AuthorizationService.class);
        when(denied.isAllowed(nullable(org.springframework.security.core.Authentication.class),
                eq("contract.cost.view"))).thenReturn(false);

        var summary = closingService(bpPaymentMapper, denied).summary("2026-12");

        assertThat(summary.getUnpaidBpCount()).isEqualTo(1);
        assertThat(summary.getUnpaidBp().get(0).getAmount()).isNull();
        assertThat(summary.getUnpaidBp().get(0).getEngineerName()).isEqualTo("要員A");
    }

    @Test
    void 原価を見られる利用者へは未払BPの支払額を従来どおり返す() {
        BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
        when(bpPaymentMapper.selectListWithDetailsForTenant(any(), any(), any()))
                .thenReturn(List.of(unpaidBp()));
        AuthorizationService allowed = mock(AuthorizationService.class);
        when(allowed.isAllowed(nullable(org.springframework.security.core.Authentication.class),
                eq("contract.cost.view"))).thenReturn(true);

        var summary = closingService(bpPaymentMapper, allowed).summary("2026-12");

        assertThat(summary.getUnpaidBp().get(0).getAmount()).isEqualByComparingTo("800000");
    }

    @Test
    void 締め判定では会計照合の外部取得を繰り返さない() {
        // summary は会計照合を含まず、assertReconciledForClosing の全社照合だけが走ること。
        BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
        when(bpPaymentMapper.selectListWithDetailsForTenant(any(), any(), any())).thenReturn(List.of());
        AuthorizationService allowed = mock(AuthorizationService.class);
        lenient().when(allowed.isAllowed(any(), any())).thenReturn(true);
        MonthlyClosingServiceImpl service = closingService(bpPaymentMapper, allowed);
        com.ses.service.accounting.AccountingReconciliationService reconciliation =
                mock(com.ses.service.accounting.AccountingReconciliationService.class);
        ReflectionTestUtils.setField(service, "accountingReconciliationService", reconciliation);

        service.validateConfirmClosing("2026-12");

        verify(reconciliation, never()).reconcileMonth(any());
        verify(reconciliation).assertReconciledForClosing("2026-12");
    }

    // ===== 営業DataScopeの勤怠 =====

    private WorkRecordServiceImpl workRecordService(WorkRecordMapper mapper,
                                                    OrganizationScopeService organizationScope,
                                                    DataScopeService dataScope) {
        WorkRecordServiceImpl service = new WorkRecordServiceImpl(
                mock(com.ses.mapper.ContractMapper.class), mock(BpPaymentMapper.class),
                mock(com.ses.mapper.InvoiceItemMapper.class),
                mock(com.ses.service.NotificationService.class),
                mock(com.ses.mapper.WorkRecordDailyMapper.class),
                mock(com.ses.service.MonthlyClosingService.class),
                mock(com.ses.mapper.EngineerAccountLinkMapper.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "organizationScopeService", organizationScope);
        ReflectionTestUtils.setField(service, "dataScopeService", dataScope);
        return service;
    }

    private static WorkRecordGridDto gridRow(Long contractId) {
        WorkRecordGridDto row = new WorkRecordGridDto();
        row.setContractId(contractId);
        return row;
    }

    @Test
    void 組織scopeが無くても営業DataScopeの勤怠は担当契約で絞る() {
        WorkRecordMapper mapper = mock(WorkRecordMapper.class);
        OrganizationScopeService organizationScope = mock(OrganizationScopeService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        when(organizationScope.hasFullAccess()).thenReturn(true); // 営業は組織では絞らない
        when(dataScope.isSalesDataScoped()).thenReturn(true);
        when(dataScope.allowedContractIds()).thenReturn(Set.of(10L)); // 自分の担当だけ（他人の11は含まない）
        when(mapper.selectMonthlyGridScoped(any(), any(), any(), eq(true), eq(List.of()), eq(List.of()),
                any(), eq("default"))).thenReturn(List.of(gridRow(10L)));
        WorkRecordServiceImpl service = workRecordService(mapper, organizationScope, dataScope);

        var rows = service.monthlyGrid("2026-12");

        assertThat(rows).extracting(WorkRecordGridDto::getContractId).containsExactly(10L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> ids = ArgumentCaptor.forClass(List.class);
        verify(mapper).selectMonthlyGridScoped(any(), any(), any(), eq(true), eq(List.of()), eq(List.of()),
                ids.capture(), eq("default"));
        assertThat(ids.getValue()).containsExactly(10L);
        verify(mapper, never()).selectMonthlyGrid(any(), any(), any());

        // ページング・承認待ちも同じ境界（全件SQLへ回らない）
        Page<WorkRecordGridDto> page = new Page<>();
        when(mapper.selectMonthlyGridScopedPage(any(), any(), any(), any(), eq(true), any(), any(),
                any(), any(), any(), eq("default"))).thenReturn(page);
        assertThat(service.monthlyGridPage("2026-12", 1L, 50L, null, null)).isSameAs(page);
        verify(mapper, never()).selectMonthlyGridPage(any(), any(), any(), any(), any(), any());

        Page<com.ses.dto.workrecord.PendingApprovalItemDto> pending = new Page<>();
        pending.setTotal(0);
        pending.setRecords(List.of());
        when(mapper.selectPendingApprovalScopedPage(any(), any(), any(), any(), eq(true), any(), any(),
                any(), eq("default"))).thenReturn(pending);
        assertThat(service.pendingApprovalSummary("2026-12", 1L, 50L).getSubmittedCount()).isZero();
        verify(mapper, never()).selectPendingApprovalPage(any(), any(), any(), any());
    }

    @Test
    void 空の営業DataScopeは全件扱いにせずscopedSQLへ空集合を渡す() {
        WorkRecordMapper mapper = mock(WorkRecordMapper.class);
        OrganizationScopeService organizationScope = mock(OrganizationScopeService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        when(organizationScope.hasFullAccess()).thenReturn(true);
        when(dataScope.isSalesDataScoped()).thenReturn(true);
        when(dataScope.allowedContractIds()).thenReturn(Set.of());
        when(mapper.selectMonthlyGridScoped(any(), any(), any(), eq(true), any(), any(),
                eq(List.of()), eq("default"))).thenReturn(List.of());

        assertThat(workRecordService(mapper, organizationScope, dataScope).monthlyGrid("2026-12"))
                .isEmpty();
        verify(mapper, never()).selectMonthlyGrid(any(), any(), any());
    }

    @Test
    void 制限の無い管理者は従来の全件SQLを使う() {
        WorkRecordMapper mapper = mock(WorkRecordMapper.class);
        OrganizationScopeService organizationScope = mock(OrganizationScopeService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        when(organizationScope.hasFullAccess()).thenReturn(true);
        when(dataScope.isSalesDataScoped()).thenReturn(false);
        when(mapper.selectMonthlyGrid(any(), any(), eq("default")))
                .thenReturn(List.of(gridRow(10L), gridRow(11L)));

        assertThat(workRecordService(mapper, organizationScope, dataScope).monthlyGrid("2026-12"))
                .hasSize(2);
    }
}
