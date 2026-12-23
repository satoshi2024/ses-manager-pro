package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.billing.CashFlowForecastDto;
import com.ses.service.billing.CashFlowForecastService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.YearMonth;

@RestController
@RequestMapping("/api/cashflow")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者','マネージャー')")
public class CashFlowApiController {

    private final CashFlowForecastService cashFlowForecastService;

    /** CSV見出しに使う（#1010）。未配線sliceでは日本語見出し。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    /** 出力の文言。画面の表示言語に依らず日本語に固定する（#1031）。 */
    private String message(String key, String japaneseDefault) {
        return messageSource == null ? japaneseDefault
                : messageSource.getMessage(key, null, japaneseDefault,
                        java.util.Locale.JAPANESE);
    }

    @GetMapping("/forecast")
    public ApiResult<CashFlowForecastDto> forecast(
            @RequestParam(required = false) String from,
            @RequestParam(defaultValue = "6") int months,
            @RequestParam(required = false) BigDecimal openingBalance) {
        
        months = Math.max(1, Math.min(months, 36));
        YearMonth fromMonth = from != null ? YearMonth.parse(from) : YearMonth.now();
        CashFlowForecastDto result = cashFlowForecastService.forecast(fromMonth, months, openingBalance);
        return ApiResult.success(result);
    }

    @GetMapping("/export")
    public void export(
            @RequestParam(required = false) String from,
            @RequestParam(defaultValue = "6") int months,
            @RequestParam(required = false) BigDecimal openingBalance,
            jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        
        months = Math.max(1, Math.min(months, 36));
        YearMonth fromMonth = from != null ? YearMonth.parse(from) : YearMonth.now();
        CashFlowForecastDto result = cashFlowForecastService.forecast(fromMonth, months, openingBalance);
        
        response.setContentType("text/csv; charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=\"cashflow_forecast.csv\"");
        
        java.io.PrintWriter writer = response.getWriter();
        // Add BOM for Excel
        writer.write('\uFEFF');
        com.ses.common.util.CsvUtils.appendLine(writer,
                message("dashboard.cashflow.csv.month", "年月"),
                message("dashboard.cashflow.inflow", "入金予定"),
                message("dashboard.cashflow.csv.bpPayment", "支払予定(BP)"),
                message("dashboard.cashflow.csv.payrollPayment", "支払予定(給与)"),
                message("dashboard.cashflow.csv.fixedPayment", "支払予定(固定費)"),
                message("dashboard.cashflow.csv.totalPayment", "支払予定(計)"),
                message("dashboard.cashflow.csv.netCash", "ネットキャッシュ"),
                message("dashboard.cashflow.balance", "残高見込み"));
        for (CashFlowForecastDto.CashFlowMonthDto m : result.getMonths()) {
            writer.printf("%s,%s,%s,%s,%s,%s,%s,%s\n",
                    m.getMonth(),
                    m.getInflow().toPlainString(),
                    m.getBpPaymentTotal().toPlainString(),
                    m.getPayrollTotal().toPlainString(),
                    m.getFixedCost().toPlainString(),
                    m.getOutflow().toPlainString(),
                    m.getNet().toPlainString(),
                    m.getBalance().toPlainString());
        }

        // 起点月の売上の集計基準突合（全社KPIとの照合用）を末尾に付記する。
        CashFlowForecastDto.ReconciliationDto rec = result.getReconciliation();
        if (rec != null) {
            writer.println();
            com.ses.common.util.CsvUtils.appendLine(writer,
                    message("dashboard.cashflow.csv.reconcileMonth", "集計基準突合(起点月)"),
                    rec.isScoped()
                            ? message("dashboard.cashflow.csv.scopedSales", "閲覧範囲KPI売上(税抜)")
                            : message("dashboard.cashflow.csv.companySales", "全社KPI売上(税抜)"),
                    message("dashboard.cashflow.csv.invoiced", "当月請求(税抜)"),
                    message("dashboard.cashflow.csv.difference", "差分"));
            writer.printf("%s,%s,%s,%s%n",
                    rec.getMonth(),
                    rec.getKpiSales().toPlainString(),
                    rec.getInvoicedSubtotal().toPlainString(),
                    rec.getDifference().toPlainString());
        }
        writer.flush();
    }
}
