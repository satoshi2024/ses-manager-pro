package com.ses.controller.api.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.BpCapWarningView;
import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseAccountingConfirmRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseCategorySaveRequest;
import com.ses.dto.gl.GlAutoPostingDtos.FreeeSalesDateDiffView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRequestView;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.PostingRuleView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.WorkRecord;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlExpenseCategory;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlExpenseCategoryMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.gl.GlBpTaxCalculator;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlExpenseTaxResolver;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlRevenueDateResolver;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 自動仕訳・仕訳規則・過去分一括作成・BP税確認・経費種別マスタ API（#1570 / #1571 / #1572）。 */
@RestController
@RequestMapping("/api/general-ledger")
@RequiredArgsConstructor
public class GlAutoPostingApiController {

    private final GlAutoPostingService autoPostingService;
    private final GlScopeService scopeService;
    private final GlFoundationService foundationService;
    private final GlEntryService entryService;
    private final GlRevenueDateResolver revenueDateResolver;
    private final GlEntryMapper entryMapper;
    private final GlSettingMapper settingMapper;
    private final GlPeriodMapper periodMapper;
    private final GlExpenseCategoryMapper expenseCategoryMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ContractMapper contractMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final EngineerMapper engineerMapper;
    private final IssuerBankAccountMapper bankAccountMapper;
    private final Clock clock;

    @GetMapping("/posting-rules")
    public ApiResult<List<PostingRuleView>> listRules(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(autoPostingService.listPostingRules(legalEntityId));
    }

    @PutMapping("/posting-rules/{ruleCode}")
    public ApiResult<PostingRuleView> updateRule(@PathVariable String ruleCode,
                                                 @Valid @RequestBody PostingRuleUpdateRequest request) {
        return ApiResult.success(autoPostingService.updatePostingRule(ruleCode, request));
    }

    @GetMapping("/auto-posting/requests")
    public ApiResult<List<PostingRequestView>> listRequests(@RequestParam(required = false) Long legalEntityId,
                                                            @RequestParam(defaultValue = "100") int limit) {
        return ApiResult.success(autoPostingService.listRecentRequests(legalEntityId, limit));
    }

    @PostMapping("/auto-posting/requests/{id}/retry")
    public ApiResult<PostingRequestView> retryRequest(@PathVariable Long id) {
        return ApiResult.success(autoPostingService.retryRequest(id));
    }

    @PostMapping("/auto-posting/pending/{id}/retry")
    public ApiResult<PostingRequestView> retryPending(@PathVariable Long id) {
        return ApiResult.success(autoPostingService.retryPendingItem(id));
    }

    @PostMapping("/auto-posting/backfill")
    public ApiResult<BackfillResult> backfill(
            @RequestParam Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {
        return ApiResult.success(autoPostingService.backfill(legalEntityId, fromDate, toDate));
    }

    @GetMapping("/auto-posting/freee-date-diffs")
    public ApiResult<List<FreeeSalesDateDiffView>> freeeDateDiffs(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(autoPostingService.findFreeeSalesDateDiffs(legalEntityId));
    }

    /** 請求書に紐づく確定仕訳一覧（請求書画面からの逆リンク用、#1568 / #1570）。 */
    @GetMapping("/entries/by-invoice/{invoiceId}")
    public ApiResult<List<EntryView>> entriesByInvoice(@PathVariable Long invoiceId,
                                                       @RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, entityId)
                .and(w -> w.and(a -> a.in(GlEntry::getSourceType, "INVOICE", "INVOICE_PAYMENT", "INVOICE_RETURN")
                                .eq(GlEntry::getSourceId, invoiceId))
                        .or(b -> b.eq(GlEntry::getSourceType, "INVOICE_RETURN")
                                .eq(GlEntry::getSourceEvent, "RETURN:" + invoiceId)))
                .orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber));
        return ApiResult.success(entries.stream().map(e -> entryService.getEntry(e.getId())).toList());
    }

    @GetMapping("/bank-accounts")
    public ApiResult<List<IssuerBankAccount>> bankAccounts(@RequestParam(required = false) Long legalEntityId) {
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return ApiResult.success(bankAccountMapper.selectList(new LambdaQueryWrapper<IssuerBankAccount>()
                .eq(IssuerBankAccount::getLegalEntityId, entityId)
                .orderByDesc(IssuerBankAccount::getDefaultFlag)
                .orderByAsc(IssuerBankAccount::getSortOrder)
                .orderByAsc(IssuerBankAccount::getId)));
    }

    /** BP支払の税額・登録状況・自社支払フラグ・支払口座/手数料を確定更新し、自動仕訳を再作成する（#1571）。 */
    @PutMapping("/bp-payments/{id}/tax")
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<BpPayment> updateBpPaymentTax(@PathVariable Long id,
                                                   @RequestBody BpPaymentTaxUpdateRequest req) {
        String tenantId = scopeService.requireTenantId();
        BpPayment bp = bpPaymentMapper.selectByIdForUpdate(id);
        if (bp == null) {
            throw BusinessException.of(404, "error.bpPayment.notFound");
        }
        WorkRecord wr = bp.getWorkRecordId() == null ? null : workRecordMapper.selectByIdForTenant(bp.getWorkRecordId(), tenantId);
        Contract c = (wr == null || wr.getContractId() == null) ? null : contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
        Long entityId = scopeService.requireLegalEntityAccess(c == null ? null : c.getLegalEntityId());

        LocalDate serviceEndDate = req.getServiceEndDate() != null ? req.getServiceEndDate()
                : (bp.getServiceEndDate() != null ? bp.getServiceEndDate()
                : revenueDateResolver.resolveFromWorkRecord(bp.getWorkRecordId(), tenantId));
        if (serviceEndDate == null) {
            throw BusinessException.of(400, "error.gl.bp.serviceEndDateRequired");
        }
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, serviceEndDate);
        if (setting == null) {
            setting = settingMapper.selectLatest(tenantId, entityId);
        }
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting == null ? null : setting.getTaxRoundingMode());

        BigDecimal base = bp.getAmount() == null ? BigDecimal.ZERO : bp.getAmount();
        BigDecimal rate = req.getTaxRate() != null ? req.getTaxRate() : new BigDecimal("0.1000");
        BigDecimal taxAmt = req.getTaxAmount() != null
                ? req.getTaxAmount().setScale(0, mode)
                : base.multiply(rate).setScale(0, mode);
        BigDecimal gross = base.add(taxAmt);

        BpCompany company = bp.getBpCompanyId() == null ? null : bpCompanyMapper.selectById(bp.getBpCompanyId());
        boolean registered = GlBpTaxCalculator.isInvoiceRegisteredAsOf(company, serviceEndDate);
        BigDecimal deductibleRatio = BigDecimal.ONE;
        if (taxAmt.signum() > 0 && !registered) {
            GlTaxCode tc = foundationService.resolveTaxCode(tenantId, "PUR_10_NO_INV", serviceEndDate);
            deductibleRatio = tc.getDeductibleRatio();
        }
        int companyBears = req.getCompanyBearsPayment() != null
                ? (Boolean.TRUE.equals(req.getCompanyBearsPayment()) ? 1 : 0)
                : (bp.getCompanyBearsPaymentFlag() != null ? bp.getCompanyBearsPaymentFlag() : 1);
        BigDecimal fee = req.getBankTransferFee() != null ? req.getBankTransferFee().setScale(0, RoundingMode.DOWN)
                : (bp.getBankTransferFee() != null ? bp.getBankTransferFee() : BigDecimal.ZERO);

        bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                .eq("id", id)
                .set("tax_rate", rate)
                .set("tax_amount", taxAmt)
                .set("tax_inclusive_amount", gross)
                .set("tax_confirmed_flag", 1)
                .set("tax_amount_from_invoice", Boolean.TRUE.equals(req.getTaxAmountFromInvoice()) ? 1 : 0)
                .set("service_end_date", serviceEndDate)
                .set("invoice_reg_no_snapshot", company == null ? null : company.getInvoiceRegistrationNumber())
                .set("invoice_registered_flag", registered ? 1 : 0)
                .set("deductible_ratio", deductibleRatio)
                .set("transitional_measure_flag", (!registered && taxAmt.signum() > 0) ? 1 : 0)
                .set("company_bears_payment_flag", companyBears)
                .set("paid_bank_account_id", req.getPaidBankAccountId())
                .set("bank_transfer_fee", fee)
                .setSql("version = version + 1"));

        if (companyBears == 1) {
            autoPostingService.enqueue(tenantId, entityId, GlAutoPostingService.SRC_BP_PAYMENT, id,
                    GlAutoPostingService.EVT_BP_ACCRUAL_CANCELLED, serviceEndDate, null, scopeService.currentUserId());
            autoPostingService.enqueue(tenantId, entityId, GlAutoPostingService.SRC_BP_PAYMENT, id,
                    GlAutoPostingService.EVT_BP_ACCRUED, serviceEndDate, null, scopeService.currentUserId());
        } else {
            autoPostingService.enqueue(tenantId, entityId, GlAutoPostingService.SRC_BP_PAYMENT, id,
                    GlAutoPostingService.EVT_BP_ACCRUAL_CANCELLED, serviceEndDate, null, scopeService.currentUserId());
        }
        return ApiResult.success(bpPaymentMapper.selectById(id));
    }

    /** 登録なしBPごとの年間税込仕入上限（1億円、80%警告）確認API（#1571）。 */
    @GetMapping("/bp-payments/cap-warnings")
    public ApiResult<List<BpCapWarningView>> bpCapWarnings(@RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LocalDate today = LocalDate.now(clock);
        GlPeriod period = periodMapper.selectByDate(tenantId, entityId, today);
        if (period == null) {
            return ApiResult.success(List.of());
        }
        BigDecimal cap = GlBpTaxCalculator.annualTransitionalCap(period.getStartDate());
        BigDecimal threshold = GlBpTaxCalculator.warningThreshold(period.getStartDate());

        List<BpPayment> rows = bpPaymentMapper.selectList(new LambdaQueryWrapper<BpPayment>()
                .eq(BpPayment::getDeletedFlag, 0)
                .eq(BpPayment::getInvoiceRegisteredFlag, 0)
                .eq(BpPayment::getCompanyBearsPaymentFlag, 1)
                .ge(BpPayment::getServiceEndDate, period.getStartDate())
                .le(BpPayment::getServiceEndDate, period.getEndDate()));
        Map<Long, BigDecimal> sums = new LinkedHashMap<>();
        Map<Long, String> names = new LinkedHashMap<>();
        for (BpPayment bp : rows) {
            if (bp.getBpCompanyId() == null) {
                continue;
            }
            WorkRecord wr = bp.getWorkRecordId() == null ? null : workRecordMapper.selectByIdForTenant(bp.getWorkRecordId(), tenantId);
            Contract c = (wr == null || wr.getContractId() == null) ? null : contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
            if (c == null || !Objects.equals(entityId, c.getLegalEntityId())) {
                continue;
            }
            BigDecimal gross = bp.getTaxInclusiveAmount() != null ? bp.getTaxInclusiveAmount() : BigDecimal.ZERO;
            sums.merge(bp.getBpCompanyId(), gross, BigDecimal::add);
            names.putIfAbsent(bp.getBpCompanyId(), bp.getBpCompanyNameSnapshot() != null
                    ? bp.getBpCompanyNameSnapshot() : bp.getPayeeCompanyName());
        }
        List<BpCapWarningView> result = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> e : sums.entrySet()) {
            BigDecimal total = e.getValue();
            BigDecimal pct = cap.signum() == 0 ? BigDecimal.ZERO
                    : total.multiply(new BigDecimal("100")).divide(cap, 1, RoundingMode.HALF_UP);
            BpCapWarningView v = new BpCapWarningView();
            v.setBpCompanyId(e.getKey());
            v.setBpCompanyName(names.get(e.getKey()));
            v.setPeriodName(period.getName());
            v.setPeriodStart(period.getStartDate());
            v.setPeriodEnd(period.getEndDate());
            v.setCumulativeGrossAmount(total);
            v.setCapAmount(cap);
            v.setWarningThreshold(threshold);
            v.setUsagePercent(pct);
            v.setWarning(total.compareTo(threshold) >= 0);
            v.setExceeded(total.compareTo(cap) > 0);
            result.add(v);
        }
        result.sort(Comparator.comparing(BpCapWarningView::getCumulativeGrossAmount).reversed());
        return ApiResult.success(result);
    }

    /** 経費種別と勘定科目の対応マスタ一覧（#1572）。 */
    @GetMapping("/expense-categories")
    public ApiResult<List<GlExpenseCategory>> listExpenseCategories(@RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlExpenseCategory> rows = expenseCategoryMapper.selectEffectiveForEntity(tenantId, entityId);
        Map<String, GlExpenseCategory> dedup = new LinkedHashMap<>();
        for (GlExpenseCategory r : rows) {
            dedup.putIfAbsent(r.getCategoryCode(), r);
        }
        return ApiResult.success(new ArrayList<>(dedup.values()));
    }

    @PostMapping("/expense-categories")
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<GlExpenseCategory> createExpenseCategory(@RequestBody ExpenseCategorySaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        if (req.getCategoryCode() == null || req.getCategoryCode().isBlank()
                || req.getAccountCode() == null || req.getAccountCode().isBlank()) {
            throw BusinessException.of(400, "error.common.invalidParameter");
        }
        GlExpenseCategory cat = new GlExpenseCategory();
        cat.setTenantId(tenantId);
        cat.setLegalEntityId(entityId);
        cat.setCategoryCode(req.getCategoryCode().trim());
        cat.setName(req.getName() == null || req.getName().isBlank() ? req.getCategoryCode().trim() : req.getName().trim());
        cat.setAccountCode(req.getAccountCode().trim());
        cat.setDefaultTaxCode(req.getDefaultTaxCode());
        cat.setDefaultLedgerOnlyReason(req.getDefaultLedgerOnlyReason());
        cat.setRequiresAccountSelection(req.getRequiresAccountSelection() == null ? 0 : req.getRequiresAccountSelection());
        cat.setSortOrder(req.getSortOrder() == null ? 100 : req.getSortOrder());
        cat.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
        expenseCategoryMapper.insert(cat);
        return ApiResult.success(cat);
    }

    /** 経費の会計情報（確定科目・税区分・税額・特例理由）を管理画面から確定更新する（#1572）。 */
    @PutMapping("/expenses/{id}/accounting")
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<ExpenseRequest> confirmExpenseAccounting(@PathVariable Long id,
                                                              @RequestBody ExpenseAccountingConfirmRequest req) {
        String tenantId = scopeService.requireTenantId();
        ExpenseRequest ex = expenseRequestMapper.selectByIdForUpdateForTenant(id, tenantId);
        if (ex == null) {
            throw BusinessException.of(404, "error.expense.notFound");
        }
        Engineer eng = engineerMapper.selectByIdForTenant(ex.getEngineerId(), tenantId);
        Long entityId = scopeService.requireLegalEntityAccess(eng == null ? null : eng.getLegalEntityId());

        expenseRequestMapper.update(null, new UpdateWrapper<ExpenseRequest>()
                .eq("id", id)
                .set("expense_account_code", blankToNull(req.getExpenseAccountCode()))
                .set("tax_code", blankToNull(req.getTaxCode()))
                .set("tax_amount", req.getTaxAmount())
                .set("ledger_only_reason", blankToNull(req.getLedgerOnlyReason()))
                .set(req.getCounterpartyName() != null, "counterparty_name", blankToNull(req.getCounterpartyName()))
                .set(req.getInvoiceRegNo() != null, "invoice_reg_no", blankToNull(req.getInvoiceRegNo()))
                .set(req.getHasInvoiceReg() != null, "has_invoice_reg", req.getHasInvoiceReg())
                .setSql("version = version + 1"));
        return ApiResult.success(expenseRequestMapper.selectByIdForTenant(id, tenantId));
    }

    private static String blankToNull(String v) {
        return (v == null || v.isBlank()) ? null : v.trim();
    }
}
