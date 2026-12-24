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
 * 売上として取り込むと二重になるため除く。未送付の請求書も、まだ売上として確定して
 * いない（取消・訂正され得る）ため除く。経費は承認後（承認済・会計連携済・支払済）のみ。
 * BP支払は送信可能ステータス（未払・承認済・支払済）のみ。ステータス列を付けるので、
 * 取り込み側でさらに絞れる。</p>
 *
 * <p>税区分は実値を使う。売上は請求書に保存された適用税率（0.10形式）から決める。
 * BP支払・経費は行ごとの税率を持たないため、設定の標準税率
 * （{@code billing.tax-rate}、既定10%）を課税仕入の税率として出す。軽減税率・
 * 非課税の経費が混ざる場合は取り込み側で税区分を直すこと。</p>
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
    private final com.ses.service.SystemConfigService systemConfigService;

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
                .filter(inv -> !"未送付".equals(inv.getStatus()))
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
                    msg(locale, "accounting.csv.accountPurchase"), purchaseTaxLabel(locale),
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
                    msg(locale, "accounting.csv.accountExpense"), purchaseTaxLabel(locale),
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

    /** 保存税率は0.10形式（旧データの百分数10も許容）。未保存の旧請求書は従来どおり10%。 */
    private String salesTaxLabel(Locale locale, BigDecimal taxRate) {
        BigDecimal percent = taxPercent(taxRate);
        if (percent.compareTo(new BigDecimal("8")) == 0) {
            return msg(locale, "accounting.csv.taxSales8");
        }
        if (percent.signum() == 0) {
            return msg(locale, "accounting.csv.taxSales0");
        }
        if (percent.compareTo(BigDecimal.TEN) == 0) {
            return msg(locale, "accounting.csv.taxSales10");
        }
        return msg(locale, "accounting.csv.taxSalesRate", percent.stripTrailingZeros().toPlainString());
    }

    /** BP支払・経費は行別税率が無いため設定の標準税率を実値として出す（既定10%）。 */
    private String purchaseTaxLabel(Locale locale) {
        BigDecimal configured = systemConfigService == null ? null
                : systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        BigDecimal percent = taxPercent(configured);
        if (percent.compareTo(BigDecimal.TEN) == 0) {
            return msg(locale, "accounting.csv.taxPurchase10");
        }
        return msg(locale, "accounting.csv.taxPurchaseRate", percent.stripTrailingZeros().toPlainString());
    }

    private static BigDecimal taxPercent(BigDecimal taxRate) {
        if (taxRate == null) {
            return BigDecimal.TEN;
        }
        return taxRate.compareTo(BigDecimal.ONE) < 0
                ? taxRate.multiply(new BigDecimal("100")) : taxRate;
    }

    private String msg(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args.length == 0 ? null : args, key, locale);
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
