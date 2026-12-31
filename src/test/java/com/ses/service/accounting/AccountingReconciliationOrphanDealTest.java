package com.ses.service.accounting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto;
import com.ses.dto.accounting.PaymentFetchResult;
import com.ses.dto.accounting.canonical.CanonicalPaymentSync;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.entity.Invoice;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.impl.AccountingReconciliationServiceImpl;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #648 成功した送信ジョブだけでは外部取引を抑制しない。送信後に対象が無効化・削除された
 * 孤児取引は EXTERNAL_ONLY として出し、月を締めさせない。#650 REAUTH_REQUIRED と対象外。
 */
class AccountingReconciliationOrphanDealTest {

    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
    private final WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
    private final ExpenseRequestMapper expenseRequestMapper = mock(ExpenseRequestMapper.class);
    private final IntegrationJobService jobService = mock(IntegrationJobService.class);
    private final IntegrationConnectionService connectionService = mock(IntegrationConnectionService.class);
    private final AccountingProviderFactory providerFactory = mock(AccountingProviderFactory.class);
    private final AccountingProvider provider = mock(AccountingProvider.class);
    private AccountingReconciliationServiceImpl service;
    private IntegrationConnection connection;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(Invoice.class, IntegrationJob.class, BpPayment.class,
                ExpenseRequest.class, com.ses.entity.InvoicePayment.class,
                com.ses.entity.SystemConfig.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
        }
        InvoicePaymentMapper payments = mock(InvoicePaymentMapper.class);
        when(payments.selectList(any())).thenReturn(List.of());
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(workRecordMapper.selectByWorkMonthForTenant(any(), eq("default"))).thenReturn(List.of());
        when(expenseRequestMapper.selectForReconciliationByTenant(any(), any(), eq("default")))
                .thenReturn(List.of());
        OrganizationScopeService scope = mock(OrganizationScopeService.class);
        when(scope.hasFullAccess()).thenReturn(true);
        connection = new IntegrationConnection();
        connection.setId(3L);
        connection.setStatus("CONNECTED");
        connection.setEncryptedTokens("encrypted");
        when(connectionService.getOrCreateConnection("default", null, "freee", "accounting"))
                .thenReturn(connection);
        when(providerFactory.getProvider(connection)).thenReturn(provider);
        service = new AccountingReconciliationServiceImpl(invoiceMapper, bpPaymentMapper,
                mock(CustomerMapper.class), workRecordMapper, expenseRequestMapper, payments,
                mock(EngineerMapper.class), jobService, connectionService, providerFactory,
                mock(AccountingOrganizationResolver.class), scope, mock(SystemConfigMapper.class),
                new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 送信後に請求書が無効化された取引は外部のみで締められない() {
        deals("65001");
        when(jobService.list(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(job("SALES_INVOICE_SYNC", 5L, "65001")));
        when(invoiceMapper.selectById(5L)).thenReturn(null); // 論理削除済みは引けない

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isEqualTo(1);
        assertThat(summary.isReadyForClosing()).isFalse();
        assertThat(summary.getItems()).anyMatch(i -> "65001".equals(i.getExternalDealId())
                && "EXTERNAL_ONLY".equals(i.getStatus()));
    }

    @Test
    void 現存する前月分の請求書の取引は従来どおり抑制される() {
        deals("65001");
        when(jobService.list(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(job("SALES_INVOICE_SYNC", 5L, "65001")));
        Invoice invoice = new Invoice();
        invoice.setId(5L);
        invoice.setBillingMonth("2026-11");
        when(invoiceMapper.selectById(5L)).thenReturn(invoice);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isZero();
        assertThat(summary.isReadyForClosing()).isTrue();
    }

    @Test
    void 削除されたBP支払と経費の取引も外部のみになる() {
        deals("65003", "65004");
        when(jobService.list(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                job("BP_PURCHASE_SYNC", 6L, "65003"), job("EXPENSE_DEAL_SYNC", 7L, "65004")));
        when(bpPaymentMapper.selectByIdForTenant(6L, "default")).thenReturn(null);
        when(expenseRequestMapper.selectByIdForTenant(7L, "default")).thenReturn(null);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isEqualTo(2);
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    void 旧種別PURCHASE_DEAL_SYNCも送信ジョブとして照合し現存するBP支払は抑制される() {
        deals("65005");
        when(jobService.list(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(job("PURCHASE_DEAL_SYNC", 6L, "65005")));
        BpPayment bp = new BpPayment();
        bp.setId(6L);
        bp.setWorkRecordId(60L);
        when(bpPaymentMapper.selectByIdForTenant(6L, "default")).thenReturn(bp);
        WorkRecord workRecord = new WorkRecord();
        workRecord.setId(60L);
        workRecord.setWorkMonth("2026-11");
        when(workRecordMapper.selectByIdForTenant(60L, "default")).thenReturn(workRecord);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isZero();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<IntegrationJob>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        // 送信ジョブの照会と差額取引ジョブの照会（#1709）の2回。1回目が送信種別の条件を持つ
        verify(jobService, org.mockito.Mockito.times(2)).list(captor.capture());
        captor.getAllValues().get(0).getSqlSegment();
        assertThat(captor.getAllValues().get(0).getParamNameValuePairs().values().toString())
                .contains("PURCHASE_DEAL_SYNC").contains("BP_PURCHASE_SYNC")
                .contains("SALES_INVOICE_SYNC").contains("EXPENSE_DEAL_SYNC")
                .contains("SALES_INVOICE_CANCEL");
    }

    @Test
    void 現存する経費の取引は抑制され経費日の無い行は抑制されない() {
        deals("65006", "65007");
        when(jobService.list(any(LambdaQueryWrapper.class))).thenReturn(List.of(
                job("EXPENSE_DEAL_SYNC", 7L, "65006"), job("EXPENSE_DEAL_SYNC", 8L, "65007")));
        ExpenseRequest alive = new ExpenseRequest();
        alive.setId(7L);
        alive.setExpenseDate(LocalDate.of(2026, 11, 20));
        when(expenseRequestMapper.selectByIdForTenant(7L, "default")).thenReturn(alive);
        ExpenseRequest dateless = new ExpenseRequest();
        dateless.setId(8L);
        when(expenseRequestMapper.selectByIdForTenant(8L, "default")).thenReturn(dateless);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isEqualTo(1);
        assertThat(summary.getItems()).anyMatch(i -> "65007".equals(i.getExternalDealId()));
    }

    @Test
    void 再認証が必要な接続は接続不足として独立した理由で返す() {
        connection.setStatus("REAUTH_REQUIRED");

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.isExternalConnectionMissing()).isTrue();
        assertThat(summary.isExternalFetchFailed()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
        assertThat(summary.getItems()).anyMatch(i -> i.getDiscrepancyReason() != null
                && i.getDiscrepancyReason().contains("REAUTH_REQUIRED"));
        verify(provider, never()).fetchPayments(any(), any(), any());
    }

    @Test
    void freeeを使わない構成は差異0件でなく照合対象外を返す() {
        ReflectionTestUtils.setField(service, "freeeEnabled", false);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.isReconciliationSkipped()).isTrue();
        assertThat(summary.getItems()).isEmpty();
    }

    @Test
    void 返還済みの原請求書は未送信でも照合母集団に入らない() {
        // #1178 / GE-16: 返還済みは送れないため INTERNAL_ONLY のまま残さない
        deals();
        Invoice returned = new Invoice();
        returned.setId(5L);
        returned.setInvoiceNo("INV-5");
        returned.setBillingMonth("2026-12");
        returned.setStatus("返還済");
        returned.setTotal(new BigDecimal("1100000"));
        when(invoiceMapper.selectList(any())).thenReturn(List.of(returned));

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getInternalOnlyCount()).isZero();
        assertThat(summary.getItems()).noneMatch(i -> Long.valueOf(5L).equals(i.getInternalId()));
        assertThat(summary.isReadyForClosing()).isTrue();
    }

    @Test
    void 送信後に返還された請求書の取引は外部のみとして残る() {
        deals("65008");
        when(jobService.list(any(LambdaQueryWrapper.class)))
                .thenReturn(List.of(job("SALES_INVOICE_SYNC", 5L, "65008")));
        Invoice returned = new Invoice();
        returned.setId(5L);
        returned.setBillingMonth("2026-12");
        returned.setStatus("返還済");
        when(invoiceMapper.selectById(5L)).thenReturn(returned);
        when(invoiceMapper.selectList(any())).thenReturn(List.of(returned));

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isEqualTo(1);
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    void 締め済み月の未送信は対処付きの理由になる() {
        deals();
        Invoice invoice = new Invoice();
        invoice.setId(5L);
        invoice.setInvoiceNo("INV-5");
        invoice.setBillingMonth("2026-12");
        invoice.setStatus("送付済");
        invoice.setTotal(new BigDecimal("1100000"));
        when(invoiceMapper.selectList(any())).thenReturn(List.of(invoice));
        com.ses.mapper.MonthlyClosingMapper closingMapper = mock(com.ses.mapper.MonthlyClosingMapper.class);
        com.ses.entity.MonthlyClosing closing = new com.ses.entity.MonthlyClosing();
        closing.setConfirmedAt(java.time.LocalDateTime.now());
        when(closingMapper.selectByTenantAndMonth("default", "2026-12")).thenReturn(closing);
        ReflectionTestUtils.setField(service, "monthlyClosingMapper", closingMapper);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getItems()).anyMatch(i ->
                "accounting.reconcileReason.closedMonthNotSent".equals(i.getDiscrepancyReasonKey()));
    }

    @Test
    void 締め済み月の税抜旧取引は修正を勧めず除外理由の記録を案内する() {
        // #1565: 締めた月は直さない。未決済・決済済みのどちらも同じ口径にする
        WorkRecord wr = new WorkRecord();
        wr.setId(7L);
        wr.setWorkMonth("2026-12");
        when(workRecordMapper.selectByWorkMonthForTenant("2026-12", "default"))
                .thenReturn(List.of(wr));

        BpPayment unsettled = new BpPayment();
        unsettled.setId(11L);
        unsettled.setWorkRecordId(7L);
        unsettled.setAmount(new BigDecimal("500000"));
        unsettled.setPayeeCompanyName("虚構BP会社");
        BpPayment settled = new BpPayment();
        settled.setId(12L);
        settled.setWorkRecordId(7L);
        settled.setAmount(new BigDecimal("500000"));
        settled.setPayeeCompanyName("虚構BP会社");
        when(bpPaymentMapper.selectList(any())).thenReturn(List.of(unsettled, settled));
        when(jobService.getLatestJob("BP_PAYMENT", 11L, "BP_PURCHASE_SYNC"))
                .thenReturn(job("BP_PURCHASE_SYNC", 11L, "66011"));
        when(jobService.getLatestJob("BP_PAYMENT", 12L, "BP_PURCHASE_SYNC"))
                .thenReturn(job("BP_PURCHASE_SYNC", 12L, "66012"));

        // 外部金額はどちらも税抜500,000円（税込550,000円との差50,000円）
        when(provider.fetchPayments(eq(connection), any(), any())).thenReturn(
                PaymentFetchResult.builder().deals(List.of(
                        CanonicalPaymentSync.builder().dealId("66011")
                                .amount(new BigDecimal("500000")).settled(false).build(),
                        CanonicalPaymentSync.builder().dealId("66012")
                                .amount(new BigDecimal("500000")).settled(true).build()))
                        .payments(List.of()).build());

        com.ses.mapper.MonthlyClosingMapper closingMapper = mock(com.ses.mapper.MonthlyClosingMapper.class);
        com.ses.entity.MonthlyClosing closing = new com.ses.entity.MonthlyClosing();
        closing.setConfirmedAt(java.time.LocalDateTime.now());
        when(closingMapper.selectByTenantAndMonth("default", "2026-12")).thenReturn(closing);
        ReflectionTestUtils.setField(service, "monthlyClosingMapper", closingMapper);

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        var purchaseItems = summary.getItems().stream()
                .filter(i -> "PURCHASE".equals(i.getCategory())).toList();
        org.assertj.core.api.Assertions.assertThat(purchaseItems).hasSize(2);
        org.assertj.core.api.Assertions.assertThat(purchaseItems)
                .extracting(i -> i.getDiscrepancyReasonKey())
                .containsExactlyInAnyOrder(
                        "accounting.reconcileReason.purchaseTaxExclusiveLegacyClosedMonth",
                        "accounting.reconcileReason.purchaseTaxExclusiveLegacySettledClosedMonth");
        org.assertj.core.api.Assertions.assertThat(purchaseItems)
                .allSatisfy(i -> {
                    org.assertj.core.api.Assertions.assertThat(i.getDiscrepancyReason())
                            .contains("締め済みの月のためfreeeの取引は直さず、除外理由を記録してください")
                            .doesNotContain("freeeの画面で取引金額を税込へ直してください");
                    org.assertj.core.api.Assertions.assertThat(i.getDiscrepancyReasonArgs())
                            .containsExactly("550000", "500000", "50000");
                });
    }

    @Test
    void 入金消込の差額取引は外部のみにしない() {
        // #1709: 手数料の差額取引（adjustment_deal）はSESが作った取引として抑制する
        deals("65009");
        IntegrationJob adjustmentJob = job("DEPOSIT_RECONCILE_SYNC", 9L, "65010");
        adjustmentJob.setAdjustmentExternalId("65009");
        when(jobService.list(any(LambdaQueryWrapper.class))).thenReturn(List.of(adjustmentJob));

        AccountingReconciliationSummaryDto summary = service.reconcileMonth("2026-12");

        assertThat(summary.getExternalOnlyCount()).isZero();
        assertThat(summary.isReadyForClosing()).isTrue();
    }

    private void deals(String... dealIds) {
        List<CanonicalPaymentSync> deals = java.util.Arrays.stream(dealIds)
                .map(id -> CanonicalPaymentSync.builder().dealId(id)
                        .amount(new BigDecimal("1100000")).partnerName("取引先").build())
                .toList();
        when(provider.fetchPayments(eq(connection), any(), any())).thenReturn(
                PaymentFetchResult.builder().deals(deals).payments(List.of()).build());
    }

    private IntegrationJob job(String type, Long targetId, String dealId) {
        IntegrationJob job = new IntegrationJob();
        job.setJobType(type);
        job.setTargetId(targetId);
        job.setExternalId(dealId);
        job.setStatus("SUCCEEDED");
        job.setTenantId("default");
        job.setConnectionId(3L);
        return job;
    }
}
