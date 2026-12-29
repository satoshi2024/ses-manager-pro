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
