package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.PaymentFetchResult;
import com.ses.dto.accounting.canonical.CanonicalPaymentSync;
import com.ses.entity.BpPayment;
import com.ses.entity.IntegrationConnection;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #638・#625: scope限定の月次照合は「締可」を断言せず、明示原価センタでも
 * 業務母集団の外の請求・BP支払を出さない。締めエラーへ全社の件数も載せない。
 */
class AccountingReconciliationScopeBoundaryTest {

    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
    private final WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
    private final ExpenseRequestMapper expenseRequestMapper = mock(ExpenseRequestMapper.class);
    private final InvoicePaymentMapper invoicePaymentMapper = mock(InvoicePaymentMapper.class);
    private final IntegrationConnectionService connectionService = mock(IntegrationConnectionService.class);
    private final AccountingProviderFactory providerFactory = mock(AccountingProviderFactory.class);
    private final AccountingProvider provider = mock(AccountingProvider.class);
    private final OrganizationScopeService organizationScopeService = mock(OrganizationScopeService.class);

    private AccountingReconciliationServiceImpl service() {
        return new AccountingReconciliationServiceImpl(
                invoiceMapper, bpPaymentMapper, mock(CustomerMapper.class), workRecordMapper,
                expenseRequestMapper, invoicePaymentMapper, mock(EngineerMapper.class),
                mock(IntegrationJobService.class), connectionService, providerFactory,
                mock(AccountingOrganizationResolver.class), organizationScopeService,
                mock(SystemConfigMapper.class), new ObjectMapper());
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        IntegrationConnection connection = new IntegrationConnection();
        connection.setId(1L);
        connection.setEncryptedTokens("token");
        lenient().when(connectionService.getOrCreateConnection("default", null, "freee", "accounting"))
                .thenReturn(connection);
        lenient().when(providerFactory.getProvider(connection)).thenReturn(provider);
        lenient().when(invoiceMapper.selectForReconciliationScoped(any(), any())).thenReturn(List.of());
        lenient().when(bpPaymentMapper.selectForReconciliationScoped(any(), any())).thenReturn(List.of());
        lenient().when(expenseRequestMapper.selectForReconciliationScoped(any(), any(), any(), any()))
                .thenReturn(List.of());
        lenient().when(invoicePaymentMapper.selectForReconciliationScoped(any(), any(), any()))
                .thenReturn(List.of());
        lenient().when(invoiceMapper.selectList(any())).thenReturn(List.of());
        lenient().when(workRecordMapper.selectByWorkMonthForTenant(any(), any())).thenReturn(List.of());
        lenient().when(expenseRequestMapper.selectForReconciliationByTenant(any(), any(), any()))
                .thenReturn(List.of());
        lenient().when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private void scopedManager(Set<Long> invoices, Set<Long> contracts) {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        lenient().when(organizationScopeService.allowedOrganizationIds(any(LocalDate.class)))
                .thenReturn(Set.of(7L));
        lenient().when(organizationScopeService.allowedInvoiceIds(any(LocalDate.class)))
                .thenReturn(invoices);
        lenient().when(organizationScopeService.allowedContractIds(any(LocalDate.class)))
                .thenReturn(contracts);
    }

    private void externalDeals(CanonicalPaymentSync... deals) {
        when(provider.fetchPayments(any(), any(), any())).thenReturn(PaymentFetchResult.builder()
                .deals(List.of(deals)).payments(List.of()).build());
    }

    private static CanonicalPaymentSync otherDepartmentDeal() {
        return CanonicalPaymentSync.builder().dealId("9999").partnerName("他部門の取引先")
                .amount(new BigDecimal("1230000")).build();
    }

    @Test
    void scope限定の照合は見える範囲に差異が無くても締可にしない() {
        // ブラウザデモのマネージャー境界（要確認／締不可）と同じ状況を fast で固定する。
        // EXTERNAL_ONLY は全面抑止されるため件数は0になるが、全社の締め可否は分からない。
        scopedManager(Set.of(), Set.of());
        externalDeals(otherDepartmentDeal());

        var summary = service().reconcileMonth("2026-12");

        assertThat(summary.getItems()).isEmpty();
        assertThat(summary.getExternalOnlyCount()).isZero();
        assertThat(summary.isScopeLimited()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    void 管理者は差異が無ければ締可で外部のみがあれば締不可() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        externalDeals();

        var ready = service().reconcileMonth("2026-12");
        assertThat(ready.isScopeLimited()).isFalse();
        assertThat(ready.isReadyForClosing()).isTrue();

        externalDeals(otherDepartmentDeal());
        var notReady = service().reconcileMonth("2026-12");
        assertThat(notReady.getExternalOnlyCount()).isEqualTo(1);
        assertThat(notReady.isReadyForClosing()).isFalse();
    }

    @Test
    void 明示原価センタが自組織でも業務母集団の外の請求とBP支払は出ない() {
        scopedManager(Set.of(20L), Set.of(10L));
        externalDeals(otherDepartmentDeal());
        Invoice inScope = invoice(20L, 99L);
        Invoice crossDepartment = invoice(21L, 99L); // 原価センタは同じ（自組織）・要員は他部門
        when(invoiceMapper.selectForReconciliationScoped(any(), any()))
                .thenReturn(List.of(inScope, crossDepartment));
        BpPayment inScopeBp = bpPayment(30L, 300L, 99L);
        BpPayment crossBp = bpPayment(31L, 301L, 99L);
        when(bpPaymentMapper.selectForReconciliationScoped(any(), any()))
                .thenReturn(List.of(inScopeBp, crossBp));
        WorkRecord own = workRecord(300L, 10L);
        WorkRecord other = workRecord(301L, 11L);
        when(workRecordMapper.selectBatchIds(any())).thenReturn(List.of(own, other));

        var summary = service().reconcileMonth("2026-12");

        assertThat(summary.getItems()).extracting(item -> item.getCategory() + ":" + item.getInternalId())
                .containsExactlyInAnyOrder("SALES:20", "PURCHASE:30");
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    void 空scopeは原価センタ経由でも何も出ない() {
        scopedManager(Set.of(), Set.of());
        externalDeals();
        when(invoiceMapper.selectForReconciliationScoped(any(), any()))
                .thenReturn(List.of(invoice(21L, 99L)));
        when(bpPaymentMapper.selectForReconciliationScoped(any(), any()))
                .thenReturn(List.of(bpPayment(31L, 301L, 99L)));

        assertThat(service().reconcileMonth("2026-12").getItems()).isEmpty();
    }

    @Test
    void 締めエラーはscope限定の利用者へ全社の照合件数を載せない() {
        externalDeals();
        // 締め判定は全社母集団。範囲外の未送信請求が1件ある。
        when(invoiceMapper.selectList(any())).thenReturn(List.of(invoice(21L, 99L)));
        scopedManager(Set.of(), Set.of());

        assertThatThrownBy(() -> service().assertReconciledForClosing("2026-12"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getMessageKey())
                            .isEqualTo("error.accounting.reconciliationNotReadyForClosingScoped");
                    assertThat(e.getArgs()).isEmpty();
                });

        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        assertThatThrownBy(() -> service().assertReconciledForClosing("2026-12"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getMessageKey())
                            .isEqualTo("error.accounting.reconciliationNotReadyForClosing");
                    assertThat(e.getArgs()).isNotEmpty();
                });
    }

    private static Invoice invoice(Long id, Long costCenterId) {
        Invoice invoice = new Invoice();
        invoice.setId(id);
        invoice.setInvoiceNo("INV-" + id);
        invoice.setCustomerId(1L);
        invoice.setTotal(new BigDecimal("1100000"));
        invoice.setCostCenterId(costCenterId);
        return invoice;
    }

    private static BpPayment bpPayment(Long id, Long workRecordId, Long costCenterId) {
        BpPayment bp = new BpPayment();
        bp.setId(id);
        bp.setWorkRecordId(workRecordId);
        bp.setCostCenterId(costCenterId);
        bp.setAmount(new BigDecimal("800000"));
        bp.setPayeeCompanyName("BP会社" + id);
        return bp;
    }

    private static WorkRecord workRecord(Long id, Long contractId) {
        WorkRecord record = new WorkRecord();
        record.setId(id);
        record.setContractId(contractId);
        return record;
    }
}
