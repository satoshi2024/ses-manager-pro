package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.BpPayment;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.impl.PurchaseExpensePaymentIntegrationServiceImpl;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #647 BP仕入・経費のプレビューも送信ガードと同じ状態判定でblockerを出す。 */
class PurchaseExpensePreviewBlockerTest {

    private final BpPaymentMapper bpMapper = mock(BpPaymentMapper.class);
    private final ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
    private final WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
    private PurchaseExpensePaymentIntegrationServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        IntegrationConnection connection = new IntegrationConnection();
        connection.setId(3L);
        connection.setStatus("CONNECTED");
        IntegrationConnectionService connections = mock(IntegrationConnectionService.class);
        when(connections.getConnection("default", null, "freee", "accounting")).thenReturn(connection);
        ExternalMappingService mappings = mock(ExternalMappingService.class);
        when(mappings.inspect(any(), any(), any())).thenAnswer(invocation ->
                new ExternalMappingService.MappingCheck(invocation.getArgument(1),
                        invocation.getArgument(2), "1", "OK"));
        AccountingJobLegalEntityResolver legal = mock(AccountingJobLegalEntityResolver.class);
        when(legal.check(any(), any()))
                .thenReturn(new AccountingJobLegalEntityResolver.LegalEntityCheck(1L, "OK"));
        WorkRecord workRecord = new WorkRecord();
        workRecord.setId(60L);
        workRecord.setWorkMonth("2026-11");
        when(workRecordMapper.selectByIdForTenant(60L, "default")).thenReturn(workRecord);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.expense.ExpenseAccountingNotifier> notifier = mock(ObjectProvider.class);
        service = new PurchaseExpensePaymentIntegrationServiceImpl(bpMapper, mock(BpCompanyService.class),
                mock(BpBankAccountMapper.class), mock(EngineerMapper.class), expenseMapper, workRecordMapper,
                mock(MonthlyClosingService.class), connections, mappings, mock(IntegrationJobService.class),
                mock(AccountingProviderFactory.class), mock(AccountingOrganizationResolver.class),
                mock(AccountingTimezoneResolver.class), new ObjectMapper(), legal,
                mock(AccountingSendKeyResolver.class), notifier);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 下書きのBP支払はプレビューでも理由付きで送信不可になる() {
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(bp("下書き"));

        var preview = service.previewBpPurchaseSync(6L);

        assertThat(preview.blockerMessageKeys())
                .containsExactly("error.accounting.bpPaymentNotSendable");
        assertThat(preview.sendable()).isFalse();
    }

    @Test
    void 支払済のBP支払も後送りできるようプレビューで送信可能になる() {
        // #1178: 先に支払済みにした分を送れないと月次照合に未送信が残り続ける
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(bp("支払済"));

        var preview = service.previewBpPurchaseSync(6L);

        assertThat(preview.blockerMessageKeys()).isEmpty();
        assertThat(preview.sendable()).isTrue();
    }

    @Test
    void 未払とステータス未設定のBP支払はガードと同じく送信できる() {
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(bp("未払"));
        assertThat(service.previewBpPurchaseSync(6L).sendable()).isTrue();

        // 送信ガードがnullを放行する旧行を、プレビューだけ止めない。
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(bp(null));
        var preview = service.previewBpPurchaseSync(6L);
        assertThat(preview.blockerMessageKeys()).isEmpty();
        assertThat(preview.sendable()).isTrue();
    }

    @Test
    void 下書きと申請中の経費はプレビューでも送信不可で承認後は送信できる() {
        for (String status : java.util.List.of("下書き", "申請中")) {
            when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense(status));
            var preview = service.previewExpenseSync(7L);
            assertThat(preview.blockerMessageKeys())
                    .containsExactly("error.accounting.expenseNotSendable");
            assertThat(preview.sendable()).isFalse();
        }
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("承認済"));
        assertThat(service.previewExpenseSync(7L).sendable()).isTrue();
    }

    @Test
    void プレビューは税抜と消費税と税込の三値を出す() {
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(bp("未払"));

        var preview = service.previewBpPurchaseSync(6L);

        assertThat(preview.payload().getTaxExclusiveAmount()).isEqualByComparingTo("500000");
        assertThat(preview.payload().getTaxAmount()).isEqualByComparingTo("50000");
        assertThat(preview.payload().getAmount()).isEqualByComparingTo("550000");
    }

    @Test
    void 税率が10パーセントでないBP支払はプレビューでも送信不可になる() {
        // 税区分マッピングは課税仕入10%用しか無いため、非課税・8%は金額と税区分が食い違う
        BpPayment nonTaxable = bp("未払");
        nonTaxable.setTaxRate(BigDecimal.ZERO);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(nonTaxable);

        var preview = service.previewBpPurchaseSync(6L);

        assertThat(preview.blockerMessageKeys())
                .containsExactly("error.accounting.bpTaxRateUnsupported");
        assertThat(preview.sendable()).isFalse();
    }

    @Test
    void 請求書税額を転記した未確認行は送信もプレビューも止まる() {
        // PR #1607 中2: 税抜500,000→300,000へ変えても転記税額50,000が残る行
        BpPayment stale = bp("未払");
        stale.setAmount(new BigDecimal("300000"));
        stale.setTaxRate(new BigDecimal("0.1000"));
        stale.setTaxAmount(new BigDecimal("50000"));
        stale.setTaxInclusiveAmount(new BigDecimal("550000"));
        stale.setTaxAmountFromInvoice(1);
        stale.setTaxConfirmedFlag(0);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(stale);

        var preview = service.previewBpPurchaseSync(6L);
        assertThat(preview.blockerMessageKeys())
                .containsExactly("error.accounting.bpInvoiceTaxUnconfirmed");
        assertThat(preview.sendable()).isFalse();
        assertThatThrownBy(() -> service.triggerBpPurchaseSync(6L, 1L))
                .hasMessageContaining("bpInvoiceTaxUnconfirmed");

        // 税確認し直した転記行は送れる
        stale.setTaxConfirmedFlag(1);
        stale.setTaxAmount(new BigDecimal("30000"));
        stale.setTaxInclusiveAmount(new BigDecimal("330000"));
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys()).isEmpty();

        // 転記でない未確認行と、税列が無い行（会計帳簿OFF）は止めない
        BpPayment notInvoice = bp("未払");
        notInvoice.setTaxRate(new BigDecimal("0.1000"));
        notInvoice.setTaxAmount(new BigDecimal("50000"));
        notInvoice.setTaxInclusiveAmount(new BigDecimal("550000"));
        notInvoice.setTaxAmountFromInvoice(0);
        notInvoice.setTaxConfirmedFlag(0);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(notInvoice);
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys()).isEmpty();

        BpPayment noTaxColumns = bp("未払");
        noTaxColumns.setTaxConfirmedFlag(0);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(noTaxColumns);
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys()).isEmpty();
    }

    @Test
    void 税率10パーセントで税額0円の行は送信もプレビューも止まる() {
        // PR #1607 中3: 課税仕入10%・vatなしで送るとfreee側の内税計算と食い違う
        BpPayment zeroTax = bp("未払");
        zeroTax.setTaxRate(new BigDecimal("0.1000"));
        zeroTax.setTaxAmount(BigDecimal.ZERO);
        zeroTax.setTaxInclusiveAmount(new BigDecimal("500000"));
        zeroTax.setTaxConfirmedFlag(1);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(zeroTax);

        var preview = service.previewBpPurchaseSync(6L);
        assertThat(preview.blockerMessageKeys())
                .containsExactly("error.accounting.bpTaxAmountMismatch");
        assertThat(preview.sendable()).isFalse();
        assertThatThrownBy(() -> service.triggerBpPurchaseSync(6L, 1L))
                .hasMessageContaining("bpTaxAmountMismatch");

        // 端数で税額0円になる少額は止めない
        BpPayment small = bp("未払");
        small.setAmount(new BigDecimal("9"));
        small.setTaxRate(new BigDecimal("0.1000"));
        small.setTaxAmount(BigDecimal.ZERO);
        small.setTaxInclusiveAmount(new BigDecimal("9"));
        small.setTaxConfirmedFlag(1);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(small);
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys()).isEmpty();

        // 経過措置（税額は全額・控除割合だけ下がる）は止めない
        BpPayment transitional = bp("未払");
        transitional.setTaxRate(new BigDecimal("0.1000"));
        transitional.setTaxAmount(new BigDecimal("50000"));
        transitional.setTaxInclusiveAmount(new BigDecimal("550000"));
        transitional.setTaxConfirmedFlag(1);
        transitional.setInvoiceRegisteredFlag(0);
        transitional.setDeductibleRatio(new BigDecimal("0.70"));
        transitional.setTransitionalMeasureFlag(1);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(transitional);
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys()).isEmpty();

        // 非課税（税率0%・税額0円）は矛盾ではなく、従来の税率未対応だけが出る
        BpPayment nonTaxable = bp("未払");
        nonTaxable.setTaxRate(BigDecimal.ZERO);
        nonTaxable.setTaxAmount(BigDecimal.ZERO);
        nonTaxable.setTaxInclusiveAmount(new BigDecimal("500000"));
        nonTaxable.setTaxConfirmedFlag(1);
        when(bpMapper.selectByIdForTenant(6L, "default")).thenReturn(nonTaxable);
        assertThat(service.previewBpPurchaseSync(6L).blockerMessageKeys())
                .containsExactly("error.accounting.bpTaxRateUnsupported");
    }

    private BpPayment bp(String status) {
        BpPayment bp = new BpPayment();
        bp.setId(6L);
        bp.setWorkRecordId(60L);
        bp.setBpCompanyId(9L);
        bp.setAmount(new BigDecimal("500000"));
        bp.setStatus(status);
        return bp;
    }

    private ExpenseRequest expense(String status) {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(7L);
        expense.setEngineerId(20L);
        expense.setExpenseDate(LocalDate.of(2026, 11, 20));
        expense.setAmount(new BigDecimal("100000"));
        expense.setStatus(status);
        return expense;
    }
}
