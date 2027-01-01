package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.Contract;
import com.ses.dto.contract.ContractDetailDto;
import com.ses.service.ContractRenewalService;
import com.ses.service.ContractService;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.ses.dto.contract.ContractListDto;
import com.ses.mapper.ContractMapper;
import org.springframework.format.annotation.DateTimeFormat;
import java.time.LocalDate;
import com.ses.dto.contract.ContractStatusChangeRequest;

/**
 * 契約APIコントローラー
 */
@RestController
@RequestMapping("/api/contracts")
@RequiredArgsConstructor
public class ContractApiController {

    private static final long DEFAULT_CONTRACT_PAGE_SIZE = 20L;
    private static final long MAX_CONTRACT_PAGE_SIZE = 100L;

    private final ContractService contractService;
    private final ContractRenewalService contractRenewalService;
    private final com.ses.service.RenewalCalendarService renewalCalendarService;
    private final ContractMapper contractMapper;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.security.AuthorizationService authorizationService;
    private final org.springframework.context.MessageSource messageSource;
    private final com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;
    private final com.ses.mapper.BpOrderMapper bpOrderMapper;
    private final com.ses.mapper.EngineerMapper engineerMapper;

    /** 抵触日の判定（#1025）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.compliance.LimitationDateService limitationDateService;
    /** 状態変更の申請の状況（#1595）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.ContractStatusRequestQuery contractStatusRequestQuery;

    /**
     * 契約一覧取得
     *
     * @return 契約リスト
     */
    @GetMapping
    public ApiResult<Page<ContractListDto>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "20") long size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long engineerId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String contractNo,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDateTo,
            @RequestParam(required = false) Long salesUserId,
            @RequestParam(required = false) Boolean salesUnassigned,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodTo,
            org.springframework.security.core.Authentication authentication) {
        // 期間の逆転は入力エラーとして400で案内する（#447。同種の終了日範囲も横扫）
        if (periodFrom != null && periodTo != null && periodFrom.isAfter(periodTo)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.contract.invalidPeriod");
        }
        if (endDateFrom != null && endDateTo != null && endDateFrom.isAfter(endDateTo)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.contract.invalidPeriod");
        }
        // 契約一覧は画面密度に合わせて最大100件に制限する。共通上限1000件は他APIとの互換のため変更しない。
        long boundedSize = Math.min(size, MAX_CONTRACT_PAGE_SIZE);
        Page<ContractListDto> page = PageUtils.safePage(current, boundedSize, DEFAULT_CONTRACT_PAGE_SIZE);
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        // データスコープ: 営業ロール制限時は担当契約(自分∪未帰属)のみ。件数・ページングもスコープ後の値にするため
        // クエリレベルで IN を注入する（空集合なら空ページを即返し、IN空リストのSQLエラーを回避）。
        java.util.Set<Long> effectiveIds = effectiveContractIds();
        if (effectiveIds != null && effectiveIds.isEmpty()) {
            page.setTotal(0);
            return ApiResult.success(page);
        }
        java.util.List<Long> allowedIds = effectiveIds == null ? null : new java.util.ArrayList<>(effectiveIds);
        Page<ContractListDto> result = contractMapper.selectPageWithNames(page, status, customerId, engineerId, projectId,
                contractNo, endDateFrom, endDateTo, salesUserId, salesUnassigned, periodFrom, periodTo, allowedIds, tenantId);
        if (!authorizationService.isAllowed(authentication, "contract.cost.view")) {
            result.getRecords().forEach(row -> row.setCostPrice(null));
        }
        if (contractStatusRequestQuery != null) {
            java.util.Map<Long, com.ses.dto.contract.ContractStatusRequestDto> requests =
                    contractStatusRequestQuery.latest(result.getRecords().stream()
                            .map(ContractListDto::getId).toList(), tenantId);
            result.getRecords().forEach(row -> row.setStatusRequest(requests.get(row.getId())));
        }
        return ApiResult.success(result);
    }

    /**
     * ドロップダウン用契約一覧（軽量化）
     */
    @GetMapping("/options")
    public ApiResult<java.util.List<com.ses.dto.contract.ContractOptionDto>> getOptions() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        java.util.Set<Long> allowed = effectiveContractIds();
        if (allowed != null && allowed.isEmpty()) return ApiResult.success(java.util.Collections.emptyList());
        java.util.List<com.ses.dto.contract.ContractOptionDto> options = contractMapper.selectOptionsForTenant(tenantId, allowed);
        return ApiResult.success(options);
    }

    /**
     * 契約更新カレンダー（FR-06）: 期間内の更新期限（終了日-リード日数）を状態付きで返す。
     */
    @GetMapping("/renewal-calendar")
    public ApiResult<com.ses.dto.contract.RenewalCalendarResponseDto> renewalCalendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResult.success(renewalCalendarService.getCalendar(from, to));
    }

    /**
     * 契約詳細取得
     *
     * @param id 契約ID
     * @return 契約情報
     */
    private void assertContractVisible(Long id) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (contractMapper.selectByIdForTenant(id, tenantId) == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        java.util.Set<Long> allowed = effectiveContractIds();
        if (allowed != null && !allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
    }

    @GetMapping("/{id}")
    public ApiResult<ContractDetailDto> getById(@PathVariable Long id,
                                       org.springframework.security.core.Authentication authentication) {
        assertContractVisible(id);
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        var entity = contractMapper.selectByIdForTenant(id, tenantId);
        if (entity == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(toDetailDto(entity, tenantId,
                authorizationService.isAllowed(authentication, "contract.cost.view")));
    }

    /**
     * 稼働開始前の発注コンプライアンス事前確認（#1532）。
     * 以前は画面がBP会社権限のAPIを直接呼んでいたため、HRでは403の知らせが出て
     * 事前確認も働かなかった。契約の閲覧範囲で確認できる口に寄せる。
     */
    @GetMapping("/{id}/bp-compliance-precheck")
    public ApiResult<java.util.List<com.ses.dto.compliance.ProcurementComplianceFinding>>
            bpCompliancePrecheck(@PathVariable Long id) {
        assertContractVisible(id);
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        var entity = contractMapper.selectByIdForTenant(id, tenantId);
        if (entity == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(contractService.bpCompliancePrecheck(entity));
    }

    private ContractDetailDto toDetailDto(Contract c, String tenantId, boolean canViewCost) {
        ContractDetailDto dto = new ContractDetailDto();
        org.springframework.beans.BeanUtils.copyProperties(c, dto);
        dto.setCanViewCost(canViewCost);
        if (contractStatusRequestQuery != null) {
            dto.setStatusRequest(contractStatusRequestQuery.latest(java.util.List.of(c.getId()), tenantId).get(c.getId()));
        }
        // #1236: 現在の要員の表示名・退社済み印。tenant境界の中でだけ解決し、
        // 他tenantの要員名は返さない（見つからなければ名前なし＝画面は削除済み表示）。
        if (c.getEngineerId() != null) {
            com.ses.entity.Engineer engineer = engineerMapper.selectByIdForTenant(c.getEngineerId(), tenantId);
            if (engineer != null) {
                dto.setEngineerName(engineer.getFullName());
                dto.setEngineerResigned(engineer.isResigned());
            }
        }
        if (!canViewCost) {
            dto.setCostPrice(null);
            // 原価側の直接指定単価も原価情報のため伏せる（#858）。
            dto.setCostOverUnitPrice(null);
            dto.setCostUnderUnitPrice(null);
        }
        // #827: BP注文書（最新版）の番号・受領日時。呼出し元 getById で契約スコープは検証済み。
        // 番号と受領日時だけが要るため、全版の snapshot parse（listByContract）はせず最新1件の
        // 必要列だけを読む（latestAcknowledgedAt と同じ entity 直読み。未発行なら null のまま）。
        com.ses.entity.BpOrder latestBpOrder = bpOrderMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.BpOrder>()
                        .select(com.ses.entity.BpOrder::getOrderNo, com.ses.entity.BpOrder::getAcknowledgedAt)
                        .eq(com.ses.entity.BpOrder::getContractId, c.getId())
                        .orderByDesc(com.ses.entity.BpOrder::getVersionNo)
                        .last("LIMIT 1"));
        if (latestBpOrder != null) {
            dto.setBpOrderNo(latestBpOrder.getOrderNo());
            dto.setBpOrderAcknowledgedAt(latestBpOrder.getAcknowledgedAt());
        }
        return dto;
    }

    /**
     * 契約登録
     *
     * @param contract 契約情報
     * @return 結果
     */
    /** payload が参照する顧客・案件・要員が担当スコープ内であることを検証する（R3R-32）。 */
    private void assertReferencedAllowed(com.ses.dto.contract.ContractSaveDto dto) {
        if (!dataScopeService.isScoped()) return;
        if (dto.getCustomerId() != null) dataScopeService.assertAllowedCustomer(dto.getCustomerId());
        if (dto.getEngineerId() != null) dataScopeService.assertAllowedEngineer(dto.getEngineerId());
        if (dto.getProjectId() != null) dataScopeService.assertAllowedProject(dto.getProjectId());
    }

    @PostMapping
    public ApiResult<com.ses.dto.contract.ContractSaveResultDto> create(@Valid @RequestBody com.ses.dto.contract.ContractSaveDto dto,
            org.springframework.security.core.Authentication authentication) {
        // 新規登録には保つべき旧値が無いため、権限によらず原価を必須にする（#636）。
        if (dto.getCostPrice() == null) {
            throw com.ses.common.exception.BusinessException.of(400, "error.contract.costPriceRequired");
        }
        assertReferencedAllowed(dto);
        Contract contract = new Contract();
        org.springframework.beans.BeanUtils.copyProperties(dto, contract);
        java.util.List<com.ses.dto.compliance.ComplianceFinding> findings = contractService.saveWithBusinessRules(contract);
        return buildSaveResult(contract, findings,
                authorizationService.isAllowed(authentication, "contract.cost.view"));
    }

    /**
     * 契約更新
     *
     * @param id 契約ID
     * @param dto 契約情報
     * @return 結果
     */
    @PutMapping("/{id}")
    public ApiResult<com.ses.dto.contract.ContractSaveResultDto> update(
            @PathVariable Long id,
            @Validated(com.ses.dto.contract.ContractSaveDto.Update.class)
            @RequestBody com.ses.dto.contract.ContractSaveDto dto,
            org.springframework.security.core.Authentication authentication) {
        assertContractVisible(id);
        assertReferencedAllowed(dto);
        boolean canViewCost = authorizationService.isAllowed(authentication, "contract.cost.view");
        if (canViewCost && dto.getCostPrice() == null) {
            throw com.ses.common.exception.BusinessException.of(400, "error.contract.costPriceRequired");
        }
        Contract contract = new Contract();
        org.springframework.beans.BeanUtils.copyProperties(dto, contract);
        contract.setId(id);
        java.util.Set<String> presentAlwaysFields = new java.util.HashSet<>(dto.getPresentAlwaysFields());
        if (!canViewCost) {
            // 原価を見られない利用者が送った値は無視する（#636）。nullにすると
            // サービスが行ロック後の旧値で補完するため、期間や担当だけの編集で原価が壊れない。
            contract.setCostPrice(null);
            // 原価側の直接指定単価（#858）も同じ扱い。明示クリアとして扱われないよう
            // 出現記録からも外し、旧値を保持させる。
            contract.setCostOverUnitPrice(null);
            contract.setCostUnderUnitPrice(null);
            presentAlwaysFields.remove("costOverUnitPrice");
            presentAlwaysFields.remove("costUnderUnitPrice");
        }
        // 状態は専用 API の状態機械を経由させる。通常更新 payload に含まれていても無視し、
        // 準備中→稼動中などの遷移検証を迂回できないようにする。
        contract.setStatus(null);
        // CON-01: JSON 未出現の ALWAYS 列は old から補完。明示 null のみクリア可。
        java.util.List<com.ses.dto.compliance.ComplianceFinding> findings =
                contractService.updateWithBusinessRules(contract, presentAlwaysFields);
        return buildSaveResult(contract, findings, canViewCost);
    }

    /**
     * 契約登録/更新の共通レスポンス組み立て。粗利逆転・労務コンプライアンスリスク（labor-compliance-check）の
     * 警告はどちらもブロックせず、message に結合したうえで data にも構造化して返す（画面の警告バナー用）。
     */
    private ApiResult<com.ses.dto.contract.ContractSaveResultDto> buildSaveResult(
            Contract contract, java.util.List<com.ses.dto.compliance.ComplianceFinding> findings,
            boolean canViewCost) {
        // 粗利逆転の有無も原価の情報のため、閲覧権限が無ければ出さない（#626・#636）。
        boolean negativeProfit = canViewCost && contract.getSellingPrice() != null && contract.getCostPrice() != null
                && contract.getSellingPrice().compareTo(contract.getCostPrice()) < 0;

        com.ses.dto.contract.ContractSaveResultDto result = new com.ses.dto.contract.ContractSaveResultDto();
        result.setId(contract.getId());
        result.setVersion(contract.getVersion());
        result.setNegativeProfit(negativeProfit);
        // 所属BPの無いBP要員は発注コンプライアンスを検査できない。保存は止めず、その場で知らせる
        // （稼働開始は ContractServiceImpl の検査が止める。#984）。
        // 所属はあるが判定日を覆っていない場合はその旨の code で知らせる（#1659 横掃）。
        var affiliationFindings = contractService.bpCompliancePrecheck(contract);
        String affiliationCode = (affiliationFindings == null
                ? java.util.List.<com.ses.dto.compliance.ProcurementComplianceFinding>of()
                : affiliationFindings).stream()
                .map(com.ses.dto.compliance.ProcurementComplianceFinding::getCode)
                .filter(code -> "MISSING_BP_AFFILIATION".equals(code)
                        || "BP_AFFILIATION_NOT_EFFECTIVE".equals(code))
                .findFirst().orElse(null);
        if (affiliationCode != null) {
            findings = new java.util.ArrayList<>(findings);
            findings.add(new com.ses.dto.compliance.ComplianceFinding(affiliationCode, "ERROR",
                    messageSource.getMessage("error.contract.bpCompliance.finding." + affiliationCode, null,
                            org.springframework.context.i18n.LocaleContextHolder.getLocale()),
                    contract.getId()));
        }
        // #1025: 派遣終了が抵触日以後になる契約は、保存を止めず警告する。
        if (limitationDateService != null && "派遣".equals(contract.getContractType())) {
            var assessment = limitationDateService.assess(contract);
            if (assessment.isDispatchEndOnOrAfterLimitation()) {
                findings = new java.util.ArrayList<>(findings);
                findings.add(new com.ses.dto.compliance.ComplianceFinding(
                        "LIMITATION_END_ON_OR_AFTER", "warning",
                        messageSource.getMessage("compliance.finding.limitationEndOnOrAfter", null,
                                org.springframework.context.i18n.LocaleContextHolder.getLocale()),
                        contract.getId()));
            }
        }
        result.setComplianceFindings(findings);

        if (!negativeProfit && findings.isEmpty()) {
            return ApiResult.success(result);
        }
        java.util.List<String> messages = new java.util.ArrayList<>();
        if (negativeProfit) {
            messages.add(messageSource.getMessage("error.contract.negativeProfit", null,
                    org.springframework.context.i18n.LocaleContextHolder.getLocale()));
        }
        findings.forEach(f -> messages.add(f.getMessage()));
        return ApiResult.success(String.join(" / ", messages), result);
    }

    /** 契約状態変更（状態機械を通す専用 API）。 */
    @PutMapping("/{id}/status")
    public ApiResult<?> changeStatus(@PathVariable Long id, @Valid @RequestBody ContractStatusChangeRequest request) {
        assertContractVisible(id);
        String requestType = "稼動中".equals(request.getStatus()) ? "contract.activate" : "contract.status";
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "status"); command.put("status", request.getStatus());
        command.put("cancelDate", request.getCancelDate() == null ? null : request.getCancelDate().toString());
        return ApiResult.success(requireNotReturned(
                approvalTargetAdapterRegistry.request(requestType, "CONTRACT", id, command)));
    }

    /**
     * 差し戻された同じ申請が残っていると、承認の仕組みは新しい申請を作らずその申請を返す。
     * 受け付けたことにすると、承認者の受信箱に何も出ないまま待つことになるため、断って案内する（#1751）。
     */
    private static com.ses.entity.ApprovalRequest requireNotReturned(com.ses.entity.ApprovalRequest request) {
        if (request != null && "returned".equals(request.getStatus())) {
            throw com.ses.common.exception.BusinessException.of(409, "error.contract.requestReturned",
                    request.getRequestNo());
        }
        return request;
    }

    /**
     * 同じ要員の稼働中の契約のうち、期間が重なるもの（#1274）。稼働にする前の注意に使う。
     * 閲覧範囲の外の契約は番号を出さず、件数だけを返す。
     */
    @GetMapping("/{id}/overlaps")
    public ApiResult<com.ses.dto.contract.ContractOverlapDto> overlaps(@PathVariable Long id) {
        assertContractVisible(id);
        java.util.List<Contract> overlapping = contractService.findOverlappingActive(id);
        java.util.Set<Long> allowed = effectiveContractIds();
        java.util.List<com.ses.dto.contract.ContractOverlapDto.Item> visible = overlapping.stream()
                .filter(c -> allowed == null || allowed.contains(c.getId()))
                .map(c -> new com.ses.dto.contract.ContractOverlapDto.Item(
                        c.getContractNo(), c.getStartDate(), c.getEndDate()))
                .toList();
        return ApiResult.success(new com.ses.dto.contract.ContractOverlapDto(
                visible, overlapping.size() - visible.size()));
    }

    /**
     * 更新判断の設定・解除（FR-06 契約更新カレンダー）。
     * decision: "CONTINUE"（継続確定）/"END"（更新不要）/null（未定に戻す）。
     */
    @PutMapping("/{id}/renewal-decision")
    public ApiResult<Boolean> updateRenewalDecision(@PathVariable Long id,
            @RequestBody RenewalDecisionRequest request) {
        assertContractVisible(id);
        contractService.updateRenewalDecision(id, request.getDecision());
        return ApiResult.success(Boolean.TRUE);
    }

    public static class RenewalDecisionRequest {
        private String decision;
        public String getDecision() { return decision; }
        public void setDecision(String v) { this.decision = v; }
    }

    /**
     * 稼働中契約の確認
     *
     * @param engineerId エンジニアID
     * @return 稼働中の契約があればtrue
     */
    @GetMapping("/check-active")
    public ApiResult<Boolean> checkActive(@RequestParam Long engineerId) {
        // 担当外要員の稼働有無を推測させない（R3R-31）。
        java.util.Set<Long> allowedEngineers = effectiveEngineerIds();
        if (allowedEngineers != null && !allowedEngineers.contains(engineerId)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        return ApiResult.success(contractService.hasActiveContract(engineerId));
    }

    /**
     * 契約削除
     *
     * @param id 契約ID
     * @return 結果
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        assertContractVisible(id);
        boolean success = contractService.removeById(id);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    // ===== 単価改定履歴（contract-price-history / P6） =====

    @GetMapping("/{id}/price-revisions")
    public ApiResult<?> priceRevisions(@PathVariable Long id,
            org.springframework.security.core.Authentication authentication) {
        assertContractVisible(id);
        var history = contractService.priceHistory(id);
        if (!authorizationService.isAllowed(authentication, "contract.cost.view")) {
            history.forEach(row -> row.setCostPrice(null));
        }
        return ApiResult.success(history);
    }

    /** 単価改定は原価そのものを書き換えるため、原価を見られない利用者には実行させない（#636）。 */
    private void assertCanRevisePrice(org.springframework.security.core.Authentication authentication) {
        if (!authorizationService.isAllowed(authentication, "contract.cost.view")) {
            throw com.ses.common.exception.BusinessException.of(403, "error.contract.costViewDenied");
        }
    }

    @PostMapping("/{id}/price-revisions")
    public ApiResult<?> revisePrice(@PathVariable Long id, @RequestBody PriceRevisionRequest req,
            org.springframework.security.core.Authentication authentication) {
        assertContractVisible(id);
        assertCanRevisePrice(authentication);
        java.util.Map<String, Object> command = new java.util.LinkedHashMap<>();
        command.put("operation", "revisePrice"); command.put("applyFromMonth", req.getApplyFromMonth());
        command.put("sellingPrice", req.getSellingPrice()); command.put("costPrice", req.getCostPrice()); command.put("reason", req.getReason());
        return ApiResult.success(requireNotReturned(
                approvalTargetAdapterRegistry.request("contract.revisePrice", "CONTRACT", id, command)));
    }

    @DeleteMapping("/{id}/price-revisions/{month}")
    public ApiResult<?> deletePriceRevision(@PathVariable Long id, @PathVariable String month,
            org.springframework.security.core.Authentication authentication) {
        assertContractVisible(id);
        assertCanRevisePrice(authentication);
        contractService.deleteFuturePriceRevision(id, month);
        return ApiResult.success(null);
    }

    public static class PriceRevisionRequest {
        private String applyFromMonth;
        private java.math.BigDecimal sellingPrice;
        private java.math.BigDecimal costPrice;
        private String reason;
        public String getApplyFromMonth() { return applyFromMonth; }
        public void setApplyFromMonth(String v) { this.applyFromMonth = v; }
        public java.math.BigDecimal getSellingPrice() { return sellingPrice; }
        public void setSellingPrice(java.math.BigDecimal v) { this.sellingPrice = v; }
        public java.math.BigDecimal getCostPrice() { return costPrice; }
        public void setCostPrice(java.math.BigDecimal v) { this.costPrice = v; }
        public String getReason() { return reason; }
        public void setReason(String v) { this.reason = v; }
    }

    private java.util.Set<Long> effectiveContractIds() {
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedContractIds() : null;
        if (organizationScopeService.hasFullAccess()) {
            return dataIds == null ? null : new java.util.HashSet<>(dataIds);
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedContractIds(java.time.LocalDate.now()), dataIds);
    }

    private java.util.Set<Long> effectiveEngineerIds() {
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedEngineerIds() : null;
        if (organizationScopeService.hasFullAccess()) {
            return dataIds == null ? null : new java.util.HashSet<>(dataIds);
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedEngineerIds(java.time.LocalDate.now()), dataIds);
    }

    /**
     * 自動更新ドラフトの手動生成（管理者のみ。通常は日次バッチで自動実行される）。
     *
     * @return 生成件数
     */
    @PostMapping("/generate-renewals")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Integer> generateRenewals() {
        return ApiResult.success(contractRenewalService.generateRenewalDrafts());
    }
}
