package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.BankDepositDto;
import com.ses.entity.BankDeposit;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.billing.BankDepositSource;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #638: 組織を持たない入金行は、範囲内の請求書と強く一致する（金額＋名義）ときだけ
 * scope限定の利用者へ見せ・消込させる。fetch の件数も見える分だけを返す。
 */
class PaymentReconciliationScopeBoundaryTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 20);

    private final BankDepositMapper depositMapper = mock(BankDepositMapper.class);
    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final BankDepositSource depositSource = mock(BankDepositSource.class);
    private final InvoiceService invoiceService = mock(InvoiceService.class);
    private final DataScopeService dataScopeService = mock(DataScopeService.class);
    private final OrganizationScopeService organizationScopeService = mock(OrganizationScopeService.class);
    private final com.ses.service.security.LegalEntityContextService legalEntityContextService =
            mock(com.ses.service.security.LegalEntityContextService.class);

    private PaymentReconciliationServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService> sync = mock(ObjectProvider.class);
        service = new PaymentReconciliationServiceImpl(depositMapper, invoiceMapper, depositSource,
                invoiceService, mock(org.springframework.context.ApplicationContext.class), sync,
                mock(com.ses.service.AuditLogService.class));
        ReflectionTestUtils.setField(service, "dataScopeService", dataScopeService);
        ReflectionTestUtils.setField(service, "organizationScopeService", organizationScopeService);
        ReflectionTestUtils.setField(service, "legalEntityContextService", legalEntityContextService);
        lenient().when(legalEntityContextService.resolveLegalEntityIdForRead()).thenReturn(1L);
        lenient().when(legalEntityContextService.isSingleLegalEntityTenant()).thenReturn(true);
        lenient().when(dataScopeService.isScoped()).thenReturn(true);
        lenient().when(organizationScopeService.hasFullAccess()).thenReturn(false);
        lenient().when(organizationScopeService.allowedInvoiceIds(any(LocalDate.class)))
                .thenReturn(Set.of(20L));
        lenient().when(invoiceMapper.selectOutstandingBalancesScoped(eq("default"), eq(1L), any(), isNull()))
                .thenReturn(List.of(inScopeInvoice()));
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private static InvoiceBalanceDto inScopeInvoice() {
        InvoiceBalanceDto invoice = new InvoiceBalanceDto();
        invoice.setInvoiceId(20L);
        invoice.setInvoiceNo("INV-20");
        invoice.setCustomerId(1L);
        invoice.setCustomerName("範囲内商事");
        invoice.setBalance(new BigDecimal("100000"));
        invoice.setDueDate(DATE);
        return invoice;
    }

    private static BankDeposit deposit(Long id, String payerName, String amount) {
        BankDeposit deposit = new BankDeposit();
        deposit.setId(id);
        deposit.setDepositDate(DATE);
        deposit.setAmount(new BigDecimal(amount));
        deposit.setPayerName(payerName);
        deposit.setStatus("未消込");
        return deposit;
    }

    @Test
    void 一覧は金額だけ一致する他部門の入金の名義を出さない() {
        when(depositMapper.selectList(any())).thenReturn(List.of(
                deposit(1L, "他部門の顧客株式会社", "100000"),   // 金額だけ一致
                deposit(2L, "範囲内商事株式会社", "90000"),       // 名義だけ一致
                deposit(3L, "範囲内商事株式会社", "100000")));   // 金額＋名義

        var pending = service.listPending();

        assertThat(pending).extracting(p -> p.getDepositId()).containsExactly(3L);
        assertThat(pending.get(0).getPayerName()).isEqualTo("範囲内商事株式会社");
    }

    @Test
    void 範囲外の入金は範囲内の請求書へも消込できない() {
        when(depositMapper.selectOne(any()))
                .thenReturn(deposit(1L, "他部門の顧客株式会社", "100000"));

        assertThatThrownBy(() -> service.apply(1L, 20L))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(404);
                    assertThat(e.getMessageKey()).isEqualTo("error.reconciliation.depositNotFound");
                });
        verify(invoiceService, never()).addPayment(any(), any());
        verify(depositMapper, never()).update(isNull(), any());
    }

    @Test
    void 強く一致する入金は消込できる() {
        when(depositMapper.selectOne(any()))
                .thenReturn(deposit(3L, "範囲内商事株式会社", "100000"));
        InvoicePaymentResponse payment = new InvoicePaymentResponse();
        payment.setId(99L);
        when(invoiceService.addPayment(eq(20L), any())).thenReturn(payment);
        when(depositMapper.update(isNull(), any())).thenReturn(1);

        service.apply(3L, 20L);

        verify(invoiceService).addPayment(eq(20L), any());
    }

    @Test
    void 空scopeでは入金が見えずfetchの件数も0() {
        when(invoiceMapper.selectOutstandingBalancesScoped(eq("default"), eq(1L), any(), isNull()))
                .thenReturn(List.of());
        when(depositMapper.selectList(any()))
                .thenReturn(List.of(deposit(3L, "範囲内商事株式会社", "100000")));
        assertThat(service.listPending()).isEmpty();

        when(depositMapper.selectList(any())).thenReturn(List.of());
        when(depositSource.fetch(any(), any()))
                .thenReturn(List.of(fetched("D1", "範囲内商事株式会社", "100000")));
        when(depositMapper.insert(any(BankDeposit.class))).thenReturn(1);

        var result = service.fetchAndReconcile(DATE.minusDays(1), DATE);
        assertThat(result.getFetchedCount()).isZero();
        assertThat(result.getNewCount()).isZero();
        assertThat(result.getPendingCount()).isZero();
    }

    @Test
    void fetchは全社の取得件数ではなく見える分だけを返す() {
        when(depositSource.fetch(any(), any())).thenReturn(List.of(
                fetched("D1", "範囲内商事株式会社", "100000"),
                fetched("D2", "他部門の顧客株式会社", "100000"),
                fetched("D3", "別の他部門株式会社", "500000")));
        when(depositMapper.insert(any(BankDeposit.class))).thenReturn(1);
        when(depositMapper.selectList(any())).thenReturn(List.of());

        var result = service.fetchAndReconcile(DATE.minusDays(1), DATE);

        assertThat(result.getFetchedCount()).isEqualTo(1);
        assertThat(result.getNewCount()).isEqualTo(1);
    }

    @Test
    void 管理者は金額だけ一致する入金も従来どおり見る() {
        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(invoiceMapper.selectOutstandingBalancesForTenant(eq("default"), eq(1L))).thenReturn(List.of(inScopeInvoice()));
        when(depositMapper.selectList(any()))
                .thenReturn(List.of(deposit(1L, "他部門の顧客株式会社", "100000")));

        assertThat(service.listPending()).hasSize(1);
    }

    private static BankDepositDto fetched(String id, String payerName, String amount) {
        BankDepositDto dto = new BankDepositDto();
        dto.setFreeeDepositId(id);
        dto.setDepositDate(DATE);
        dto.setAmount(new BigDecimal(amount));
        dto.setPayerName(payerName);
        return dto;
    }
}
