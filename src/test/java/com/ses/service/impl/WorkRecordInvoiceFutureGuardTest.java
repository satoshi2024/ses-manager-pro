package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.entity.Acceptance;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.entity.InvoicePayment;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.DocumentService;
import com.ses.service.InvoiceService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.LegalEntityContextService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #620（新規行のversion）・#621（未来月の確定/検収/請求）・#737（未来月の日次入力/提出）・#622（入金削除で送付状態へ戻す）・
 * #623（未来の入金日/支払日）・#624（検収未了の文言）の回帰テスト。
 * 業務日は2026-12-14（Asia/Tokyo）に固定し、当月・当日が許可される境界も併せて確認する。
 */
class WorkRecordInvoiceFutureGuardTest {

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);
    private static final Clock CLOCK = Clock.fixed(TODAY.atTime(10, 0).atZone(TOKYO).toInstant(), TOKYO);

    private WorkRecordMapper workRecordMapper;
    private ContractMapper contractMapper;
    private InvoiceItemMapper invoiceItemMapper;
    private WorkRecordDailyMapper dailyMapper;
    private WorkRecordServiceImpl workRecords;

    private InvoiceMapper invoiceMapper;
    private InvoicePaymentMapper paymentMapper;
    private InvoiceServiceImpl invoices;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        workRecordMapper = mock(WorkRecordMapper.class);
        contractMapper = mock(ContractMapper.class);
        invoiceItemMapper = mock(InvoiceItemMapper.class);
        dailyMapper = mock(WorkRecordDailyMapper.class);
        workRecords = new WorkRecordServiceImpl(contractMapper, mock(BpPaymentMapper.class), invoiceItemMapper,
                mock(NotificationService.class), dailyMapper, mock(MonthlyClosingService.class),
                mock(EngineerAccountLinkMapper.class));
        ReflectionTestUtils.setField(workRecords, "baseMapper", workRecordMapper);
        ReflectionTestUtils.setField(workRecords, "clock", CLOCK);

        invoiceMapper = mock(InvoiceMapper.class);
        paymentMapper = mock(InvoicePaymentMapper.class);
        invoices = new InvoiceServiceImpl();
        ReflectionTestUtils.setField(invoices, "baseMapper", invoiceMapper);
        ReflectionTestUtils.setField(invoices, "clock", CLOCK);
        ReflectionTestUtils.setField(invoices, "invoicePaymentMapper", paymentMapper);
        ReflectionTestUtils.setField(invoices, "bankDepositMapper", mock(BankDepositMapper.class));
        ReflectionTestUtils.setField(invoices, "monthlyClosingService", mock(MonthlyClosingService.class));
        ReflectionTestUtils.setField(invoices, "dataScopeService", mock(DataScopeService.class));
        ReflectionTestUtils.setField(invoices, "legalEntityContextService", mock(LegalEntityContextService.class));
        OrganizationScopeService scope = mock(OrganizationScopeService.class);
        lenient().when(scope.hasFullAccess()).thenReturn(true);
        ReflectionTestUtils.setField(invoices, "organizationScopeService", scope);
        CustomerMapper customers = mock(CustomerMapper.class);
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setLegalEntityId(1L);
        lenient().when(customers.selectById(anyLong())).thenReturn(customer);
        ReflectionTestUtils.setField(invoices, "customerMapper", customers);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private Contract activeContract() {
        Contract contract = new Contract();
        contract.setId(10L);
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setEndDate(LocalDate.of(2027, 3, 31));
        contract.setSellingPrice(new BigDecimal("800000"));
        when(contractMapper.selectByIdForUpdateForTenant(10L, "default")).thenReturn(contract);
        return contract;
    }

    @Test
    void 新規保存の応答はversion0を持ち次の編集が競合しない() {
        activeContract();
        when(workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(10L, "2026-12", "default"))
                .thenReturn(null);
        when(workRecordMapper.insert(any(WorkRecord.class))).thenReturn(1);

        WorkRecord saved = workRecords.saveHours(10L, "2026-12", new BigDecimal("160"), null, null);

        assertThat(saved.getVersion()).isEqualTo(0);
    }

    @Test
    void 更新保存の応答は進んだversionを持つ() {
        activeContract();
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(10L);
        record.setWorkMonth("2026-12");
        record.setStatus("入力中");
        record.setVersion(3);
        when(workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(10L, "2026-12", "default"))
                .thenReturn(record);
        when(dailyMapper.selectCount(any())).thenReturn(0L);
        when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(anyList())).thenReturn(List.of());
        when(workRecordMapper.updateByIdForTenant(any(WorkRecord.class), eq(3), eq("default"))).thenReturn(1);

        WorkRecord saved = workRecords.saveHours(10L, "2026-12", new BigDecimal("170"), null, 3);

        assertThat(saved.getVersion()).isEqualTo(4);
    }

    @Test
    void 未来月は月次確定できず当月はできる() {
        assertThatThrownBy(() -> workRecords.confirmMonth("2027-01"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth");
        when(workRecordMapper.selectByWorkMonthAndStatusesForTenant(anyString(), anyList(), eq("default")))
                .thenReturn(List.of());
        assertThatCode(() -> workRecords.confirmMonth("2026-12")).doesNotThrowAnyException();
    }

    @Test
    void 未来月の単件承認も拒否する() {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(10L);
        record.setWorkMonth("2027-03");
        record.setStatus("提出済");
        when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);

        assertThatThrownBy(() -> workRecords.approve(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth");
    }

    @Test
    void 未来月の日次入力と提出は拒否する() {
        // #737: saveDaily（マイ勤怠の日次保存）
        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        daily.setWorkDate(LocalDate.of(2027, 1, 5));
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(18, 0));
        daily.setBreakMinutes(60);
        assertThatThrownBy(() -> workRecords.saveDaily(10L, "2027-01", daily))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth");
        verify(dailyMapper, never()).insert(any(com.ses.entity.WorkRecordDaily.class));

        // submitByMonth は0h提出の新規行を作る前に拒否する
        assertThatThrownBy(() -> workRecords.submitByMonth(10L, "2027-01"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth");
        verify(workRecordMapper, never()).insert(any(WorkRecord.class));

        // 既存の未来月行も提出できない
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(10L);
        record.setWorkMonth("2027-01");
        record.setStatus("入力中");
        record.setVersion(0);
        when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);
        activeContract();
        assertThatThrownBy(() -> workRecords.submit(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth");
        verify(workRecordMapper, never()).updateToSubmittedForTenant(anyLong(), any(), anyString());
    }

    @SuppressWarnings("unchecked")
    private AcceptanceServiceImpl acceptanceService(AcceptanceMapper mapper) {
        AcceptanceServiceImpl service = new AcceptanceServiceImpl(contractMapper, workRecordMapper,
                mock(CustomerContactMapper.class), mock(DataScopeService.class), mock(DocumentService.class),
                mock(ObjectProvider.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "clock", CLOCK);
        return service;
    }

    @Test
    void 未来月は検収提出も検収もできない() {
        AcceptanceMapper mapper = mock(AcceptanceMapper.class);
        AcceptanceServiceImpl service = acceptanceService(mapper);
        assertThatThrownBy(() -> service.submit(10L, "2027-01"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.futureMonth");

        Acceptance acceptance = new Acceptance();
        acceptance.setId(7L);
        acceptance.setWorkMonth("2027-01");
        acceptance.setStatus("提出済");
        when(mapper.selectByIdForUpdate(7L)).thenReturn(acceptance);
        when(mapper.selectById(7L)).thenReturn(acceptance);
        assertThatThrownBy(() -> service.accept(7L, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.futureMonth");
        verify(mapper, never()).updateById(any(Acceptance.class));
    }

    @Test
    void 未来月の請求書は生成できない() {
        assertThatThrownBy(() -> invoices.generate(1L, "2027-03"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.invoice.futureMonth");
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    @Test
    void 確定実績があるが検収未了なら検収を促す文言を返す() {
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-11")).thenReturn(List.of());
        when(invoiceMapper.countConfirmedUnbilledWorkRecords(1L, "2026-11")).thenReturn(1L);
        assertThatThrownBy(() -> invoices.generate(1L, "2026-11"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.invoice.acceptancePending");

        when(invoiceMapper.countConfirmedUnbilledWorkRecords(1L, "2026-11")).thenReturn(0L);
        assertThatThrownBy(() -> invoices.generate(1L, "2026-11"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.invoice.noWorkRecord");
    }

    private Invoice invoice(String status, LocalDateTime sentAt) {
        Invoice invoice = new Invoice();
        invoice.setId(1L);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setBillingMonth("2026-11");
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setStatus(status);
        invoice.setSentAt(sentAt);
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        return invoice;
    }

    @Test
    void 未来の入金日は拒否し当日は登録できる() {
        invoice("送付済", TODAY.minusDays(5).atStartOfDay());
        InvoicePaymentCreateRequest future = new InvoicePaymentCreateRequest();
        future.setAmount(new BigDecimal("1000"));
        future.setPaidDate(LocalDate.of(2030, 1, 1));
        assertThatThrownBy(() -> invoices.addPayment(1L, future))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.invoice.paymentDateFuture");
        verify(paymentMapper, never()).insert(any(InvoicePayment.class));

        InvoicePaymentCreateRequest today = new InvoicePaymentCreateRequest();
        today.setAmount(new BigDecimal("1000"));
        today.setPaidDate(TODAY);
        InvoicePayment stored = new InvoicePayment();
        stored.setAmount(new BigDecimal("1000"));
        stored.setPaidDate(TODAY);
        when(paymentMapper.selectList(any())).thenReturn(List.of(), List.of(stored));
        when(paymentMapper.insert(any(InvoicePayment.class))).thenReturn(1);
        assertThatCode(() -> invoices.addPayment(1L, today)).doesNotThrowAnyException();
    }

    private String deleteOnlyPaymentAndCaptureStatus() {
        InvoicePayment payment = new InvoicePayment();
        payment.setId(5L);
        payment.setInvoiceId(1L);
        when(paymentMapper.selectById(5L)).thenReturn(payment);
        when(paymentMapper.selectList(any())).thenReturn(List.of());
        invoices.deletePayment(1L, 5L);
        ArgumentCaptor<UpdateWrapper<Invoice>> captor = ArgumentCaptor.captor();
        verify(invoiceMapper).update(any(), captor.capture());
        return captor.getValue().getParamNameValuePairs().values().stream()
                .filter(v -> "未送付".equals(v) || "送付済".equals(v)).findFirst().map(String::valueOf).orElse(null);
    }

    @Test
    void 未送付の請求書の入金を削除すると未送付へ戻る() {
        invoice("一部入金", null);
        assertThat(deleteOnlyPaymentAndCaptureStatus()).isEqualTo("未送付");
    }

    @Test
    void 送付済の請求書の入金を削除すると送付済へ戻る() {
        invoice("一部入金", TODAY.minusDays(5).atStartOfDay());
        assertThat(deleteOnlyPaymentAndCaptureStatus()).isEqualTo("送付済");
    }

    @Test
    void 送付と未送付への遷移で送付日時を刻み消す() {
        Invoice invoice = invoice("未送付", null);
        when(invoiceMapper.updateById(any(Invoice.class))).thenReturn(1);
        invoices.changeStatus(1L, "送付済", null);
        assertThat(invoice.getSentAt()).isEqualTo(TODAY.atTime(10, 0));

        invoices.changeStatus(1L, "未送付", null);
        assertThat(invoice.getSentAt()).isNull();
    }

    @Test
    void 未来のBP支払日は申請時も適用時も拒否する() {
        BpPaymentApprovalAdapter adapter = new BpPaymentApprovalAdapter(mock(BpPaymentMapper.class),
                mock(InvoiceService.class), new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "clock", CLOCK);
        ApprovalSnapshot future = new ApprovalSnapshot(0L, null, null,
                Map.of("status", "支払済", "paidDate", LocalDate.of(2030, 1, 1)), Map.of());
        assertThatThrownBy(() -> adapter.validateBeforeRequest(future))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpPayment.paidDateFuture");
        ApprovalSnapshot today = new ApprovalSnapshot(0L, null, null,
                Map.of("status", "支払済", "paidDate", TODAY), Map.of());
        assertThatCode(() -> adapter.validateBeforeRequest(today)).doesNotThrowAnyException();

        assertThatThrownBy(() -> invoices.changeBpPaymentStatus(1L, "支払済", LocalDate.of(2030, 1, 1)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpPayment.paidDateFuture");
    }
}
