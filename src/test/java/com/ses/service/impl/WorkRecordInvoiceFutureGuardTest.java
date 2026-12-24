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
 * #623（未来の入金日/支払日）・#624（検収未了の文言）・#887（当月内の未来日の入力/提出/確定/検収/請求）の回帰テスト。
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
    private BpPaymentMapper bpPaymentMapper;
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
        ReflectionTestUtils.setField(invoices, "workRecordDailyMapper", dailyMapper);
        bpPaymentMapper = mock(BpPaymentMapper.class);
        ReflectionTestUtils.setField(invoices, "bpPaymentMapper", bpPaymentMapper);
        ReflectionTestUtils.setField(invoices, "workRecordMapper", workRecordMapper);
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

    @Test
    void 未来月の月合計入力は拒否する() {
        // #1124: 管理者の月合計入力（saveHours）も日次入力・提出・確定と同じく未来月を拒否する。
        // 当月（2026-12）の保存が通ることは既存のversionテストで確認済み。
        assertThatThrownBy(() -> workRecords.saveHours(10L, "2027-01", new BigDecimal("10"), null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureMonth")
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
        verify(workRecordMapper, never()).insert(any(WorkRecord.class));
    }

    @Test
    void 月総時間を超える実績時間は拒否し上限ちょうどは保存できる() {
        // #1124: 2026-10 は31日＝744時間。745時間も小数で僅かに超える744.1時間も拒否する。
        assertThatThrownBy(() -> workRecords.saveHours(10L, "2026-10", new BigDecimal("745"), null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth")
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getArgs()).containsExactly(744);
                });
        assertThatThrownBy(() -> workRecords.saveHours(10L, "2026-10", new BigDecimal("744.1"), null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth");
        // 2026-02 は28日＝672時間。月の日数で上限が変わることも確認する。
        assertThatThrownBy(() -> workRecords.saveHours(10L, "2026-02", new BigDecimal("672.1"), null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth")
                .satisfies(e -> assertThat(((BusinessException) e).getArgs()).containsExactly(672));
        verify(workRecordMapper, never()).insert(any(WorkRecord.class));

        // 上限ちょうど（744時間）は保存できる。
        activeContract();
        when(workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(10L, "2026-10", "default"))
                .thenReturn(null);
        when(workRecordMapper.insert(any(WorkRecord.class))).thenReturn(1);
        WorkRecord saved = workRecords.saveHours(10L, "2026-10", new BigDecimal("744"), null, null);
        assertThat(saved.getActualHours()).isEqualByComparingTo("744");
    }

    @Test
    void 月総時間を超える既存行は提出承認月次確定できない() {
        // #1124: 入力ガード導入前に保存された超過行（2026-10に745時間）も先へ進ませない。
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(10L);
        record.setWorkMonth("2026-10");
        record.setActualHours(new BigDecimal("745"));
        record.setVersion(0);
        when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);
        activeContract();

        record.setStatus("入力中");
        assertThatThrownBy(() -> workRecords.submit(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth");
        verify(workRecordMapper, never()).updateToSubmittedForTenant(anyLong(), any(), anyString());

        record.setStatus("提出済");
        assertThatThrownBy(() -> workRecords.approve(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth");

        record.setStatus("入力中");
        when(workRecordMapper.selectByWorkMonthAndStatusesForTenant(eq("2026-10"), anyList(), eq("default")))
                .thenReturn(List.of(record));
        when(workRecordMapper.selectByIdForUpdateForTenant(5L, "default")).thenReturn(record);
        when(dailyMapper.selectCount(any())).thenReturn(0L);
        assertThatThrownBy(() -> workRecords.confirmMonth("2026-10"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.actualHoursExceedsMonth");
        verify(workRecordMapper, never()).updateToConfirmedForTenant(anyLong(), any(), any(), any(), anyString());
    }

    @SuppressWarnings("unchecked")
    private AcceptanceServiceImpl acceptanceService(AcceptanceMapper mapper) {
        AcceptanceServiceImpl service = new AcceptanceServiceImpl(contractMapper, workRecordMapper,
                mock(CustomerContactMapper.class), mock(DataScopeService.class), mock(DocumentService.class),
                mock(ObjectProvider.class));
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "clock", CLOCK);
        ReflectionTestUtils.setField(service, "workRecordDailyMapper", dailyMapper);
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

    private com.ses.entity.WorkRecordDaily dailyOn(LocalDate date) {
        com.ses.entity.WorkRecordDaily daily = new com.ses.entity.WorkRecordDaily();
        daily.setWorkDate(date);
        daily.setStartTime(java.time.LocalTime.of(9, 0));
        daily.setEndTime(java.time.LocalTime.of(18, 0));
        daily.setBreakMinutes(60);
        return daily;
    }

    private WorkRecord recordIn(String workMonth, String status) {
        WorkRecord record = new WorkRecord();
        record.setId(5L);
        record.setContractId(10L);
        record.setWorkMonth(workMonth);
        record.setStatus(status);
        record.setVersion(0);
        return record;
    }

    @Test
    void 当月でも今日より後の日の日次入力は項目別400で拒否し当日と過去日は保存できる() {
        // #887: 今日は2026-12-14。翌日（当月内）は入力できない。
        assertThatThrownBy(() -> workRecords.saveDaily(10L, "2026-12", dailyOn(LocalDate.of(2026, 12, 15))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureDate")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        verify(dailyMapper, never()).insert(any(com.ses.entity.WorkRecordDaily.class));

        // 過去月・前日・当日は従来どおり保存できる（境界）。
        activeContract();
        for (String[] monthAndDate : new String[][]{
                {"2026-11", "2026-11-30"}, {"2026-12", "2026-12-13"}, {"2026-12", "2026-12-14"}}) {
            WorkRecord record = recordIn(monthAndDate[0], "入力中");
            when(workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(10L, monthAndDate[0], "default"))
                    .thenReturn(record);
            when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);
            com.ses.entity.WorkRecordDaily daily = dailyOn(LocalDate.parse(monthAndDate[1]));
            when(dailyMapper.selectOne(any())).thenReturn(null);
            when(dailyMapper.insert(any(com.ses.entity.WorkRecordDaily.class))).thenReturn(1);
            when(dailyMapper.selectList(any())).thenReturn(List.of(daily));
            when(invoiceItemMapper.selectActiveInvoiceNosByWorkRecordIds(anyList())).thenReturn(List.of());
            when(workRecordMapper.updateByIdForTenant(any(WorkRecord.class), eq(0), eq("default"))).thenReturn(1);

            WorkRecord saved = workRecords.saveDaily(10L, monthAndDate[0], daily);

            assertThat(saved.getActualHours()).isEqualByComparingTo("8.00");
        }
    }

    @Test
    void 未来日行を含む既存実績は提出も承認も月次確定もできない() {
        // #887: 入力ガード導入前に保存された未来日行が残っていても先へ進めない。
        activeContract();
        WorkRecord record = recordIn("2026-12", "入力中");
        when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);
        when(dailyMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> workRecords.submit(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureDate");
        verify(workRecordMapper, never()).updateToSubmittedForTenant(anyLong(), any(), anyString());

        record.setStatus("提出済");
        assertThatThrownBy(() -> workRecords.approve(5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureDate");

        record.setStatus("入力中");
        when(workRecordMapper.selectByWorkMonthAndStatusesForTenant(eq("2026-12"), anyList(), eq("default")))
                .thenReturn(List.of(record));
        when(workRecordMapper.selectByIdForUpdateForTenant(5L, "default")).thenReturn(record);
        assertThatThrownBy(() -> workRecords.confirmMonth("2026-12"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.workRecord.futureDate");
        verify(workRecordMapper, never()).updateToConfirmedForTenant(anyLong(), any(), any(), any(), anyString());
    }

    @Test
    void 未来日行がなければ提出と月次確定ができる() {
        activeContract();
        WorkRecord record = recordIn("2026-12", "入力中");
        when(workRecordMapper.selectByIdForTenant(5L, "default")).thenReturn(record);
        when(dailyMapper.selectCount(any())).thenReturn(0L);
        when(workRecordMapper.updateToSubmittedForTenant(5L, 0, "default")).thenReturn(1);

        assertThatCode(() -> workRecords.submit(5L)).doesNotThrowAnyException();
        verify(workRecordMapper).updateToSubmittedForTenant(5L, 0, "default");

        WorkRecord confirming = recordIn("2026-12", "入力中");
        when(workRecordMapper.selectByWorkMonthAndStatusesForTenant(eq("2026-12"), anyList(), eq("default")))
                .thenReturn(List.of(confirming));
        when(workRecordMapper.selectByIdForUpdateForTenant(5L, "default")).thenReturn(confirming);
        when(workRecordMapper.updateToConfirmedForTenant(eq(5L), eq(0), any(), any(), eq("default")))
                .thenReturn(1);

        assertThatCode(() -> workRecords.confirmMonth("2026-12")).doesNotThrowAnyException();
        assertThat(confirming.getStatus()).isEqualTo("確定");
    }

    @Test
    void 未来日行を含む確定実績は検収提出も検収もできない() {
        AcceptanceMapper mapper = mock(AcceptanceMapper.class);
        AcceptanceServiceImpl service = acceptanceService(mapper);
        when(dailyMapper.selectCount(any())).thenReturn(1L);

        Contract contract = activeContract();
        contract.setAcceptanceRequired(true);
        contract.setCustomerId(1L);
        when(workRecordMapper.selectByContractIdAndMonthForUpdateForTenant(10L, "2026-12", "default"))
                .thenReturn(recordIn("2026-12", "確定"));
        assertThatThrownBy(() -> service.submit(10L, "2026-12"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.futureDate");

        Acceptance acceptance = new Acceptance();
        acceptance.setId(7L);
        acceptance.setContractId(10L);
        acceptance.setWorkRecordId(5L);
        acceptance.setWorkMonth("2026-12");
        acceptance.setStatus("提出済");
        when(mapper.selectByIdForUpdate(7L)).thenReturn(acceptance);
        when(mapper.selectById(7L)).thenReturn(acceptance);
        assertThatThrownBy(() -> service.accept(7L, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.acceptance.futureDate");
        verify(mapper, never()).updateById(any(Acceptance.class));
    }

    @Test
    void 未来日行を含む既存確定実績のBP支払は支払済にできず申請時点でも拒否する() {
        // #887: 請求生成を止めても、BP支払だけ先行して支払済にできてはならない。
        com.ses.entity.BpPayment bp = new com.ses.entity.BpPayment();
        bp.setId(1L);
        bp.setWorkRecordId(5L);
        bp.setStatus("未払");
        when(bpPaymentMapper.selectByIdForUpdate(1L)).thenReturn(bp);
        when(bpPaymentMapper.selectById(1L)).thenReturn(bp);
        when(workRecordMapper.selectByIdForTenant(5L, "default"))
                .thenReturn(recordIn("2026-12", "確定"));
        when(dailyMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> invoices.changeBpPaymentStatus(1L, "支払済", TODAY))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpPayment.futureDate")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        verify(bpPaymentMapper, never()).update(any(), any());

        // 承認経路も申請（snapshot）時点で同じ判定で拒否する。
        BpPaymentApprovalAdapter adapter = new BpPaymentApprovalAdapter(bpPaymentMapper,
                mock(InvoiceService.class), new com.fasterxml.jackson.databind.ObjectMapper(),
                mock(ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "clock", CLOCK);
        ReflectionTestUtils.setField(adapter, "workRecordDailyMapper", dailyMapper);
        assertThatThrownBy(() -> adapter.snapshot(1L, Map.of("status", "支払済")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.bpPayment.futureDate")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);

        // 未払へ戻す後始末は未来日行があっても妨げない。
        bp.setStatus("支払済");
        when(bpPaymentMapper.update(any(), any())).thenReturn(1);
        assertThatCode(() -> invoices.changeBpPaymentStatus(1L, "未払", null))
                .doesNotThrowAnyException();

        // 未来日行が無ければ支払済にできる（境界）。
        bp.setStatus("未払");
        when(dailyMapper.selectCount(any())).thenReturn(0L);
        assertThatCode(() -> invoices.changeBpPaymentStatus(1L, "支払済", TODAY))
                .doesNotThrowAnyException();
    }

    @Test
    void 未来日行を含む実績の請求書は生成できない() {
        com.ses.dto.invoice.UnbilledWorkRecordDto dto = new com.ses.dto.invoice.UnbilledWorkRecordDto();
        dto.setWorkRecordId(5L);
        dto.setBillingAmount(new BigDecimal("800000"));
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-12")).thenReturn(List.of(dto));
        when(dailyMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> invoices.generate(1L, "2026-12"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.invoice.futureDate");
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }
}
