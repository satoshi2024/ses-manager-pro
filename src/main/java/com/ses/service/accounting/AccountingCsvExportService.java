package com.ses.service.accounting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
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
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 対象月の請求・BP支払・経費を1ファイルの仕訳CSVにする（#1179）。
 * freeeを使わない会社が会計ソフトへ取り込むための経路で、画面の「CSV連携」はこれを指す。
 *
 * <p>母集団は月次照合の内部母集団に揃える。返還請求書（RETURN）と全額返還済みの原請求書は
 * 売上として取り込むと二重になるため除く。経費は承認後（承認済・会計連携済・支払済）のみ。
 * BP支払は送信可能ステータス（未払・承認済・支払済）のみ。ステータス列を付けるので、
 * 取り込み側でさらに絞れる。</p>
 */
@Service
@RequiredArgsConstructor
public class AccountingCsvExportService {

    private final InvoiceMapper invoiceMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final CustomerMapper customerMapper;
    private final EngineerMapper engineerMapper;
    private final MessageSource messageSource;

    private static final Set<String> BP_STATUSES = Set.of("未払", "承認済", "支払済", "CONFIRMED", "APPROVED", "PAID");
    private static final Set<String> EXPENSE_STATUSES = Set.of("承認済", "会計連携済", "支払済");

    /** 対象月（YYYY-MM）のCSV文字列（BOMは付けない。付与は応答側）。 */
    public String exportMonthCsv(String month) {
        YearMonth ym;
        try {
            ym = YearMonth.parse(month == null ? "" : month.trim());
        } catch (RuntimeException e) {
            throw BusinessException.of(400, "error.accounting.csvMonthInvalid");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Locale locale = LocaleContextHolder.getLocale();
        StringBuilder csv = new StringBuilder();
        CsvUtils.appendLine(csv,
                msg(locale, "accounting.csv.direction"), msg(locale, "accounting.csv.kind"),
                msg(locale, "accounting.csv.refNo"), msg(locale, "accounting.csv.issueDate"),
                msg(locale, "accounting.csv.dueDate"), msg(locale, "accounting.csv.partnerCode"),
                msg(locale, "accounting.csv.partnerName"), msg(locale, "accounting.csv.account"),
                msg(locale, "accounting.csv.tax"), msg(locale, "accounting.csv.amount"),
                msg(locale, "accounting.csv.status"), msg(locale, "accounting.csv.remarks"));

        appendSales(csv, locale, ym);
        appendPurchases(csv, locale, ym, tenantId);
        appendExpenses(csv, locale, ym, tenantId);
        return csv.toString();
    }

    private void appendSales(StringBuilder csv, Locale locale, YearMonth ym) {
        List<Invoice> invoices = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>()
                        .eq(Invoice::getBillingMonth, ym.toString())
                        .orderByAsc(Invoice::getId))
                .stream()
                .filter(inv -> !"RETURN".equals(inv.getInvoiceType()))
                .filter(inv -> !"返還済".equals(inv.getStatus()))
                .toList();
        Map<Long, Customer> customers = loadByIds(
                invoices.stream().map(Invoice::getCustomerId).filter(Objects::nonNull).distinct().toList(),
                customerMapper::selectBatchIds, Customer::getId);
        for (Invoice inv : invoices) {
            Customer cust = inv.getCustomerId() != null ? customers.get(inv.getCustomerId()) : null;
            CsvUtils.appendLine(csv,
                    msg(locale, "accounting.csv.income"), msg(locale, "accounting.csv.kindSales"),
                    nullToEmpty(inv.getInvoiceNo()),
                    date(inv.getIssuedDate() != null ? inv.getIssuedDate() : ym.atEndOfMonth()),
                    date(inv.getDueDate()),
                    inv.getCustomerId() != null ? "CUST-" + inv.getCustomerId() : "",
                    cust != null ? nullToEmpty(cust.getCompanyName()) : "",
                    msg(locale, "accounting.csv.accountSales"), salesTaxLabel(locale, inv.getTaxRate()),
                    amount(inv.getTotal()), nullToEmpty(inv.getStatus()), nullToEmpty(inv.getRemarks()));
        }
    }

    private void appendPurchases(StringBuilder csv, Locale locale, YearMonth ym, String tenantId) {
        List<WorkRecord> workRecords = workRecordMapper.selectByWorkMonthForTenant(ym.toString(), tenantId);
        List<Long> wrIds = workRecords.stream().map(WorkRecord::getId).toList();
        if (wrIds.isEmpty()) {
            return;
        }
        List<BpPayment> payments = bpPaymentMapper.selectList(new LambdaQueryWrapper<BpPayment>()
                        .in(BpPayment::getWorkRecordId, wrIds)
                        .orderByAsc(BpPayment::getId))
                .stream()
                .filter(bp -> bp.getStatus() == null || BP_STATUSES.contains(bp.getStatus()))
                .toList();
        for (BpPayment bp : payments) {
            CsvUtils.appendLine(csv,
                    msg(locale, "accounting.csv.expense"), msg(locale, "accounting.csv.kindPurchase"),
                    "BP-" + bp.getId(), date(ym.atEndOfMonth()), date(ym.atEndOfMonth().plusMonths(1)),
                    bp.getBpCompanyId() != null ? "BP-" + bp.getBpCompanyId() : "",
                    nullToEmpty(bp.getPayeeCompanyName() != null
                            ? bp.getPayeeCompanyName() : bp.getBpCompanyNameSnapshot()),
                    msg(locale, "accounting.csv.accountPurchase"), msg(locale, "accounting.csv.taxPurchase10"),
                    amount(bp.getAmount()), nullToEmpty(bp.getStatus()), nullToEmpty(bp.getRemarks()));
        }
    }

    private void appendExpenses(StringBuilder csv, Locale locale, YearMonth ym, String tenantId) {
        List<ExpenseRequest> expenses = expenseRequestMapper
                .selectForReconciliationByTenant(ym.atDay(1), ym.atEndOfMonth(), tenantId)
                .stream()
                .filter(exp -> EXPENSE_STATUSES.contains(exp.getStatus()))
                .toList();
        Map<Long, Engineer> engineers = loadByIds(
                expenses.stream().map(ExpenseRequest::getEngineerId).filter(Objects::nonNull).distinct().toList(),
                ids -> engineerMapper.selectBatchIds(ids), Engineer::getId);
        for (ExpenseRequest exp : expenses) {
            Engineer eng = exp.getEngineerId() != null ? engineers.get(exp.getEngineerId()) : null;
            CsvUtils.appendLine(csv,
                    msg(locale, "accounting.csv.expense"), msg(locale, "accounting.csv.kindExpense"),
                    exp.getExpenseNo() != null ? exp.getExpenseNo() : "EX-" + exp.getId(),
                    date(exp.getExpenseDate()), "",
                    exp.getEngineerId() != null ? "ENG-" + exp.getEngineerId() : "",
                    eng != null ? nullToEmpty(eng.getFullName()) : "",
                    msg(locale, "accounting.csv.accountExpense"), msg(locale, "accounting.csv.taxPurchase10"),
                    amount(exp.getAmount()), nullToEmpty(exp.getStatus()),
                    nullToEmpty(exp.getDescription() != null ? exp.getDescription() : exp.getCategory()));
        }
    }

    private <T> Map<Long, T> loadByIds(List<Long> ids, Function<List<Long>, List<T>> loader,
                                       Function<T, Long> idOf) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return loader.apply(ids).stream().collect(Collectors.toMap(idOf, Function.identity(), (a, b) -> a));
    }

    private String salesTaxLabel(Locale locale, BigDecimal taxRate) {
        if (taxRate != null && taxRate.compareTo(new BigDecimal("8")) == 0) {
            return msg(locale, "accounting.csv.taxSales8");
        }
        if (taxRate != null && taxRate.signum() == 0) {
            return msg(locale, "accounting.csv.taxSales0");
        }
        return msg(locale, "accounting.csv.taxSales10");
    }

    private String msg(Locale locale, String key) {
        return messageSource.getMessage(key, null, key, locale);
    }

    private static String date(LocalDate date) {
        return date != null ? date.toString() : "";
    }

    private static String amount(BigDecimal amount) {
        return amount != null ? amount.toPlainString() : "0";
    }

    private static String nullToEmpty(String value) {
        return value != null ? value : "";
    }
}
