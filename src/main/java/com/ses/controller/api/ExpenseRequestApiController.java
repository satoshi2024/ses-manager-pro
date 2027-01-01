package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.service.expense.ExpenseRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import com.ses.common.exception.BusinessException;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * 経費管理API（管理者=全件、マネージャー=組織scope配下。営業・HRは不可視）。
 * menu付与（expenseManagement）に加えて@PreAuthorizeで二重に境界を張る（design §6.2決定表）。
 */
@RestController
@RequestMapping("/api/expense-requests")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('管理者','マネージャー')")
public class ExpenseRequestApiController {

    private final ExpenseRequestService expenseRequestService;

    @GetMapping
    public ApiResult<Page<ExpenseRequestService.ExpenseRequestDto>> list(
            @RequestParam(required = false) String engineerName,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResult.success(
                expenseRequestService.pageManagement(engineerName, status, current, size));
    }

    @GetMapping("/{id}")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> detail(@PathVariable Long id) {
        return ApiResult.success(expenseRequestService.detailManagement(id));
    }

    /** 代行申請の下書き作成（#1757）。管理者・HRのみ（serviceで法人scopeも検証）。 */
    @PostMapping("/proxy")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> createDraftOnBehalf(
            @RequestBody ProxyDraftRequest request) {
        return ApiResult.success(expenseRequestService.createDraftOnBehalf(
                request.getEngineerId(), request.toCommand()));
    }

    /** 自分が代行した下書きの一覧（#1757中1）。再読み込み後も再開できるよう返す。 */
    @GetMapping("/proxy/drafts")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<java.util.List<ExpenseRequestService.ExpenseRequestDto>> myProxyDrafts() {
        return ApiResult.success(expenseRequestService.listMyProxyDrafts());
    }

    /**
     * 自分が代行した下書き・差戻し・却下・取下げの一覧（PR #1785 再レビュー中2）。
     * 代行者本人が画面から直して再申請するための入口。
     */
    @GetMapping("/proxy/applications")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<java.util.List<ExpenseRequestService.ExpenseRequestDto>> myProxyApplications() {
        return ApiResult.success(expenseRequestService.listMyProxyApplications());
    }

    /** 代行下書きへの領収書添付（#1757）。代行者本人だけが行える。 */
    @PostMapping("/{id}/proxy-receipt")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> attachReceiptOnBehalf(
            @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.file.empty");
        }
        try (java.io.InputStream stream = file.getInputStream()) {
            return ApiResult.success(expenseRequestService.attachReceiptOnBehalf(
                    id, file.getOriginalFilename(), file.getContentType(), stream));
        } catch (java.io.IOException e) {
            throw BusinessException.of(400, "error.file.readFailed");
        }
    }

    /** 代行下書きの提出（#1757）。代行者本人だけが提出でき、自己承認は禁止される。 */
    @PostMapping("/{id}/proxy-submit")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> submitOnBehalf(@PathVariable Long id) {
        return ApiResult.success(expenseRequestService.submitOnBehalf(id));
    }

    /** 代行した経費の修正（PR #1785 review 高3）。代行者本人だけが行える。 */
    @PutMapping("/{id}/proxy")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> updateDraftOnBehalf(
            @PathVariable Long id, @RequestBody ProxyDraftRequest request) {
        return ApiResult.success(expenseRequestService.updateDraftOnBehalf(id, request.getEngineerId(), request.toCommand()));
    }

    /** 代行した経費の取下げ（PR #1785 review 高3）。代行者本人だけが行える。 */
    @PostMapping("/{id}/proxy-withdraw")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> withdrawOnBehalf(
            @PathVariable Long id, @RequestBody(required = false) WithdrawRequest request) {
        return ApiResult.success(expenseRequestService.withdrawOnBehalf(id,
                request == null ? null : request.getComment()));
    }

    /** 代行した経費の差戻し再申請（PR #1785 review 高3）。代行者本人だけが行える。 */
    @PostMapping("/{id}/proxy-resubmit")
    @PreAuthorize("hasAnyRole('管理者','HR')")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> resubmitOnBehalf(@PathVariable Long id) {
        return ApiResult.success(expenseRequestService.resubmitOnBehalf(id));
    }

    /** 取下げリクエスト（コメント任意）。 */
    public static class WithdrawRequest {
        private String comment;

        public String getComment() { return comment; }
        public void setComment(String comment) { this.comment = comment; }
    }

    @PostMapping("/{id}/mark-paid")
    public ApiResult<ExpenseRequestService.ExpenseRequestDto> markPaid(
            @PathVariable Long id,
            @RequestBody(required = false) MarkPaidRequest request) {
        return ApiResult.success(expenseRequestService.markPaid(id,
                request == null ? null : request.getPaidDate(),
                request == null ? null : request.getBankAccountId()));
    }

    /** 代行申請の下書き作成リクエスト（#1757）。対象要員と経費内容を持つ。 */
    public static class ProxyDraftRequest {
        private Long engineerId;
        private LocalDate expenseDate;
        private String category;
        private java.math.BigDecimal amount;
        private Long customerId;
        private Long projectId;
        private String description;
        private String counterpartyName;
        private String invoiceRegNo;
        private Integer hasInvoiceReg;
        private String ledgerOnlyReason;

        ExpenseRequestService.ExpenseDraftCommand toCommand() {
            return new ExpenseRequestService.ExpenseDraftCommand(
                    expenseDate, category, amount, customerId, projectId, description,
                    counterpartyName, invoiceRegNo, hasInvoiceReg, ledgerOnlyReason);
        }

        public Long getEngineerId() { return engineerId; }
        public void setEngineerId(Long engineerId) { this.engineerId = engineerId; }
        public LocalDate getExpenseDate() { return expenseDate; }
        public void setExpenseDate(LocalDate expenseDate) { this.expenseDate = expenseDate; }
        public String getCategory() { return category; }
        public void setCategory(String category) { this.category = category; }
        public java.math.BigDecimal getAmount() { return amount; }
        public void setAmount(java.math.BigDecimal amount) { this.amount = amount; }
        public Long getCustomerId() { return customerId; }
        public void setCustomerId(Long customerId) { this.customerId = customerId; }
        public Long getProjectId() { return projectId; }
        public void setProjectId(Long projectId) { this.projectId = projectId; }
        public String getDescription() { return description; }
        public void setDescription(String description) { this.description = description; }
        public String getCounterpartyName() { return counterpartyName; }
        public void setCounterpartyName(String counterpartyName) { this.counterpartyName = counterpartyName; }
        public String getInvoiceRegNo() { return invoiceRegNo; }
        public void setInvoiceRegNo(String invoiceRegNo) { this.invoiceRegNo = invoiceRegNo; }
        public Integer getHasInvoiceReg() { return hasInvoiceReg; }
        public void setHasInvoiceReg(Integer hasInvoiceReg) { this.hasInvoiceReg = hasInvoiceReg; }
        public String getLedgerOnlyReason() { return ledgerOnlyReason; }
        public void setLedgerOnlyReason(String ledgerOnlyReason) { this.ledgerOnlyReason = ledgerOnlyReason; }
    }

    /** 支払済登録リクエスト（任意。#1572）。 */
    public static class MarkPaidRequest {
        private LocalDate paidDate;
        private Long bankAccountId;

        public LocalDate getPaidDate() { return paidDate; }
        public void setPaidDate(LocalDate paidDate) { this.paidDate = paidDate; }
        public Long getBankAccountId() { return bankAccountId; }
        public void setBankAccountId(Long bankAccountId) { this.bankAccountId = bankAccountId; }
    }
}
