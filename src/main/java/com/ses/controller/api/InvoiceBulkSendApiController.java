package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.invoice.InvoiceBulkSendDtos;
import com.ses.service.invoice.InvoiceBulkSendService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Objects;

/**
 * 請求書の一括送付（#1867）。1枚ずつの送付（{@code PUT /api/invoices/{id}/status}）と同じ権限になるよう、
 * 同じ path の下に置き、申請は PUT にする。
 */
@RestController
@RequestMapping("/api/invoices/bulk-send")
@RequiredArgsConstructor
public class InvoiceBulkSendApiController {

    private final InvoiceBulkSendService bulkSendService;

    /** 送付の前の確認。何も変えない。 */
    @GetMapping("/preview")
    public ApiResult<List<InvoiceBulkSendDtos.PreviewRow>> preview(@RequestParam List<Long> invoiceIds) {
        if (invoiceIds.isEmpty() || invoiceIds.stream().anyMatch(Objects::isNull)) {
            throw BusinessException.of(400, "error.invoice.bulkSend.noTarget");
        }
        if (invoiceIds.size() > InvoiceBulkSendDtos.MAX_INVOICES) {
            throw BusinessException.of(400, "error.invoice.bulkSend.tooMany");
        }
        return ApiResult.success(bulkSendService.preview(invoiceIds));
    }

    /** 選んだ請求書の送付を、1枚ずつ申請する。 */
    @PutMapping
    public ApiResult<List<InvoiceBulkSendDtos.ResultRow>> send(
            @RequestBody @Valid InvoiceBulkSendDtos.SendRequest request) {
        return ApiResult.success(bulkSendService.send(request.getInvoices()));
    }
}
