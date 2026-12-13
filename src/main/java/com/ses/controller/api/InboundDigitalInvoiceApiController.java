package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.common.util.CorrelationContext;
import com.ses.common.util.LogRedaction;
import com.ses.dto.invoice.InboundPurchaseRequest;
import com.ses.entity.DigitalInvoice;
import com.ses.service.DigitalInvoiceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequestMapping("/api/inbound-invoices")
@RequiredArgsConstructor
public class InboundDigitalInvoiceApiController {

    private final DigitalInvoiceService digitalInvoiceService;

    @GetMapping
    @PreAuthorize("hasAnyRole('管理者', 'マネージャー')")
    public ApiResult<Page<DigitalInvoice>> listInboundInvoices(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String status) {

        try {
            Page<DigitalInvoice> page = digitalInvoiceService.searchInboundInvoices(current, size, status);
            return ApiResult.success(page);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            CorrelationContext.put(CorrelationContext.ERROR_CODE, "INBOUND_LIST_FAILED");
            CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
            log.warn("受信電子請求書一覧の取得に失敗: errorCode={} exceptionClass={} detail={}",
                    "INBOUND_LIST_FAILED", LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
            return ApiResult.error("error.invoice.inboundListFailed");
        }
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('管理者', 'マネージャー')")
    public ApiResult<com.ses.dto.invoice.InboundInvoiceDetailDto> inboundDetail(@PathVariable Long id) {
        CorrelationContext.put(CorrelationContext.DIGITAL_INVOICE_ID, id);
        try {
            return ApiResult.success(digitalInvoiceService.getInboundDetail(id));
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            CorrelationContext.put(CorrelationContext.ERROR_CODE, "INBOUND_DETAIL_FAILED");
            CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
            log.warn("受信電子請求書詳細の取得に失敗: digitalInvoiceId={} errorCode={} exceptionClass={} detail={}",
                    id, "INBOUND_DETAIL_FAILED", LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
            return ApiResult.error("error.invoice.inboundDetailFailed");
        }
    }

    @PostMapping("/{id}/review")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<InboundPurchaseRequest> reviewInvoice(@PathVariable Long id, @RequestParam String action) {
        CorrelationContext.put(CorrelationContext.DIGITAL_INVOICE_ID, id);
        try {
            digitalInvoiceService.assertInboundAccessAllowed(id);
            if ("ACCEPT".equalsIgnoreCase(action)) {
                InboundPurchaseRequest request = digitalInvoiceService.acceptInboundReview(id);
                return ApiResult.success(request);
            }
            if ("REJECT".equalsIgnoreCase(action)) {
                digitalInvoiceService.rejectInboundReview(id);
                return ApiResult.success(null);
            }
            return ApiResult.error("error.invoice.rejectFailed");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            String code = "ACCEPT".equalsIgnoreCase(action) ? "ACCEPT_FAILED" : "REJECT_FAILED";
            String key = "ACCEPT".equalsIgnoreCase(action) ? "error.invoice.acceptFailed" : "error.invoice.rejectFailed";
            CorrelationContext.put(CorrelationContext.ERROR_CODE, code);
            CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
            log.warn("受信電子請求書レビューに失敗: digitalInvoiceId={} errorCode={} exceptionClass={} detail={}",
                    id, code, LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e));
            return ApiResult.error(key);
        }
    }
}
