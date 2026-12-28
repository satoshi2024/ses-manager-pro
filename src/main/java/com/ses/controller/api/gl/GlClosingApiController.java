package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthReopenRequest;
import com.ses.dto.gl.GlClosingDtos.MonthStatusView;
import com.ses.dto.gl.GlClosingDtos.PendingIgnoreRequest;
import com.ses.dto.gl.GlClosingDtos.PendingItemView;
import com.ses.dto.gl.GlClosingDtos.PeriodEventView;
import com.ses.dto.gl.GlClosingDtos.PeriodFinalizeRequest;
import com.ses.dto.gl.GlClosingDtos.PeriodReopenRequest;
import com.ses.dto.gl.GlClosingDtos.TaxFiledRequest;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodMonth;
import com.ses.service.gl.GlPeriodClosingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 会計月締め・期確定（AC-05 #1569）API。 */
@RestController
@RequestMapping("/api/general-ledger/closing")
@RequiredArgsConstructor
public class GlClosingApiController {

    private final GlPeriodClosingService closingService;

    @GetMapping("/month")
    public ApiResult<MonthStatusView> monthStatus(@RequestParam(required = false) Long legalEntityId,
                                                  @RequestParam String workMonth) {
        return ApiResult.success(closingService.getMonthStatus(legalEntityId, workMonth));
    }

    @GetMapping("/period-months")
    public ApiResult<List<MonthStatusView>> periodMonths(@RequestParam(required = false) Long legalEntityId,
                                                         @RequestParam Long periodId) {
        return ApiResult.success(closingService.listPeriodMonths(legalEntityId, periodId));
    }

    @PostMapping("/months/close")
    public ApiResult<GlPeriodMonth> closeMonth(@Valid @RequestBody MonthCloseRequest request) {
        return ApiResult.success(closingService.closeMonth(request));
    }

    @PostMapping("/months/reopen")
    public ApiResult<GlPeriodMonth> reopenMonth(@Valid @RequestBody MonthReopenRequest request) {
        return ApiResult.success(closingService.reopenMonth(request));
    }

    @PostMapping("/periods/{periodId}/finalize")
    public ApiResult<GlPeriod> finalizePeriod(@PathVariable Long periodId,
                                              @RequestBody(required = false) PeriodFinalizeRequest request) {
        return ApiResult.success(closingService.finalizePeriod(periodId,
                request == null ? null : request.getReason()));
    }

    @PostMapping("/periods/{periodId}/reopen")
    public ApiResult<GlPeriod> reopenPeriod(@PathVariable Long periodId,
                                            @Valid @RequestBody PeriodReopenRequest request) {
        return ApiResult.success(closingService.reopenPeriod(periodId, request.getReason()));
    }

    @PostMapping("/periods/{periodId}/tax-filed")
    public ApiResult<GlPeriod> recordTaxFiled(@PathVariable Long periodId,
                                              @Valid @RequestBody TaxFiledRequest request) {
        return ApiResult.success(closingService.recordTaxFiledDate(periodId, request.getTaxFiledDate(), request.getReason()));
    }

    @GetMapping("/events")
    public ApiResult<List<PeriodEventView>> listEvents(@RequestParam(required = false) Long legalEntityId,
                                                       @RequestParam(required = false) Long periodId) {
        return ApiResult.success(closingService.listEvents(legalEntityId, periodId));
    }

    @GetMapping("/pending")
    public ApiResult<List<PendingItemView>> listPending(@RequestParam(required = false) Long legalEntityId,
                                                        @RequestParam(required = false) String workMonth) {
        return ApiResult.success(closingService.listPendingItems(legalEntityId, workMonth));
    }

    @PostMapping("/pending/{id}/ignore")
    public ApiResult<PendingItemView> ignorePending(@PathVariable Long id,
                                                    @Valid @RequestBody PendingIgnoreRequest request) {
        return ApiResult.success(closingService.ignorePendingItem(id, request.getReason()));
    }
}
