package com.ses.service.accounting;

import com.ses.entity.BpPayment;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.WorkRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1179 対象月の請求・BP支払・経費を1ファイルの仕訳CSVにする。 */
class AccountingCsvExportServiceTest {

    private final InvoiceMapper invoiceMapper = mock(InvoiceMapper.class);
    private final BpPaymentMapper bpPaymentMapper = mock(BpPaymentMapper.class);
    private final WorkRecordMapper workRecordMapper = mock(WorkRecordMapper.class);
    private final ExpenseRequestMapper expenseRequestMapper = mock(ExpenseRequestMapper.class);
    private final CustomerMapper customerMapper = mock(CustomerMapper.class);
    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private final com.ses.service.SystemConfigService systemConfigService =
            mock(com.ses.service.SystemConfigService.class);
    private AccountingCsvExportService service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(Invoice.class, BpPayment.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
        }
        MessageSource messages = mock(MessageSource.class);
        when(messages.getMessage(any(), any(), any(), any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        when(systemConfigService.getString(any(), any())).thenReturn("DOWN");
        service = new AccountingCsvExportService(invoiceMapper, bpPaymentMapper, workRecordMapper,
                expenseRequestMapper, customerMapper, engineerMapper, messages, systemConfigService);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 請求とBP支払と経費が1ファイルに入り返還と未承認は除かれる() {
        Invoice sales = invoice(1L, "INV-1", "送付済", null, "1100000");
        Invoice returned = invoice(2L, "INV-2", "返還済", null, "550000");
        Invoice creditNote = invoice(3L, "INV-3", "送付済", "RETURN", "-550000");
        Invoice unsent = invoice(4L, "INV-4", "未送付", null, "220000");
        Invoice reducedRate = invoice(5L, "INV-5", "送付済", null, "108000");
        reducedRate.setTaxRate(new BigDecimal("0.08"));
        reducedRate.setSubtotal(new BigDecimal("100000"));
        reducedRate.setTax(new BigDecimal("8000"));
        when(invoiceMapper.selectList(any()))
                .thenReturn(List.of(sales, returned, creditNote, unsent, reducedRate));
        Customer customer = new Customer();
        customer.setId(10L);
        customer.setCompanyName("顧客,株式会社");
        when(customerMapper.selectBatchIds(any())).thenReturn(List.of(customer));

        WorkRecord workRecord = new WorkRecord();
        workRecord.setId(60L);
        workRecord.setWorkMonth("2026-12");
        when(workRecordMapper.selectByWorkMonthForTenant("2026-12", "default"))
                .thenReturn(List.of(workRecord));
        BpPayment paid = bp(6L, "支払済", "580000");
        BpPayment draft = bp(7L, "下書き", "100000");
        when(bpPaymentMapper.selectList(any())).thenReturn(List.of(paid, draft));

        ExpenseRequest approved = expense(8L, "承認済", "12000");
        ExpenseRequest pending = expense(9L, "申請中", "3000");
        when(expenseRequestMapper.selectForReconciliationByTenant(
                eq(LocalDate.of(2026, 12, 1)), eq(LocalDate.of(2026, 12, 31)), eq("default")))
                .thenReturn(List.of(approved, pending));
        Engineer engineer = new Engineer();
        engineer.setId(20L);
        engineer.setFullName("要員 太郎");
        when(engineerMapper.selectBatchIds(any())).thenReturn(List.of(engineer));

        String csv = service.exportMonthCsv("2026-12");
        List<String> lines = csv.lines().toList();

        // ヘッダー + 請求2（未送付・返還・返還請求書は除く） + BP支払1（支払済も含む） + 経費1
        assertThat(lines).hasSize(5);
        // 金額は税抜・消費税・税込の3列（#1565）
        assertThat(lines.get(0)).contains("accounting.csv.amountExclTax")
                .contains("accounting.csv.taxAmount").contains("accounting.csv.amountInclTax");
        assertThat(lines.get(1)).contains("INV-1").contains("1000000,100000,1100000")
                .contains("\"顧客,株式会社\"").contains("accounting.csv.taxSales10");
        // 保存税率0.08は8%の税区分になる（10%に寄せない）
        assertThat(lines.get(2)).contains("INV-5").contains("100000,8000,108000")
                .contains("accounting.csv.taxSales8");
        // BP支払は税抜580,000円・消費税58,000円・税込638,000円（税列が無い旧データ）
        assertThat(lines.get(3)).contains("BP-6").contains("580000,58000,638000").contains("支払済")
                .contains("accounting.csv.taxPurchase10");
        // 経費は税込12,000円から割り戻す（税抜10,910円・消費税1,090円、切捨て）
        assertThat(lines.get(4)).contains("EX-8").contains("10910,1090,12000").contains("要員 太郎");
        assertThat(csv).doesNotContain("INV-2").doesNotContain("INV-3").doesNotContain("INV-4")
                .doesNotContain("BP-7").doesNotContain("EX-9");
    }

    @Test
    void BP支払の保存済み税額と非課税がそのまま出る() {
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        WorkRecord workRecord = new WorkRecord();
        workRecord.setId(60L);
        workRecord.setWorkMonth("2026-12");
        when(workRecordMapper.selectByWorkMonthForTenant("2026-12", "default"))
                .thenReturn(List.of(workRecord));
        BpPayment stored = bp(6L, "支払済", "500000");
        stored.setTaxRate(new BigDecimal("0.1000"));
        stored.setTaxAmount(new BigDecimal("50000"));
        stored.setTaxInclusiveAmount(new BigDecimal("550000"));
        BpPayment nonTaxable = bp(7L, "未払", "300000");
        nonTaxable.setTaxRate(BigDecimal.ZERO);
        when(bpPaymentMapper.selectList(any())).thenReturn(List.of(stored, nonTaxable));
        when(expenseRequestMapper.selectForReconciliationByTenant(any(), any(), eq("default")))
                .thenReturn(List.of());

        List<String> lines = service.exportMonthCsv("2026-12").lines().toList();
        assertThat(lines).hasSize(3);
        // 保存済みの税額へ二重に税を足さない
        assertThat(lines.get(1)).contains("BP-6").contains("500000,50000,550000");
        // 非課税は消費税0・税込＝税抜、税区分は対象外
        assertThat(lines.get(2)).contains("BP-7").contains("300000,0,300000")
                .contains("accounting.csv.taxSales0");
    }

    @Test
    void 不正な年月は400になる() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.exportMonthCsv("2026/12"))
                .hasMessage("error.accounting.csvMonthInvalid");
    }

    private Invoice invoice(Long id, String no, String status, String type, String total) {
        Invoice invoice = new Invoice();
        invoice.setId(id);
        invoice.setInvoiceNo(no);
        invoice.setCustomerId(10L);
        invoice.setBillingMonth("2026-12");
        invoice.setStatus(status);
        invoice.setInvoiceType(type);
        invoice.setTotal(new BigDecimal(total));
        invoice.setTaxRate(new BigDecimal("10"));
        // 税抜・消費税は税込から10%で割った保存値相当（108,000円の請求書は8%で上書きする）
        BigDecimal totalBd = new BigDecimal(total);
        invoice.setSubtotal(totalBd.divide(new BigDecimal("1.1"), 0, java.math.RoundingMode.DOWN));
        invoice.setTax(totalBd.subtract(invoice.getSubtotal()));
        invoice.setIssuedDate(LocalDate.of(2026, 12, 31));
        return invoice;
    }

    private BpPayment bp(Long id, String status, String amount) {
        BpPayment bp = new BpPayment();
        bp.setId(id);
        bp.setWorkRecordId(60L);
        bp.setBpCompanyId(9L);
        bp.setPayeeCompanyName("BP会社");
        bp.setStatus(status);
        bp.setAmount(new BigDecimal(amount));
        return bp;
    }

    private ExpenseRequest expense(Long id, String status, String amount) {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(id);
        expense.setEngineerId(20L);
        expense.setExpenseDate(LocalDate.of(2026, 12, 20));
        expense.setCategory("交通費");
        expense.setStatus(status);
        expense.setAmount(new BigDecimal(amount));
        return expense;
    }
}
