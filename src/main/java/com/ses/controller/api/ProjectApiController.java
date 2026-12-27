package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.entity.Project;
import com.ses.dto.project.ProjectListDto;
import com.ses.dto.project.ProjectSaveDto;
import com.ses.service.ProjectService;
import com.ses.mapper.ProjectMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.TenantOwnershipResolver;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

/**
 * 案件APIコントローラー
 */
@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
public class ProjectApiController {

    private final ProjectService projectService;
    private final ProjectMapper projectMapper;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final TenantOwnershipResolver tenantOwnershipResolver;
    private final com.ses.service.security.ProjectAccessService projectAccessService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.ProjectSkillMapper projectSkillMapper;

    /**
     * 案件一覧（ページネーション）
     */
    @GetMapping
    public ApiResult<Page<ProjectListDto>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String projectName,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) String customerName) {
        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防ぐ（旧 defaultSize 1000 はそのまま引き継ぐ）
        Page<ProjectListDto> page = PageUtils.safePage(current, size, 1000L);
        String tenantId = currentTenant();
        // 詳細（getById）と同じ「見てよい案件」で絞る。tenantはmapperの顧客JOINが守る（#1505）。
        java.util.Set<Long> viewableIds = projectAccessService.viewableProjectIds();
        Page<ProjectListDto> result = projectMapper.selectPageWithNames(
                page, projectName, status, customerId, customerName, viewableIds, tenantId);
        if (result != null && result.getRecords() != null && !result.getRecords().isEmpty()) {
            applyAccessFlags(result.getRecords(), tenantId);
        }
        if (result != null && result.getRecords() != null && !result.getRecords().isEmpty() && projectSkillMapper != null) {
            java.util.List<Long> projectIds = result.getRecords().stream()
                    .map(ProjectListDto::getId)
                    .filter(java.util.Objects::nonNull)
                    .toList();
            if (!projectIds.isEmpty()) {
                java.util.Map<Long, java.util.List<com.ses.dto.project.ProjectSkillDetailDto>> grouped =
                        projectSkillMapper.selectDetailsByProjectIdsForTenant(projectIds, tenantId).stream()
                                .collect(java.util.stream.Collectors.groupingBy(
                                        com.ses.dto.project.ProjectSkillDetailDto::getProjectId));
                result.getRecords().forEach(dto ->
                        dto.setSkills(grouped.getOrDefault(dto.getId(), java.util.Collections.emptyList())));
            }
        }
        return ApiResult.success(result);
    }

    /**
     * ドロップダウン用案件一覧（軽量化）
     *
     * @param scope {@code viewable} なら見てよい案件（提案・AIマッチング用。#1505）。省略時は契約・見積・注文・配置と
     *              同じ、組織とDataScopeの範囲
     */
    @GetMapping("/options")
    public ApiResult<java.util.List<com.ses.dto.common.OptionDto>> getOptions(
            @RequestParam(required = false) Long customerId, @RequestParam(required = false) String scope) {
        String tenantId = currentTenant();
        boolean viewable = "viewable".equals(scope);
        java.util.Set<Long> allowedProjects = viewable
                ? projectAccessService.viewableOwnedProjectIds() : effectiveProjectIds(tenantId);
        if (allowedProjects.isEmpty()) {
            return ApiResult.success(java.util.Collections.emptyList());
        }
        if (customerId != null && !viewable && !effectiveCustomerIds(tenantId).contains(customerId)) {
            return ApiResult.success(java.util.Collections.emptyList());
        }
        java.util.List<com.ses.dto.common.OptionDto> options = projectMapper
                .selectByIdsForTenant(tenantId, allowedProjects).stream()
                .filter(p -> customerId == null || customerId.equals(p.getCustomerId()))
                .map(p -> new com.ses.dto.common.OptionDto(p.getId(), p.getProjectName()))
                .collect(java.util.stream.Collectors.toList());
        return ApiResult.success(options);
    }

    /**
     * 案件詳細
     */
    @GetMapping("/{id}")
    public ApiResult<ProjectListDto> getById(@PathVariable Long id) {
        projectAccessService.assertViewable(id);
        String tenantId = currentTenant();
        Project p = tenantOwnershipResolver.selectProject(tenantId, id);
        if (p == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        // #281: 詳細画面で顧客名・要求スキルを表示できるよう、一覧と同じ項目を返す。
        // 顧客名は同一tenantの顧客だけを解決する（assertViewable 済みの案件に限る）。
        ProjectListDto dto = new ProjectListDto();
        org.springframework.beans.BeanUtils.copyProperties(p, dto);
        com.ses.entity.Customer customer = tenantOwnershipResolver.selectCustomer(tenantId, p.getCustomerId());
        dto.setCustomerName(customer != null ? customer.getCompanyName() : null);
        dto.setSkills(projectSkillMapper != null
                ? projectSkillMapper.selectDetailsByProjectIdsForTenant(java.util.List.of(id), tenantId)
                : java.util.Collections.emptyList());
        applyAccessFlags(java.util.List.of(dto), tenantId);
        return ApiResult.success(dto);
    }

    /**
     * 案件登録
     */
    @PostMapping
    public ApiResult<ProjectSaveDto> save(@Valid @RequestBody ProjectSaveDto project) {
        assertCustomerInTenant(project.getCustomerId());
        if (project.getCustomerId() != null) {
            dataScopeService.assertAllowedCustomer(project.getCustomerId());
        }
        projectService.saveProjectWithSkills(project);
        return ApiResult.success(project);
    }

    /**
     * 案件更新
     */
    @PutMapping
    public ApiResult<Boolean> update(@Valid @RequestBody ProjectSaveDto project) {
        // 先にDB上の既存案件を認可する（担当外案件を自分の顧客へ付け替えるIDOR防止 / R3R-32）。
        if (project.getId() == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        projectAccessService.assertOperable(project.getId());
        // 変更後の顧客も現在tenant・担当スコープ内であることを検証する。
        assertCustomerInTenant(project.getCustomerId());
        if (project.getCustomerId() != null && !isOwnProjectWithSameCustomer(project)) {
            dataScopeService.assertAllowedCustomer(project.getCustomerId());
        }
        return ApiResult.success(projectService.updateProjectWithSkills(project));
    }

    /**
     * 案件削除
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id) {
        projectAccessService.assertOperable(id);
        boolean success = projectService.removeById(id);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    /**
     * fullAccessは組織scopeのみを bypass し、tenant ownershipは常に交差する。
     * null（=全tenant無制限）は返さない。
     */
    private java.util.Set<Long> effectiveCustomerIds(String tenantId) {
        java.util.Set<Long> ownedIds = new java.util.HashSet<>(tenantOwnershipResolver.resolveCustomerIds(tenantId));
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedCustomerIds() : null;
        if (dataIds != null) ownedIds.retainAll(dataIds);
        if (!organizationScopeService.hasFullAccess()) {
            ownedIds.retainAll(organizationScopeService.allowedCustomerIds(java.time.LocalDate.now()));
        }
        return ownedIds;
    }

    /**
     * fullAccessは組織scopeのみを bypass し、顧客経由のtenant ownershipは常に交差する。
     */
    private java.util.Set<Long> effectiveProjectIds(String tenantId) {
        java.util.Set<Long> ownedIds = new java.util.HashSet<>(tenantOwnershipResolver.resolveProjectIds(tenantId));
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedProjectIds() : null;
        if (dataIds != null) ownedIds.retainAll(dataIds);
        if (!organizationScopeService.hasFullAccess()) {
            ownedIds.retainAll(organizationScopeService.allowedProjectIds(java.time.LocalDate.now()));
        }
        return ownedIds;
    }

    /** 編集できるか・顧客の詳細を見てよいかを、一覧でも1回の問い合わせでまとめて付ける（#1505）。 */
    private void applyAccessFlags(java.util.List<ProjectListDto> projects, String tenantId) {
        java.util.Set<Long> operableIds = projectAccessService.operableProjectIds(projects);
        java.util.Set<Long> customerIds = effectiveCustomerIds(tenantId);
        projects.forEach(dto -> {
            dto.setOperable(operableIds.contains(dto.getId()));
            dto.setCustomerViewable(dto.getCustomerId() != null && customerIds.contains(dto.getCustomerId()));
        });
    }

    /**
     * 自分が登録した案件を、顧客を変えずに編集する場合か（#1505）。登録後に顧客が自分の範囲から外れても、
     * 登録者は編集できる。顧客を付け替える時は、付け替え先が自分の範囲にあることを確かめる。
     */
    private boolean isOwnProjectWithSameCustomer(ProjectSaveDto project) {
        Project existing = tenantOwnershipResolver.selectProject(currentTenant(), project.getId());
        return projectAccessService.isCreatedByCurrentUser(existing)
                && project.getCustomerId().equals(existing.getCustomerId());
    }

    private void assertCustomerInTenant(Long customerId) {
        if (customerId == null) return;
        if (tenantOwnershipResolver.selectCustomer(currentTenant(), customerId) == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
    }

    private String currentTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
