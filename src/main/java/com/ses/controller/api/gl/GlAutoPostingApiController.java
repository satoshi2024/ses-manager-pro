package com.ses.controller.api.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.IssuerBankAccount;
import com.ses.entity.WorkRecord;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlExpenseCategory;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.IssuerBankAccountMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlExpenseCategoryMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.gl.GlBpTaxCalculator;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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
    private final GlEntryService entryService;
    private final GlEntryMapper entryMapper;
    private final GlPeriodMapper periodMapper;
    private final GlExpenseCategoryMapper expenseCategoryMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ContractMapper contractMapper;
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

    /**
     * 逆リンク用の法人範囲（#1660）。仕訳画面で選択中の法人と元データの法人が
     * 違うと開けないため、閲覧を許可された法人の中だけを横断して探す。
     * 許可法人が無い・指定法人が許可外なら従来どおり403（fail closed）。
     */
    private List<Long> allowedEntityIdsForSourceLink(Long legalEntityId) {
        scopeService.requireLegalEntityAccess(legalEntityId);
        return scopeService.allowedLegalEntityIds();
    }

    /** BP支払に紐づく確定仕訳一覧（BP支払一覧からの逆リンク用、#1660）。 */
    @GetMapping("/entries/by-bp-payment/{bpPaymentId}")
    public ApiResult<List<EntryView>> entriesByBpPayment(@PathVariable Long bpPaymentId,
                                                         @RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        List<Long> entityIds = allowedEntityIdsForSourceLink(legalEntityId);
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .in(GlEntry::getLegalEntityId, entityIds)
                .eq(GlEntry::getSourceType, GlAutoPostingService.SRC_BP_PAYMENT)
                .eq(GlEntry::getSourceId, bpPaymentId)
                .orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber));
        return ApiResult.success(entries.stream().map(e -> entryService.getEntry(e.getId())).toList());
    }

    /** 入金1件に紐づく確定仕訳一覧（入金履歴からの逆リンク用、#1660）。 */
    @GetMapping("/entries/by-invoice-payment/{paymentId}")
    public ApiResult<List<EntryView>> entriesByInvoicePayment(@PathVariable Long paymentId,
                                                              @RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        List<Long> entityIds = allowedEntityIdsForSourceLink(legalEntityId);
        // 入金仕訳は source_id=請求書ID・source_event=PAYMENT:{入金ID}、
        // 振替仕訳は source_event=XFER:{入金ID}:{旧請求書ID} で入金を指す。
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .in(GlEntry::getLegalEntityId, entityIds)
                .and(w -> w.and(a -> a.eq(GlEntry::getSourceType, GlAutoPostingService.SRC_INVOICE_PAYMENT)
                                .eq(GlEntry::getSourceEvent, "PAYMENT:" + paymentId))
                        .or(b -> b.eq(GlEntry::getSourceType, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER)
                                .likeRight(GlEntry::getSourceEvent, "XFER:" + paymentId + ":")))
                .orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber));
        return ApiResult.success(entries.stream().map(e -> entryService.getEntry(e.getId())).toList());
    }

    /** 請求書に紐づく確定仕訳一覧（請求書画面からの逆リンク用、#1568 / #1570）。 */
    @GetMapping("/entries/by-invoice/{invoiceId}")
    public ApiResult<List<EntryView>> entriesByInvoice(@PathVariable Long invoiceId,
                                                       @RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        List<Long> entityIds = allowedEntityIdsForSourceLink(legalEntityId);
        List<GlEntry> entries = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .in(GlEntry::getLegalEntityId, entityIds)
                .and(w -> w.and(a -> a.in(GlEntry::getSourceType, "INVOICE", "INVOICE_PAYMENT", "INVOICE_RETURN", "INVOICE_PAYMENT_TRANSFER")
                                .eq(GlEntry::getSourceId, invoiceId))
                        .or(b -> b.eq(GlEntry::getSourceType, "INVOICE_RETURN")
                                .eq(GlEntry::getSourceEvent, "RETURN:" + invoiceId))
                        .or(c -> c.eq(GlEntry::getSourceType, "INVOICE_PAYMENT_TRANSFER")))
                .orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber));
        String oldSuffix = ":" + invoiceId;
        List<GlEntry> filtered = entries.stream().filter(e -> {
            if (!"INVOICE_PAYMENT_TRANSFER".equals(e.getSourceType())) {
                return true;
            }
            if (Objects.equals(e.getSourceId(), invoiceId)) {
                return true;
            }
            GlEntry orig = e.getOriginalEntryId() == null ? null : entryMapper.selectById(e.getOriginalEntryId());
            String ev = orig != null && orig.getSourceEvent() != null ? orig.getSourceEvent() : e.getSourceEvent();
            return ev != null && ev.startsWith("XFER:") && ev.endsWith(oldSuffix);
        }).toList();
        return ApiResult.success(filtered.stream().map(e -> entryService.getEntry(e.getId())).toList());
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

    /** BP支払の税額・登録状況・自社支払フラグ・支払口座/手数料を確定更新し、自動仕訳を原子的に差し替える（#1571）。 */
    @PutMapping("/bp-payments/{id}/tax")
    public ApiResult<BpPayment> updateBpPaymentTax(@PathVariable Long id,
                                                   @Valid @RequestBody BpPaymentTaxUpdateRequest req) {
        return ApiResult.success(autoPostingService.updateBpPaymentTax(id, req));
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
    public ApiResult<GlExpenseCategory> createExpenseCategory(@RequestBody ExpenseCategorySaveRequest req) {
        return ApiResult.success(autoPostingService.createExpenseCategory(req));
    }

    /** 経費の会計情報（確定科目・税区分・税額・特例理由）を管理画面から確定更新する（#1572）。 */
    @PutMapping("/expenses/{id}/accounting")
    public ApiResult<ExpenseRequest> confirmExpenseAccounting(@PathVariable Long id,
                                                              @Valid @RequestBody ExpenseAccountingConfirmRequest req) {
        return ApiResult.success(autoPostingService.confirmExpenseAccounting(id, req));
    }
}
