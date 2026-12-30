package com.ses.integration;

import com.ses.common.exception.BusinessException;
import com.ses.entity.IntegrationJob;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.IntegrationJobEventMapper;
import com.ses.mapper.IntegrationJobMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.AccountingIntegrationWorker;
import com.ses.service.accounting.AccountingReconciliationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.accounting.PurchaseExpensePaymentIntegrationService;
import com.ses.service.accounting.SalesInvoiceIntegrationService;
import com.ses.service.compliance.LaborComplianceService;
import com.ses.service.gl.GlLedgerSwitchService;
import com.ses.service.impl.MonthlyClosingServiceImpl;
import com.ses.service.integration.FreeeAccountingJobTypes;
import com.ses.service.integration.IntegrationJobService;
import com.ses.service.integration.impl.IntegrationJobServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1574 段8: 切り替え済み法人のfreee会計送信停止守衛。
 * 新規登録・手動再試行・Worker再確認・月次締め照合条件の4入口を固定する。
 */
@ExtendWith(MockitoExtension.class)
class GlSwitchFreeeStopGuardTest {

    @Mock private IntegrationJobEventMapper jobEventMapper;
    @Mock private IntegrationJobMapper jobMapper;
    @Mock private GlLedgerSwitchService switchService;

    private IntegrationJobServiceImpl jobService;

    @BeforeEach
    void setUpJobService() {
        jobService = new IntegrationJobServiceImpl(jobEventMapper);
        ReflectionTestUtils.setField(jobService, "baseMapper", jobMapper);
        ReflectionTestUtils.setField(jobService, "glLedgerSwitchService", switchService);
        lenient().when(jobMapper.selectOne(any(), org.mockito.ArgumentMatchers.eq(true))).thenReturn(null);
        lenient().when(jobMapper.selectList(any())).thenReturn(List.of());
        lenient().when(jobMapper.insert(any(IntegrationJob.class))).thenAnswer(inv -> {
            IntegrationJob job = inv.getArgument(0);
            job.setId(1L);
            return 1;
        });
        lenient().when(jobMapper.selectById(anyLong())).thenAnswer(inv ->
                IntegrationJob.builder().id(inv.getArgument(0)).correlationId("corr").build());
        lenient().when(jobEventMapper.insert(any(com.ses.entity.IntegrationJobEvent.class))).thenReturn(1);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private IntegrationJob create(String jobType, Long legalEntityId) {
        return jobService.createJob(10L, jobType, "INVOICE", 100L,
                "key-" + jobType + "-" + legalEntityId, "hash",
                "{}", "default", legalEntityId, 5L);
    }

    @Test
    void createJob_switchedLegalEntity_accountingJob_rejected() {
        when(switchService.isSwitched("default", 7L)).thenReturn(true);

        assertThatThrownBy(() -> create("SALES_INVOICE_SYNC", 7L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.freeeStopped"));
        verify(jobMapper, never()).insert(any(IntegrationJob.class));
    }

    @Test
    void createJob_switchedLegalEntity_allAccountingTypes_rejected() {
        when(switchService.isSwitched("default", 7L)).thenReturn(true);
        for (String jobType : List.of("SALES_INVOICE_CANCEL", "BP_PURCHASE_SYNC",
                "PURCHASE_DEAL_SYNC", "EXPENSE_DEAL_SYNC", "PAYMENT_SYNC",
                "PURCHASE_PAYMENT_SYNC", "EXPENSE_PAYMENT_SYNC", "DEPOSIT_RECONCILE_SYNC")) {
            assertThatThrownBy(() -> create(jobType, 7L))
                    .as(jobType)
                    .isInstanceOf(BusinessException.class);
        }
        verify(jobMapper, never()).insert(any(IntegrationJob.class));
    }

    @Test
    void createJob_unswitchedLegalEntity_accountingJob_created() {
        when(switchService.isSwitched("default", 7L)).thenReturn(false);

        IntegrationJob job = create("SALES_INVOICE_SYNC", 7L);

        assertThat(job.getStatus()).isEqualTo("PENDING");
        verify(jobMapper).insert(any(IntegrationJob.class));
    }

    @Test
    void createJob_switchedLegalEntity_nonAccountingJob_created() {
        // 給与・勤怠（payroll）はt_integration_jobを使わないため種別自体が無い。
        // 分類外の種別は切り替え済みでも止めないことを固定する。
        IntegrationJob job = create("PAYROLL_SYNC", 7L);

        assertThat(job.getStatus()).isEqualTo("PENDING");
        verify(switchService, never()).isSwitched(anyString(), anyLong());
    }

    @Test
    void createJob_noLegalEntity_accountingJob_createdForScopeMissing() {
        // 法人なしはWorkerがSCOPE_MISSINGでfail-closedに失敗させる（freeeへ送られない）。
        IntegrationJob job = create("SALES_INVOICE_SYNC", null);

        assertThat(job.getStatus()).isEqualTo("PENDING");
        verify(switchService, never()).isSwitched(anyString(), anyLong());
    }

    @Test
    void createJob_existingJob_switched_returnsExistingWithoutRejecting() {
        IntegrationJob existing = IntegrationJob.builder()
                .id(9L).jobType("EXPENSE_DEAL_SYNC").status("PENDING")
                .payloadHash("hash").legalEntityId(7L).tenantId("default").build();
        when(jobMapper.selectOne(any(), org.mockito.ArgumentMatchers.eq(true))).thenReturn(existing);

        IntegrationJob job = create("EXPENSE_DEAL_SYNC", 7L);

        // 既存ジョブへの統合は止めない。未実行分はWorkerが取消し、
        // 経費自動連携は「取消済み＝終端」として終わる。
        assertThat(job.getId()).isEqualTo(9L);
        verify(switchService, never()).isSwitched(anyString(), anyLong());
    }

    @Test
    void resetForManualRetry_switchedLegalEntity_rejected() {
        IntegrationJob failed = IntegrationJob.builder()
                .id(3L).jobType("BP_PURCHASE_SYNC").status("FAILED")
                .tenantId("default").legalEntityId(7L).version(0).build();
        when(jobMapper.selectById(3L)).thenReturn(failed);
        when(switchService.isSwitched("default", 7L)).thenReturn(true);

        assertThatThrownBy(() -> jobService.resetForManualRetry(3L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.freeeStopped"));
    }

    // ---- Worker再確認 ----

    @Mock private IntegrationJobService workerJobService;
    @Mock private SalesInvoiceIntegrationService salesService;
    @Mock private PurchaseExpensePaymentIntegrationService purchaseService;
    @Mock private AccountingTimezoneResolver timezoneResolver;

    private AccountingIntegrationWorker worker() {
        AccountingIntegrationWorker worker = new AccountingIntegrationWorker(
                workerJobService, salesService, purchaseService, timezoneResolver);
        ReflectionTestUtils.setField(worker, "glLedgerSwitchService", switchService);
        lenient().when(timezoneResolver.resolve(anyString())).thenReturn(ZoneId.of("Asia/Tokyo"));
        return worker;
    }

    private IntegrationJob pendingJob(String jobType) {
        return IntegrationJob.builder()
                .id(11L).jobType(jobType).status("PENDING")
                .tenantId("default").legalEntityId(7L).version(0)
                .correlationId("corr").build();
    }

    @Test
    void worker_switchedLegalEntity_accountingJob_cancelledWithoutSending() {
        when(switchService.isSwitched("default", 7L)).thenReturn(true);
        IntegrationJob job = pendingJob("SALES_INVOICE_SYNC");

        worker().dispatchJob(job);

        verify(workerJobService).cancelBySystem(job,
                FreeeAccountingJobTypes.STOPPED_ERROR_CODE,
                FreeeAccountingJobTypes.STOPPED_MESSAGE_KEY);
        verify(salesService, never()).processSalesInvoiceJob(anyLong());
    }

    @Test
    void worker_unswitchedLegalEntity_accountingJob_dispatched() {
        when(switchService.isSwitched("default", 7L)).thenReturn(false);

        worker().dispatchJob(pendingJob("SALES_INVOICE_SYNC"));

        verify(salesService).processSalesInvoiceJob(11L);
        verify(workerJobService, never()).cancelBySystem(any(), anyString(), anyString());
    }

    @Test
    void worker_switchedLegalEntity_nonAccountingJob_notCancelledByGuard() {
        worker().dispatchJob(pendingJob("PAYROLL_SYNC"));

        verify(workerJobService, never()).cancelBySystem(any(), anyString(), anyString());
        verify(switchService, never()).isSwitched(anyString(), anyLong());
    }

    // ---- 月次締め照合条件 ----

    @Mock private WorkRecordMapper workRecordMapper;
    @Mock private InvoiceMapper invoiceMapper;
    @Mock private BpPaymentMapper bpPaymentMapper;
    @Mock private MonthlyClosingMapper monthlyClosingMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private LaborComplianceService laborComplianceService;
    @Mock private ObjectProvider<com.ses.service.MenuCacheService> menuCacheServiceProvider;
    @Mock private AccountingReconciliationService reconciliationService;
    @Mock private AttendanceScopeMapper attendanceScopeMapper;

    private MonthlyClosingServiceImpl closingService() {
        AccountingTenantContextHolder.setTenantId("default");
        MonthlyClosingServiceImpl service = new MonthlyClosingServiceImpl(
                workRecordMapper, invoiceMapper, bpPaymentMapper, monthlyClosingMapper,
                sysUserMapper, laborComplianceService, menuCacheServiceProvider);
        ReflectionTestUtils.setField(service, "accountingReconciliationService", reconciliationService);
        ReflectionTestUtils.setField(service, "glLedgerSwitchService", switchService);
        ReflectionTestUtils.setField(service, "attendanceScopeMapper", attendanceScopeMapper);
        lenient().when(workRecordMapper.selectMonthlyGrid(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        lenient().when(workRecordMapper.selectUnconfirmedDetailByWorkMonthForTenant(anyString(), anyString()))
                .thenReturn(List.of());
        lenient().when(invoiceMapper.selectUnbilledWorkRecordsAll(anyString(), anyString()))
                .thenReturn(List.of());
        lenient().when(bpPaymentMapper.selectListWithDetailsForTenant(anyString(), anyString(), anyString()))
                .thenReturn(List.of());
        lenient().when(monthlyClosingMapper.selectByTenantAndMonth(anyString(), anyString()))
                .thenReturn(null);
        lenient().when(monthlyClosingMapper.selectClosedMonths(anyString())).thenReturn(List.of());
        return service;
    }

    @Test
    void closing_allLegalEntitiesSwitched_skipsFreeeReconciliationGate() {
        when(attendanceScopeMapper.selectAllLegalEntityIdsForTenant("default")).thenReturn(List.of(7L, 8L));
        when(switchService.isSwitched(eq("default"), anyLong())).thenReturn(true);

        closingService().validateConfirmClosing("2026-11");

        verify(reconciliationService, never()).assertReconciledForClosing(anyString());
    }

    @Test
    void closing_oneLegalEntityUnswitched_keepsFreeeReconciliationGate() {
        when(attendanceScopeMapper.selectAllLegalEntityIdsForTenant("default")).thenReturn(List.of(7L, 8L));
        when(switchService.isSwitched("default", 7L)).thenReturn(true);
        when(switchService.isSwitched("default", 8L)).thenReturn(false);

        closingService().validateConfirmClosing("2026-11");

        // 締め・照合ともtenant全社母集団のため、混在状態では条件を残す。
        verify(reconciliationService).assertReconciledForClosing("2026-11");
    }

    @Test
    void closing_noLegalEntities_keepsFreeeReconciliationGate() {
        when(attendanceScopeMapper.selectAllLegalEntityIdsForTenant("default")).thenReturn(List.of());

        closingService().validateConfirmClosing("2026-11");

        verify(reconciliationService).assertReconciledForClosing("2026-11");
    }
}
