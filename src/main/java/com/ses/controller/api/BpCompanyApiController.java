package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.bpcompany.BpBankAccountDto;
import com.ses.dto.bpcompany.BpCompanyDto;
import com.ses.dto.bpcompany.BpCompanySaveDto;
import com.ses.dto.bpcompany.BpDuplicateCandidateDto;
import com.ses.dto.bpcompany.BpTermsDto;
import com.ses.entity.BpCompany;
import com.ses.entity.BpTerms;
import com.ses.service.BpCompanyService;
import com.ses.service.BpComplianceService;
import com.ses.service.BpPriceNegotiationService;
import com.ses.service.BpRiskDashboardService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/bp-companies")
@RequiredArgsConstructor
public class BpCompanyApiController {

    private final BpCompanyService bpCompanyService;
    private final BpComplianceService bpComplianceService;
    private final BpPriceNegotiationService bpPriceNegotiationService;
    private final BpRiskDashboardService bpRiskDashboardService;

    @GetMapping
    public ApiResult<Page<BpCompanyDto>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String risk,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "20") long size) {
        if (risk != null && !risk.isBlank()) {
            // リスクの通知から開いた時は、件数の数え方と同じ条件に当たる会社だけを出す（#991）。
            return ApiResult.success(bpCompanyService.searchBpCompaniesByIds(
                    bpRiskDashboardService.getRiskCompanyIds(risk), page, size));
        }
        Page<BpCompanyDto> result = bpCompanyService.searchBpCompanies(keyword, entityType, status, page, size);
        return ApiResult.success(result);
    }

    @GetMapping("/autocomplete")
    public ApiResult<List<BpCompanyDto>> autocomplete(@RequestParam(required = false) String q) {
        // 取引停止 (SUSPENDED) 状態はSQLレベルで候補から自動除外される ("ACTIVE"限定)
        Page<BpCompanyDto> pageResult = bpCompanyService.searchBpCompanies(q, null, "ACTIVE", 1, 50);
        return ApiResult.success(pageResult.getRecords());
    }

    /** 重複候補の事前確認（#317）。警告用で、登録自体は拒否しない。 */
    @GetMapping("/duplicate-candidates")
    public ApiResult<List<BpDuplicateCandidateDto>> duplicateCandidates(
            @RequestParam(required = false) String legalName,
            @RequestParam(required = false) String corporateNumber,
            @RequestParam(required = false) String invoiceRegistrationNumber,
            @RequestParam(required = false) Long excludeId) {
        return ApiResult.success(bpCompanyService.findDuplicateCandidates(
                legalName, corporateNumber, invoiceRegistrationNumber, excludeId));
    }

    @GetMapping("/{id}")
    public ApiResult<BpCompanyDto> getDetail(@PathVariable Long id) {
        return ApiResult.success(bpCompanyService.getBpCompanyDetail(id));
    }

    @PostMapping
    public ApiResult<BpCompany> create(@jakarta.validation.Valid @RequestBody BpCompanySaveDto req) {
        BpCompany bpCompany = toEntity(req);
        bpCompany.setStatus("ACTIVE");
        bpCompany.setTenantId(1L);
        return ApiResult.success(bpCompanyService.createBpCompany(bpCompany));
    }

    @PutMapping("/{id}")
    public ApiResult<BpCompany> update(@PathVariable Long id, @jakarta.validation.Valid @RequestBody BpCompanySaveDto req) {
        BpCompany bpCompany = toEntity(req);
        bpCompany.setId(id);
        // 基本情報編集（#315）: 楽観ロック用 version と、明示クリア判定用の
        // 出現記録を渡す。以前は version を渡しておらず PUT が常に400だった。
        bpCompany.setVersion(req.getVersion());
        return ApiResult.success(bpCompanyService.updateBpCompany(bpCompany, req.getPresentAlwaysFields()));
    }

    private BpCompany toEntity(BpCompanySaveDto req) {
        return BpCompany.builder()
                .legalName(trim(req.getLegalName()))
                .nameKana(trimToNull(req.getNameKana()))
                .entityType(trim(req.getEntityType()))
                .corporateNumber(trimToNull(req.getCorporateNumber()))
                .invoiceRegistrationNumber(trimToNull(req.getInvoiceRegistrationNumber()))
                .invoiceRegDate(req.getInvoiceRegDate())
                .invoiceCancelDate(req.getInvoiceCancelDate())
                .capitalBand(trimToNull(req.getCapitalBand()))
                .employeeBand(trimToNull(req.getEmployeeBand()))
                .address(trimToNull(req.getAddress()))
                .representative(trimToNull(req.getRepresentative()))
                .primarySalesUserId(req.getPrimarySalesUserId())
                .basicContractName(trimToNull(req.getBasicContractName()))
                .basicContractDate(req.getBasicContractDate())
                .build();
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    @PutMapping("/{id}/compliance-applicability")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<Void> updateApplicability(
            @PathVariable Long id,
            @jakarta.validation.Valid @RequestBody ApplicabilityReq req) {
        requireAdmin();
        Long currentUserId = SecurityUtils.currentUserId();
        if (currentUserId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        bpCompanyService.updateComplianceApplicability(id, req.getApplicability(), req.getNote(), currentUserId);
        return ApiResult.success(null);
    }

    /** 取引の記録が無いBP会社を削除する（#1753）。記録がある会社は理由を返し、取引停止で残してもらう。 */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        requireAdmin();
        bpCompanyService.deleteUnreferenced(id);
        return ApiResult.success(true);
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<BpCompany> updateStatus(@PathVariable Long id, @RequestBody StatusUpdateReq req) {
        requireAdmin();
        BpCompany bpCompany = bpCompanyService.getById(id);
        if (bpCompany == null) {
            throw new BusinessException(404, "BP会社が見つかりません");
        }
        bpCompany.setStatus(req.getStatus());
        if ("SUSPENDED".equalsIgnoreCase(req.getStatus())) {
            bpCompany.setSuspensionReason(req.getReason() == null ? null : req.getReason().trim());
            bpCompany.setSuspensionStartDate(req.getStartDate());
            bpCompany.setSuspensionEndDate(req.getEndDate());
            bpCompany.setSuspensionApprovedBy(SecurityUtils.currentUserId());
        } else {
            bpCompany.setSuspensionReason(null);
            bpCompany.setSuspensionStartDate(null);
            bpCompany.setSuspensionEndDate(null);
            bpCompany.setSuspensionApprovedBy(null);
        }
        return ApiResult.success(bpCompanyService.updateBpCompany(bpCompany));
    }

    @PostMapping("/{id}/bank-accounts")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<BpBankAccountDto> addBankAccount(
            @PathVariable Long id,
            @jakarta.validation.Valid @RequestBody BankAccountReq req) {
        requireAdmin();
        BpBankAccountDto account = bpCompanyService.addBankAccount(
                id, req.getBankName(), req.getBranchName(), req.getAccountType(),
                req.getAccountNumber(), req.getAccountHolder(), req.getValidFrom(), req.getValidTo());
        return ApiResult.success(account);
    }

    @PutMapping("/{id}/bank-accounts/{accountId}/approval")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<Void> updateBankAccountApproval(
            @PathVariable Long id,
            @PathVariable Long accountId,
            @RequestBody BankAccountApprovalReq req) {
        requireAdmin();
        bpCompanyService.updateBankAccountApproval(accountId,
                Boolean.TRUE.equals(req.getApproved()) ? "APPROVED" : "REJECTED",
                SecurityUtils.currentUserId());
        return ApiResult.success(null);
    }

    @GetMapping("/{id}/bank-accounts")
    public ApiResult<List<BpBankAccountDto>> getBankAccounts(@PathVariable Long id) {
        return ApiResult.success(bpCompanyService.getBankAccounts(id));
    }

    @PostMapping("/{id}/terms")
    public ApiResult<BpTerms> addTerms(@PathVariable Long id, @RequestBody com.ses.dto.bpcompany.BpTermsSaveDto dto) {
        BpTerms terms = new BpTerms();
        terms.setEffectiveFrom(dto.getEffectiveFrom());
        terms.setEffectiveTo(dto.getEffectiveTo());
        if (dto.getClosingDay() != null) terms.setClosingDay(dto.getClosingDay());
        if (dto.getPaymentMonthOffset() != null) terms.setPaymentMonthOffset(dto.getPaymentMonthOffset());
        if (dto.getPaymentDay() != null) terms.setPaymentDay(dto.getPaymentDay());
        if (dto.getFeeBearer() != null) terms.setFeeBearer(dto.getFeeBearer());
        if (dto.getPaymentMethod() != null) terms.setPaymentMethod(dto.getPaymentMethod());
        terms.setFeeBearerExceptionReason(dto.getFeeBearerExceptionReason());
        if (dto.getMaxPaymentDays() != null) terms.setMaxPaymentDays(dto.getMaxPaymentDays());
        // feeBearerApprovedBy / feeBearerApprovedAt は入力 DTO から除外し、安全性を確保
        return ApiResult.success(bpCompanyService.addTerms(id, terms));
    }

    @GetMapping("/{id}/terms/active")
    public ApiResult<BpTermsDto> getActiveTerms(
            @PathVariable Long id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate targetDate) {
        LocalDate date = targetDate != null ? targetDate : LocalDate.now();
        return ApiResult.success(bpCompanyService.getActiveTermsAsOf(id, date));
    }

    @PostMapping("/{id}/compliance-check")
    public ApiResult<List<com.ses.dto.compliance.ProcurementComplianceFinding>> checkCompliance(
            @PathVariable Long id,
            @RequestBody com.ses.entity.Contract contract,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receiptDate) {
        return ApiResult.success(bpComplianceService.evaluateContractCompliance(id, contract, receiptDate));
    }

    /**
     * 価格協議の記録（#858 項目14）。協議日時・相手担当者・協議内容は必須で、
     * 会社範囲はサービス側で検証する。監査は ApiAuditFilter が記録する。
     */
    @PostMapping("/{id}/price-negotiations")
    public ApiResult<com.ses.entity.BpPriceNegotiation> requestNegotiation(
            @PathVariable Long id,
            @jakarta.validation.Valid @RequestBody PriceNegotiationReq req) {
        // 合意額は回答（respond）でのみ記録する。作成時に送られた agreedAmount（負数含む）を
        // 黙って捨てて200にせず、項目が分かる400で断る（#1445）。
        if (req.getAgreedAmount() != null) {
            throw BusinessException.of(400, "error.bpPriceNegotiation.validation.agreedAmountOnCreate");
        }
        return ApiResult.success(bpPriceNegotiationService.requestNegotiation(
                new com.ses.service.BpPriceNegotiationService.RequestCommand(
                        id, req.getRequestedAmount(), req.getSummary(), req.getDocumentId(),
                        req.getNegotiatedAt(), req.getCounterpartName(),
                        req.getCurrentAmount(), req.getContractId())));
    }

    /** 価格協議への回答・結果記録（#858 項目14）。協議内容は上書きせず結果として残す。 */
    @PostMapping("/{id}/price-negotiations/{negotiationId}/respond")
    public ApiResult<com.ses.entity.BpPriceNegotiation> respondNegotiation(
            @PathVariable Long id,
            @PathVariable Long negotiationId,
            @jakarta.validation.Valid @RequestBody PriceNegotiationRespondReq req) {
        return ApiResult.success(bpPriceNegotiationService.respondNegotiation(
                new com.ses.service.BpPriceNegotiationService.RespondCommand(
                        id, negotiationId, req.getStatus(), req.getAgreedAmount(),
                        req.getResultSummary())));
    }

    @GetMapping("/risk-summary")
    public ApiResult<com.ses.dto.bpcompany.BpRiskSummaryDto> getRiskSummary() {
        return ApiResult.success(bpRiskDashboardService.getRiskSummary());
    }

    @PostMapping("/generate-risk-notifications")
    @PreAuthorize("hasAnyRole('管理者')")
    public ApiResult<Integer> generateRiskNotifications() {
        requireAdmin();
        return ApiResult.success(bpRiskDashboardService.generateRiskNotifications());
    }

    @GetMapping("/{id}/price-negotiations")
    public ApiResult<List<com.ses.entity.BpPriceNegotiation>> getNegotiations(@PathVariable Long id) {
        return ApiResult.success(bpPriceNegotiationService.getNegotiationsByBpCompany(id));
    }

    @Data
    public static class ApplicabilityReq {
        // compliance_applicability VARCHAR(50)。超過・未知値は500/保存にせず項目別400にする（#1445）。
        @jakarta.validation.constraints.Size(max = 50, message = "error.bpCompany.validation.complianceApplicabilityTooLong")
        private String applicability;
        private String note;
    }

    @Data
    public static class StatusUpdateReq {
        private String status;
        private String reason;
        private LocalDate startDate;
        private LocalDate endDate;
    }

    @Data
    public static class BankAccountReq {
        // DB列長（t_bp_bank_account: bank_name/branch_name/account_holder VARCHAR(100)、
        // account_type VARCHAR(20)）を超える入力は500ではなく項目別400にする（#569）。
        @jakarta.validation.constraints.Size(max = 100, message = "error.bpCompany.bankAccount.bankNameTooLong")
        private String bankName;
        @jakarta.validation.constraints.Size(max = 100, message = "error.bpCompany.bankAccount.branchNameTooLong")
        private String branchName;
        @jakarta.validation.constraints.Size(max = 20, message = "error.bpCompany.bankAccount.accountTypeTooLong")
        private String accountType;
        @jakarta.validation.constraints.NotBlank(message = "error.bpCompany.bankAccount.accountNumberRequired")
        @jakarta.validation.constraints.Size(max = 100, message = "error.bpCompany.bankAccount.accountNumberTooLong")
        private String accountNumber;
        @jakarta.validation.constraints.Size(max = 100, message = "error.bpCompany.bankAccount.accountHolderTooLong")
        private String accountHolder;
        private LocalDate validFrom;
        private LocalDate validTo;
    }

    @Data
    public static class BankAccountApprovalReq {
        private Boolean approved;
    }

    @Data
    public static class PriceNegotiationReq {
        @jakarta.validation.constraints.NotNull(message = "error.bpPriceNegotiation.validation.requestedAmountRequired")
        @jakarta.validation.constraints.PositiveOrZero(message = "error.bpPriceNegotiation.amountInvalid")
        @jakarta.validation.constraints.Digits(integer = 13, fraction = 2, message = "error.bpPriceNegotiation.validation.amountDigits")
        private java.math.BigDecimal requestedAmount;
        @jakarta.validation.constraints.NotBlank(message = "error.bpPriceNegotiation.validation.summaryRequired")
        @jakarta.validation.constraints.Size(max = 2000, message = "error.bpPriceNegotiation.validation.summaryTooLong")
        private String summary;
        private Long documentId;
        /** 協議日時（未送信は記録時点） */
        private java.time.LocalDateTime negotiatedAt;
        @jakarta.validation.constraints.NotBlank(message = "error.bpPriceNegotiation.validation.counterpartRequired")
        @jakarta.validation.constraints.Size(max = 200, message = "error.bpPriceNegotiation.validation.counterpartTooLong")
        private String counterpartName;
        @jakarta.validation.constraints.PositiveOrZero(message = "error.bpPriceNegotiation.amountInvalid")
        @jakarta.validation.constraints.Digits(integer = 13, fraction = 2, message = "error.bpPriceNegotiation.validation.amountDigits")
        private java.math.BigDecimal currentAmount;
        private Long contractId;
        /** 作成時は受け付けない（回答時に記録する）。送られたら400にするためだけに受ける（#1445）。 */
        private java.math.BigDecimal agreedAmount;
    }

    @Data
    public static class PriceNegotiationRespondReq {
        /** RESPONDED / AGREED / REJECTED */
        @jakarta.validation.constraints.Size(max = 20, message = "error.bpPriceNegotiation.validation.statusTooLong")
        private String status;
        @jakarta.validation.constraints.PositiveOrZero(message = "error.bpPriceNegotiation.amountInvalid")
        @jakarta.validation.constraints.Digits(integer = 13, fraction = 2, message = "error.bpPriceNegotiation.validation.amountDigits")
        private java.math.BigDecimal agreedAmount;
        @jakarta.validation.constraints.Size(max = 2000, message = "error.bpPriceNegotiation.validation.summaryTooLong")
        private String resultSummary;
    }

    private void requireAdmin() {
        if (!"管理者".equals(SecurityUtils.currentRole())) {
            throw new BusinessException(403, "この操作は管理者のみ実行できます");
        }
    }
}
