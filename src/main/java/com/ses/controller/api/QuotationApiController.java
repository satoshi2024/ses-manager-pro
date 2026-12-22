package com.ses.controller.api;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.Contract;
import com.ses.entity.Quotation;
import com.ses.service.QuotationPdfService;
import com.ses.service.QuotationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 見積API。既存 quotation メニューの api_prefix 配下。
 */
@RestController
@RequestMapping("/api/quotations")
public class QuotationApiController {

    @Autowired
    private QuotationService quotationService;

    @Autowired
    private com.ses.service.CustomerService customerService;

    @Autowired
    private QuotationPdfService quotationPdfService;

    @Autowired
    private com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    @Autowired
    private com.ses.service.security.DataScopeService dataScopeService;

    @Autowired
    private com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;

    @GetMapping
    public ApiResult<?> list(@RequestParam(defaultValue = "1") long current,
                             @RequestParam(defaultValue = "10") long size,
                             @RequestParam(required = false) String status,
                             @RequestParam(required = false) Long customerId,
                             @RequestParam(required = false) String keyword) {
        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防する
        Page<Quotation> page = PageUtils.safePage(current, size);
        QueryWrapper<Quotation> query = new QueryWrapper<>();
        // データスコープ: 営業ロール制限時は担当顧客∪担当要員由来の見積のみ。
        if (dataScopeService.isScoped()) {
            java.util.Set<Long> custIds = dataScopeService.allowedCustomerIds();
            java.util.Set<Long> engIds = dataScopeService.allowedEngineerIds();
            if (custIds.isEmpty() && engIds.isEmpty()) {
                return ApiResult.success(new Page<>(current, size, 0));
            }
            query.and(w -> {
                boolean first = true;
                if (!custIds.isEmpty()) { w.in("customer_id", custIds); first = false; }
                if (!engIds.isEmpty()) { if (!first) w.or(); w.in("engineer_id", engIds); }
            });
        }
        if (status != null && !status.isEmpty()) {
            query.eq("status", status);
        }
        if (customerId != null) {
            query.eq("customer_id", customerId);
        }
        if (keyword != null && !keyword.isEmpty()) {
            query.and(w -> w.like("title", LikeEscape.escape(keyword)).or().like("quotation_no", LikeEscape.escape(keyword)));
        }
        query.orderByDesc("id");
        Page<Quotation> pageResult = quotationService.page(page, query);
        
        java.util.List<com.ses.dto.quotation.QuotationListDto> dtoList = pageResult.getRecords().stream().map(q -> {
            com.ses.dto.quotation.QuotationListDto dto = new com.ses.dto.quotation.QuotationListDto();
            org.springframework.beans.BeanUtils.copyProperties(q, dto);
            return dto;
        }).collect(java.util.stream.Collectors.toList());

        java.util.Set<Long> customerIds = dtoList.stream().map(com.ses.dto.quotation.QuotationListDto::getCustomerId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        if (!customerIds.isEmpty()) {
            java.util.Map<Long, String> customerMap = customerService.listByIds(customerIds).stream()
                    .collect(java.util.stream.Collectors.toMap(com.ses.entity.Customer::getId, com.ses.entity.Customer::getCompanyName));
            dtoList.forEach(dto -> dto.setCustomerName(customerMap.get(dto.getCustomerId())));
        }
        
        // 承認待ちフラグを一覧分まとめて付ける（#325。行ごとの照会にしない）。
        if (!dtoList.isEmpty()) {
            java.util.Set<Long> pendingIds = new java.util.HashSet<>(approvalRequestMapper.selectPendingTargetIds(
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), "QUOTATION",
                    dtoList.stream().map(com.ses.dto.quotation.QuotationListDto::getId).toList()));
            dtoList.forEach(dto -> dto.setApprovalPending(pendingIds.contains(dto.getId())));
            // 月額合計は明細合計を一覧分まとめて付ける（#825。明細なしは親単価）。
            java.util.Map<Long, java.math.BigDecimal> totals = quotationService.monthlyTotals(
                    dtoList.stream().map(com.ses.dto.quotation.QuotationListDto::getId).toList());
            dtoList.forEach(dto -> dto.setMonthlyTotalExclTax(
                    totals != null && totals.containsKey(dto.getId())
                            ? totals.get(dto.getId()) : dto.getUnitPrice()));
            // #762: 契約が既にある見積には「契約ドラフト生成を申請」を出さないよう一覧分まとめて付ける。
            java.util.Set<Long> contractQuotationIds = quotationService.quotationIdsWithContract(
                    dtoList.stream().map(com.ses.dto.quotation.QuotationListDto::getId).toList());
            if (contractQuotationIds != null) {
                dtoList.forEach(dto -> dto.setContractExists(contractQuotationIds.contains(dto.getId())));
            }
        }
        Page<com.ses.dto.quotation.QuotationListDto> dtoPage = new Page<>(pageResult.getCurrent(), pageResult.getSize(), pageResult.getTotal());
        dtoPage.setRecords(dtoList);
        return ApiResult.success(dtoPage);
    }

    private Quotation getVisibleQuotationOr404(Long id) {
        Quotation q = quotationService.getById(id);
        if (q == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        if (dataScopeService.isScoped()) {
            boolean visible = (q.getCustomerId() != null && dataScopeService.allowedCustomerIds().contains(q.getCustomerId()))
                    || (q.getEngineerId() != null && dataScopeService.allowedEngineerIds().contains(q.getEngineerId()));
            if (!visible) {
                throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
            }
        }
        return q;
    }

    @GetMapping("/{id}")
    public ApiResult<?> get(@PathVariable Long id) {
        Quotation q = getVisibleQuotationOr404(id);
        com.ses.dto.quotation.QuotationListDto dto = new com.ses.dto.quotation.QuotationListDto();
        org.springframework.beans.BeanUtils.copyProperties(q, dto);
        dto.setApprovalPending(approvalRequestMapper.countPendingByTarget(
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext(), "QUOTATION", id) > 0);
        // 明細と取引条件（新項目は親DTOに含まれる）を詳細で返す（#825）。
        java.util.List<com.ses.entity.QuotationLine> lines = quotationService.listLines(id);
        dto.setLines(lines == null ? java.util.List.of() : lines);
        dto.setMonthlyTotalExclTax(dto.getLines().isEmpty() ? q.getUnitPrice()
                : dto.getLines().stream()
                        .map(line -> line.getUnitPrice() == null
                                ? java.math.BigDecimal.ZERO : line.getUnitPrice())
                        .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
        java.util.Set<Long> contractQuotationIds = quotationService.quotationIdsWithContract(java.util.List.of(id));
        dto.setContractExists(contractQuotationIds != null && contractQuotationIds.contains(id));
        return ApiResult.success(dto);
    }

    /** payload が参照する顧客・案件・要員が担当スコープ内であることを検証する（R3R-32）。 */
    private void assertReferencedAllowed(com.ses.dto.quotation.QuotationSaveRequest request) {
        if (!dataScopeService.isScoped()) return;
        if (request.getCustomerId() != null) dataScopeService.assertAllowedCustomer(request.getCustomerId());
        if (request.getEngineerId() != null) dataScopeService.assertAllowedEngineer(request.getEngineerId());
        if (request.getProjectId() != null) dataScopeService.assertAllowedProject(request.getProjectId());
        // 明細の要員も同じスコープ検証を通す（#825）。
        if (request.getLines() != null) {
            for (com.ses.dto.quotation.QuotationSaveRequest.Line line : request.getLines()) {
                if (line != null && line.getEngineerId() != null) {
                    dataScopeService.assertAllowedEngineer(line.getEngineerId());
                }
            }
        }
    }

    /** 保存リクエストをエンティティへ写す（#825 取引条件・明細を含む）。 */
    private Quotation toQuotation(com.ses.dto.quotation.QuotationSaveRequest request) {
        Quotation quotation = new Quotation();
        quotation.setCustomerId(request.getCustomerId());
        quotation.setProjectId(request.getProjectId());
        quotation.setEngineerId(request.getEngineerId());
        quotation.setProposalId(request.getProposalId());
        quotation.setTitle(request.getTitle());
        quotation.setUnitPrice(request.getUnitPrice());
        quotation.setSettlementHoursMin(request.getSettlementHoursMin());
        quotation.setSettlementHoursMax(request.getSettlementHoursMax());
        quotation.setValidUntil(request.getValidUntil());
        quotation.setRemarks(request.getRemarks());
        quotation.setContactId(request.getContactId());
        quotation.setContractType(request.getContractType());
        quotation.setWorkPeriodFrom(request.getWorkPeriodFrom());
        quotation.setWorkPeriodTo(request.getWorkPeriodTo());
        quotation.setRenewalNote(request.getRenewalNote());
        quotation.setWorkLocation(request.getWorkLocation());
        quotation.setRemoteNote(request.getRemoteNote());
        quotation.setPaymentTerms(request.getPaymentTerms());
        quotation.setSettlementUnitMinutes(request.getSettlementUnitMinutes());
        quotation.setSettlementMethod(request.getSettlementMethod());
        quotation.setShowAgeGender(request.getShowAgeGender());
        quotation.setShowPeriodTotal(request.getShowPeriodTotal());
        quotation.setSalesUserId(request.getSalesUserId());
        if (request.getLines() != null) {
            java.util.List<com.ses.entity.QuotationLine> lines = new java.util.ArrayList<>();
            for (com.ses.dto.quotation.QuotationSaveRequest.Line req : request.getLines()) {
                com.ses.entity.QuotationLine line = new com.ses.entity.QuotationLine();
                if (req != null) {
                    line.setEngineerId(req.getEngineerId());
                    line.setWorkDescription(req.getWorkDescription());
                    line.setSkillSummary(req.getSkillSummary());
                    line.setUnitPrice(req.getUnitPrice());
                    line.setSettlementMin(req.getSettlementMin());
                    line.setSettlementMax(req.getSettlementMax());
                    line.setOverUnitPrice(req.getOverUnitPrice());
                    line.setUnderUnitPrice(req.getUnderUnitPrice());
                }
                lines.add(line);
            }
            quotation.setLines(lines);
        }
        return quotation;
    }

    @PostMapping
    public ApiResult<?> create(@jakarta.validation.Valid @RequestBody com.ses.dto.quotation.QuotationSaveRequest request) {
        assertReferencedAllowed(request);
        Quotation quotation = toQuotation(request);
        quotationService.saveWithBusinessRules(quotation);
        return ApiResult.success(quotation);
    }

    @PutMapping("/{id}")
    public ApiResult<?> update(@PathVariable Long id, @jakarta.validation.Valid @RequestBody com.ses.dto.quotation.QuotationSaveRequest request) {
        getVisibleQuotationOr404(id);
        assertReferencedAllowed(request);
        // 終端状態の拒否はサービス側（行ロック内）でも実施する（R3R-24/25）。
        Quotation quotation = toQuotation(request);
        quotation.setId(id);
        // setter 経由で全項目が出現扱いになるため、DTO 側の出現記録で上書きする（部分送信の未送信項目を保持）。
        quotation.resetPresentAlwaysFields(request.getPresentAlwaysFields());

        quotationService.updateWithBusinessRules(quotation);
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/remarks")
    public ApiResult<?> appendRemark(@PathVariable Long id, @jakarta.validation.Valid @RequestBody com.ses.dto.quotation.QuotationRemarkAppendRequest req) {
        getVisibleQuotationOr404(id);
        // 行ロック内で最新値へ追記する（並行追記の履歴喪失防止 / R3R-24）。
        quotationService.appendRemark(id, req.getAdditionalRemark());
        return ApiResult.success(null);
    }

    @DeleteMapping("/{id}")
    public ApiResult<?> delete(@PathVariable Long id) {
        getVisibleQuotationOr404(id);
        boolean success = quotationService.removeById(id);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    @PutMapping("/{id}/status")
    public ApiResult<?> changeStatus(@PathVariable Long id, @RequestBody StatusRequest request) {
        getVisibleQuotationOr404(id);
        String requestType = "受注".equals(request.getStatus()) ? "quotation.accept"
                : "提出済".equals(request.getStatus()) ? "quotation.submit" : "quotation.status";
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "status");
        command.put("status", request.getStatus());
        command.put("createDraft", Boolean.TRUE.equals(request.getCreateDraft()));
        return ApiResult.success(approvalTargetAdapterRegistry.request(requestType, "QUOTATION", id, command));
    }

    @PostMapping("/{id}/create-draft")
    public ApiResult<?> createDraft(@PathVariable Long id) {
        getVisibleQuotationOr404(id);
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "createDraft");
        command.put("createDraft", Boolean.TRUE);
        return ApiResult.success(approvalTargetAdapterRegistry.request("quotation.accept", "QUOTATION", id, command));
    }

    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable Long id, @RequestParam(required = false) String lang, java.util.Locale locale) {
        Quotation quotation = getVisibleQuotationOr404(id);
        java.util.Locale targetLocale = (lang != null && !lang.isBlank()) ? java.util.Locale.forLanguageTag(lang) : (locale != null ? locale : java.util.Locale.JAPANESE);
        byte[] bytes = quotationPdfService.generate(quotation, targetLocale);
        String fileName = "見積書_" + (quotation.getQuotationNo() != null ? quotation.getQuotationNo() : id) + ".pdf";
        String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .body(bytes);
    }

    public static class StatusRequest {
        private String status;
        private Boolean createDraft;
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
        public Boolean getCreateDraft() { return createDraft; }
        public void setCreateDraft(Boolean createDraft) { this.createDraft = createDraft; }
    }
}
