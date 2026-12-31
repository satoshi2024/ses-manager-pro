package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.reconciliation.PendingDepositDto;
import com.ses.dto.reconciliation.ReconciliationApplyRequest;
import com.ses.dto.reconciliation.ReconciliationFetchRequest;
import com.ses.dto.reconciliation.ReconciliationFetchResultDto;
import com.ses.dto.reconciliation.ReconciliationInvoiceOptionDto;
import com.ses.service.billing.PaymentReconciliationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 入金消込の半自動化（FR-09）。管理者/マネージャーのみ到達可能（m_menu: reconciliation）。
 */
@RestController
@RequestMapping("/api/reconciliation")
@RequiredArgsConstructor
public class ReconciliationApiController {

    private final PaymentReconciliationService paymentReconciliationService;

    @PostMapping("/fetch")
    public ApiResult<ReconciliationFetchResultDto> fetch(
            @RequestBody(required = false) ReconciliationFetchRequest request) {
        java.time.LocalDate from = request != null ? request.getFrom() : null;
        java.time.LocalDate to = request != null ? request.getTo() : null;
        Long bankAccountId = request != null ? request.getBankAccountId() : null;
        return ApiResult.success(paymentReconciliationService.fetchAndReconcile(from, to, bankAccountId));
    }

    /** 口座選択肢（取込元 freee/CSV つき、#1573）。 */
    @GetMapping("/accounts")
    public ApiResult<java.util.List<com.ses.dto.reconciliation.DepositAccountOptionDto>> accounts() {
        return ApiResult.success(paymentReconciliationService.listDepositAccounts());
    }

    @GetMapping("/pending")
    public ApiResult<List<PendingDepositDto>> pending() {
        return ApiResult.success(paymentReconciliationService.listPending());
    }

    /** 手動消込の選択肢（未回収のみ・顧客名/残高付き）。 */
    @GetMapping("/invoice-options")
    public ApiResult<List<ReconciliationInvoiceOptionDto>> invoiceOptions() {
        return ApiResult.success(paymentReconciliationService.listInvoiceOptions());
    }

    @PostMapping("/{depositId}/apply")
    public ApiResult<?> apply(@PathVariable Long depositId, @RequestBody @Valid ReconciliationApplyRequest request) {
        paymentReconciliationService.apply(depositId, request.getInvoiceId(), request.getFee());
        return ApiResult.success(null);
    }
}
