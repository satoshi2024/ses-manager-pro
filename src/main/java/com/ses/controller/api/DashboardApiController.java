package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.dashboard.ContractProfitDto;
import com.ses.dto.dashboard.DashboardSummaryDto;
import com.ses.dto.dashboard.UtilizationForecastDto;
import com.ses.service.DashboardService;
import com.ses.service.UtilizationForecastService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardApiController {

    private final DashboardService dashboardService;
    private final UtilizationForecastService utilizationForecastService;

    /** 原価閲覧（#626）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.AuthorizationService authorizationService;

    @GetMapping("/summary")
    public ApiResult<DashboardSummaryDto> getSummary(
            @RequestParam(required = false) Integer year) {
        return ApiResult.success(dashboardService.getSummary(year));
    }

    @GetMapping("/profit-analysis")
    public ApiResult<List<ContractProfitDto>> getProfitAnalysis(
            @RequestParam(required = false) String month,
            org.springframework.security.core.Authentication authentication) {
        List<ContractProfitDto> rows;
        if (month == null || month.isBlank()) {
            rows = dashboardService.getProfitAnalysis();
        } else {
            java.time.YearMonth targetMonth;
            try {
                targetMonth = java.time.YearMonth.parse(month.trim());
            } catch (java.time.format.DateTimeParseException e) {
                throw com.ses.common.exception.BusinessException.of(400, "error.dashboard.profitMonthInvalid");
            }
            rows = dashboardService.getProfitAnalysis(targetMonth);
        }
        // 契約一覧で伏せている原価を、利益分析から契約ごとに返さない（粗利も一緒に伏せる。#626）。
        if (!com.ses.service.security.ContractCostVisibility.canView(authorizationService, authentication)) {
            com.ses.service.security.ContractCostVisibility.maskProfitAnalysis(rows);
        }
        return ApiResult.success(rows);
    }

    @GetMapping("/utilization-forecast")
    public ApiResult<UtilizationForecastDto> getUtilizationForecast(
            @RequestParam(defaultValue = "3") int months) {
        return ApiResult.success(utilizationForecastService.getForecast(months));
    }
}
