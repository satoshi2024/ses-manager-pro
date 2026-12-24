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
        assertThat(lines.get(1)).contains("INV-1").contains("1100000").contains("\"顧客,株式会社\"")
                .contains("accounting.csv.taxSales10");
        // 保存税率0.08は8%の税区分になる（10%に寄せない）
        assertThat(lines.get(2)).contains("INV-5").contains("accounting.csv.taxSales8");
        assertThat(lines.get(3)).contains("BP-6").contains("580000").contains("支払済")
                .contains("accounting.csv.taxPurchase10");
        assertThat(lines.get(4)).contains("EX-8").contains("12000").contains("要員 太郎");
        assertThat(csv).doesNotContain("INV-2").doesNotContain("INV-3").doesNotContain("INV-4")
                .doesNotContain("BP-7").doesNotContain("EX-9");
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
