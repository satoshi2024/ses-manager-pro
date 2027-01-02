package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.Engineer;
import com.ses.service.EngineerService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * エンジニアAPIコントローラー
 */
@RestController
@RequestMapping("/api/engineers")
@RequiredArgsConstructor
public class EngineerApiController {

    private static final java.util.Set<String> ENGINEER_STATUSES =
            java.util.Set.of("稼動中", "Bench", "提案中", "退場予定");

    private final EngineerService engineerService;
    private final com.ses.service.EngineerSalesService engineerSalesService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.ProposalService proposalService;
    private final com.ses.service.RetentionRiskService retentionRiskService;
    private final com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    private final com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;
    private final com.ses.mapper.EngineerMapper engineerMapper;
    private final com.ses.service.EngineerBpRegistrationService engineerBpRegistrationService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 休職中判定（#1160）。未配線のテストスライスでは判定を省く。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.lifecycle.EngineerOnLeaveResolver onLeaveResolver;

    private java.util.Set<Long> onLeaveIds(java.util.Collection<Long> engineerIds) {
        return onLeaveResolver == null ? java.util.Set.of()
                : onLeaveResolver.onLeaveEngineerIds(currentTenant(), engineerIds);
    }

    /**
     * エンジニア一覧（ページネーション）
     */
    @GetMapping
    public ApiResult<Page<com.ses.dto.engineer.EngineerListDto>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String fullName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String employmentType,
            @RequestParam(required = false) java.util.List<Long> skillIds,
            @RequestParam(required = false) Long salesUserId,
            @RequestParam(required = false) String riskLevel,
            @RequestParam(required = false) Boolean accountLinked,
            @RequestParam(required = false) Boolean includeResigned) {

        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防ぐ（旧 defaultSize 1000 はそのまま引き継ぐ）
        Page<Engineer> page = PageUtils.safePage(current, size, 1000L);
        if (org.springframework.util.StringUtils.hasText(status) && !ENGINEER_STATUSES.contains(status)) {
            // MySQL/H2のENUM比較差に依存せず、未知値は安全に0件へ正規化する。
            return ApiResult.success(new Page<>(page.getCurrent(), page.getSize(), 0));
        }
        java.util.Set<Long> allowedIds = effectiveEngineerIds();
        if (allowedIds != null && allowedIds.isEmpty()) {
            return ApiResult.success(new Page<>(current, size, 0));
        }

        // 退社済みは既定で外す。「退社済みを表示」は管理者・人事だけが効く（#697）。
        boolean includeResignedEffective =
                com.ses.service.security.ResignedEngineerVisibility.includeResigned(includeResigned);
        boolean highRiskOnly = "high".equalsIgnoreCase(riskLevel);
        Page<com.ses.dto.engineer.EngineerListDto> dtoPage;
        if (highRiskOnly) {
            // 定着リスクは算出項目のためDBクエリで絞り込めない。上限(1000件)まで取得しメモリ上でフィルタ・ページングする。
            java.util.List<Engineer> all = engineerMapper.selectPageForTenant(
                    new Page<>(1, PageUtils.MAX_PAGE_SIZE), currentTenant(), allowedIds,
                    fullName, status, employmentType, skillIds, salesUserId, accountLinked,
                    includeResignedEffective).getRecords();
            java.util.List<com.ses.dto.engineer.EngineerListDto> filtered = toDtoList(all).stream()
                    .filter(dto -> Boolean.TRUE.equals(dto.getRetentionHighRisk()))
                    .collect(java.util.stream.Collectors.toList());

            long total = filtered.size();
            int fromIndex = (int) Math.min((page.getCurrent() - 1) * page.getSize(), total);
            int toIndex = (int) Math.min(fromIndex + page.getSize(), total);

            dtoPage = new Page<>(page.getCurrent(), page.getSize(), total);
            dtoPage.setRecords(filtered.subList(fromIndex, toIndex));
        } else {
            Page<Engineer> resultPage = engineerMapper.selectPageForTenant(page, currentTenant(), allowedIds,
                    fullName, status, employmentType, skillIds, salesUserId, accountLinked,
                    includeResignedEffective);
            dtoPage = new Page<>(resultPage.getCurrent(), resultPage.getSize(), resultPage.getTotal());
            dtoPage.setRecords(toDtoList(resultPage.getRecords()));
        }

        return ApiResult.success(dtoPage);
    }

    /** Engineer一覧→DTO変換（担当営業・定着リスクスコアを付与） */
    private java.util.List<com.ses.dto.engineer.EngineerListDto> toDtoList(java.util.List<Engineer> engineers) {
        java.util.List<com.ses.dto.engineer.EngineerListDto> dtoList = new java.util.ArrayList<>();
        if (engineers == null || engineers.isEmpty()) {
            return dtoList;
        }
        java.util.List<Long> engineerIds = engineers.stream().map(Engineer::getId).collect(java.util.stream.Collectors.toList());
        java.util.Map<Long, com.ses.dto.engineersales.EngineerPrimarySalesDto> primarySalesMap = engineerSalesService.mapPrimaryByEngineerIds(engineerIds);
        // 定着リスクは一括算出する（1件ずつ呼ぶと一覧表示のたびにN+1）。
        // ここでは要員エンティティを既に持っているので、ID版ではなく実体版を渡して
        // 同じ行の読み直し(selectBatchIds)を1クエリ分省く。
        java.util.Map<Long, com.ses.dto.engineerfollowup.RetentionRiskDto> riskMap =
                retentionRiskService.scoreBatchFor(engineers);
        // 紐付けも一括で引く（1件ずつ findByEngineerId を呼ぶとN+1）。
        java.util.Set<Long> linkedEngineerIds = engineerAccountLinkService.findLinkedEngineerIds(engineerIds);
        java.util.Set<Long> onLeaveIds = onLeaveIds(engineerIds);

        // 生年月日・性別は管理者・HRだけ（#1119）。一覧画面には出ないため、応答にも含めない。
        boolean canViewPii = com.ses.service.security.EngineerPiiVisibility.canView();
        for (Engineer eng : engineers) {
            com.ses.dto.engineer.EngineerListDto dto = new com.ses.dto.engineer.EngineerListDto();
            org.springframework.beans.BeanUtils.copyProperties(eng, dto);
            if (!canViewPii) {
                com.ses.service.security.EngineerPiiVisibility.mask(dto);
            }

            com.ses.dto.engineersales.EngineerPrimarySalesDto primarySales = primarySalesMap.get(eng.getId());
            if (primarySales != null) {
                dto.setPrimarySalesUserId(primarySales.getSalesUserId());
                dto.setPrimarySalesUserName(primarySales.getSalesUserName());
            }

            com.ses.dto.engineerfollowup.RetentionRiskDto risk = riskMap.get(eng.getId());
            if (risk != null) {
                dto.setRetentionRiskScore(risk.getScore());
                dto.setRetentionHighRisk(risk.isHighRisk());
                dto.setRetentionRiskReasons(risk.getReasons());
            }

            dto.setAccountLinked(linkedEngineerIds.contains(eng.getId()));
            dto.setOnLeave(onLeaveIds.contains(eng.getId()));

            dtoList.add(dto);
        }
        return dtoList;
    }

    /**
     * ドロップダウン用要員一覧（軽量化）
     */
    @GetMapping("/options")
    public ApiResult<java.util.List<com.ses.dto.common.OptionDto>> getOptions(
            @RequestParam(defaultValue = "false") boolean includeOnLeave,
            @RequestParam(defaultValue = "false") boolean includeInternal) {
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveEngineerIds();
        if (allowed.isEmpty()) return ApiResult.success(java.util.Collections.emptyList());
        java.util.List<Engineer> engineers = tenantOwnershipResolver.selectEngineers(
                tenantId, allowed, null, null, null);
        if (includeInternal) {
            // 休暇の付与・休暇/経費の代行申請では、社内の利用者本人の行も対象にする（#1757）。
            engineers = new java.util.ArrayList<>(engineers);
            engineerMapper.selectInternalStaffForTenant(tenantId).stream()
                    .filter(e -> allowed.contains(e.getId())).forEach(engineers::add);
        }
        // 休職中は提案・契約等の候補に出さない（#1160。復職完了で戻る）。
        // 資産貸与・アカウント紐付け等、休職中でも対象になり得る画面は includeOnLeave で含める。
        java.util.Set<Long> onLeaveIds = includeOnLeave ? java.util.Set.of() : onLeaveIds(
                engineers.stream().map(Engineer::getId).collect(java.util.stream.Collectors.toList()));
        java.util.List<com.ses.dto.common.OptionDto> options = engineers.stream()
                .filter(e -> !onLeaveIds.contains(e.getId()))
                .map(e -> new com.ses.dto.common.OptionDto(e.getId(), e.getFullName()))
                .collect(java.util.stream.Collectors.toList());
        return ApiResult.success(options);
    }

    /**
     * エンジニア詳細
     */
    @GetMapping("/{id}")
    public ApiResult<Engineer> getById(@PathVariable Long id) {
        assertEngineerVisible(id);
        var entity = tenantOwnershipResolver.selectEngineer(currentTenant(), id);
        if (entity == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        // 生年月日・性別は管理者・HRだけ（#1119）。編集モーダルもこの応答で開くため、ここで伏せる。
        if (!com.ses.service.security.EngineerPiiVisibility.canView()) {
            com.ses.service.security.EngineerPiiVisibility.mask(entity);
        }
        return ApiResult.success(entity);
    }

    /**
     * エンジニア提案履歴取得
     */
    @GetMapping("/{id}/proposal-history")
    public ApiResult<java.util.List<com.ses.dto.proposal.ProposalKanbanDto>> getProposalHistory(@PathVariable Long id) {
        assertEngineerVisible(id);
        return ApiResult.success(proposalService.getProposalHistory(id));
    }

    /**
     * エンジニア登録
     */
    @PostMapping
    public ApiResult<Engineer> save(@Valid @RequestBody com.ses.dto.engineer.EngineerSaveDto engineerDto) {
        Engineer engineer = new Engineer();
        org.springframework.beans.BeanUtils.copyProperties(engineerDto, engineer);
        // 生年月日・性別は管理者・HRが管理する（#1119）。権限の無いロールの送信値は保存しない。
        com.ses.service.security.EngineerPiiVisibility.discardOnCreate(engineer);
        engineer.setLegalEntityId(requireLegalEntityContext().requireCurrentLegalEntityId());
        com.ses.common.util.EntityProtectUtil.protectForCreate(engineer);
        if (com.ses.service.EngineerBpRegistrationService.EMPLOYMENT_TYPE_BP.equals(engineer.getEmploymentType())) {
            engineerBpRegistrationService.save(engineer, engineerDto.getBpCompanyId());
        } else {
            engineerService.save(engineer);
        }
        return ApiResult.success(engineer);
    }

    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id, @Valid @RequestBody com.ses.dto.engineer.EngineerSaveDto engineerDto) {
        Engineer engineer = new Engineer();
        org.springframework.beans.BeanUtils.copyProperties(engineerDto, engineer);
        // BeanUtils は未送信項目の setter も呼ぶため、出現記録は DTO 側のもので上書きする。
        // これで部分送信では未送信の任意項目が保持され、明示的に空にした項目だけ NULL になる。
        engineer.resetPresentAlwaysFields(engineerDto.getPresentAlwaysFields());
        engineer.setId(id);
        assertEngineerVisible(id);
        Engineer existing = tenantOwnershipResolver.selectEngineer(currentTenant(), id);
        if (existing == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        com.ses.service.security.LegalEntityContextService ctx = requireLegalEntityContext();
        ctx.assertCurrent(existing.getLegalEntityId());
        engineer.setLegalEntityId(existing.getLegalEntityId());
        // 伏せられたロール（営業・マネージャー）の保存で生年月日・性別が消えたり
        // 書き換わったりしないよう、送信値を既存値へ差し替える（#1119）。
        // モーダルは空欄を明示的なnullで送るため、未送信保持（#268）だけでは防げない。
        com.ses.service.security.EngineerPiiVisibility.preserveOnUpdate(engineer, existing);
        if (com.ses.service.EngineerBpRegistrationService.EMPLOYMENT_TYPE_BP.equals(engineer.getEmploymentType())) {
            return ApiResult.success(engineerBpRegistrationService.update(
                    engineer, existing.getEmploymentType(), engineerDto.getBpCompanyId()));
        }
        if (com.ses.service.EngineerBpRegistrationService.EMPLOYMENT_TYPE_BP.equals(existing.getEmploymentType())
                && engineer.getEmploymentType() != null && !engineer.getEmploymentType().isBlank()) {
            // BPから外れる編集では所属も同じトランザクションで終わらせる（#1071）。
            // 雇用形態が未送信の部分更新では現値が残るため、所属には触れない。
            return ApiResult.success(engineerBpRegistrationService.updateLeavingBp(engineer));
        }
        return ApiResult.success(engineerService.updateWithStatusGuard(engineer));
    }

    private com.ses.service.security.LegalEntityContextService requireLegalEntityContext() {
        if (legalEntityContextService == null) {
            throw com.ses.common.exception.BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        return legalEntityContextService;
    }

    /**
     * エンジニア削除
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id, @RequestParam Integer version) {
        assertEngineerVisible(id);
        Engineer current = tenantOwnershipResolver.selectEngineer(currentTenant(), id);
        if (current == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        if (!java.util.Objects.equals(current.getVersion(), version)) {
            throw com.ses.common.exception.BusinessException.of(409, "error.common.optimisticLock");
        }
        if (current.getLegalEntityId() == null) {
            throw com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        requireLegalEntityContext().assertCurrent(current.getLegalEntityId());
        boolean success = engineerService.removeById(id, version);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    private java.util.Set<Long> effectiveEngineerIds() {
        String tenantId = currentTenant();
        java.util.Set<Long> ownedIds = new java.util.HashSet<>(tenantOwnershipResolver.resolveEngineerIds(tenantId));
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedEngineerIds() : null;
        if (dataIds != null) ownedIds.retainAll(dataIds);
        if (!organizationScopeService.hasFullAccess()) {
            ownedIds.retainAll(organizationScopeService.allowedEngineerIds(java.time.LocalDate.now()));
        }
        return ownedIds;
    }

    private void assertEngineerVisible(Long id) {
        java.util.Set<Long> allowed = effectiveEngineerIds();
        if (!allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
    }

    private String currentTenant() {
        return com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
    }
}
