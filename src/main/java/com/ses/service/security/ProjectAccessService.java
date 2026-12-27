package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Project;
import com.ses.mapper.ProjectMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 案件を「見てよい」範囲と「操作してよい」範囲（#1505）。
 *
 * <ul>
 *   <li>見てよい: 案件は社内で共有するため、tenant 内の全案件。担当データだけに絞る設定の営業は、担当の案件と自分が登録した案件</li>
 *   <li>操作してよい（編集・削除・ポジションの変更）: DataScope と組織scope の範囲。加えて、自分が登録した案件</li>
 * </ul>
 *
 * <p>契約・文書・提案・管理レポート等の範囲は {@link DataScopeService#allowedProjectIds()} のままで、ここでは広げない。
 * tenant の境界（顧客の tenant）は、どの判定でも必ず確かめる。</p>
 */
@Service
@RequiredArgsConstructor
public class ProjectAccessService {

    private static final String MEMBER_ROLE = "要員";

    private final DataScopeService dataScopeService;
    private final OrganizationScopeService organizationScopeService;
    private final TenantOwnershipResolver tenantOwnershipResolver;
    private final ProjectMapper projectMapper;

    /**
     * 見てよい案件のID。null は「tenant 内の全案件」で、tenant の絞り込みは呼び出し側の検索条件が受け持つ。
     */
    public Set<Long> viewableProjectIds() {
        if (isMember()) {
            return Set.of();
        }
        if (!dataScopeService.isSalesDataScoped()) {
            return null;
        }
        Set<Long> ids = new HashSet<>(dataScopeService.allowedProjectIds());
        Long userId = SecurityUtils.currentUserId();
        if (userId != null) {
            ids.addAll(projectMapper.selectIdsCreatedByForTenant(userId, currentTenant()));
        }
        return ids;
    }

    /** 見てよい案件のうち、現在の tenant が所有するもののID。 */
    public Set<Long> viewableOwnedProjectIds() {
        Set<Long> ownedIds = new HashSet<>(tenantOwnershipResolver.resolveProjectIds(currentTenant()));
        Set<Long> viewableIds = viewableProjectIds();
        if (viewableIds != null) {
            ownedIds.retainAll(viewableIds);
        }
        return ownedIds;
    }

    /** 見てよい案件でなければ404。 */
    public void assertViewable(Long projectId) {
        Project project = tenantOwnershipResolver.selectProject(currentTenant(), projectId);
        Set<Long> viewableIds = project == null ? Set.of() : viewableProjectIds();
        if (viewableIds != null && !viewableIds.contains(projectId)) {
            throw notFound();
        }
    }

    /** 編集・削除・ポジションの変更をしてよい案件か。 */
    public boolean isOperable(Long projectId) {
        Project project = tenantOwnershipResolver.selectProject(currentTenant(), projectId);
        return project != null && !operableProjectIds(Set.of(project)).isEmpty();
    }

    /** 編集・削除・ポジションの変更をしてよい案件でなければ404。 */
    public void assertOperable(Long projectId) {
        if (!isOperable(projectId)) {
            throw notFound();
        }
    }

    /** tenant 内で取得済みの案件のうち、操作してよいもののID（一覧用。1件ずつ問い合わせない）。 */
    public Set<Long> operableProjectIds(Collection<? extends Project> tenantProjects) {
        if (tenantProjects.isEmpty() || isMember()) {
            return Set.of();
        }
        Set<Long> dataIds = dataScopeService.isScoped() ? dataScopeService.allowedProjectIds() : null;
        Set<Long> organizationIds = organizationScopeService.hasFullAccess()
                ? null : organizationScopeService.allowedProjectIds(LocalDate.now());
        return tenantProjects.stream()
                .filter(project -> isCreatedByCurrentUser(project)
                        || (dataIds == null || dataIds.contains(project.getId()))
                        && (organizationIds == null || organizationIds.contains(project.getId())))
                .map(Project::getId)
                .collect(Collectors.toSet());
    }

    /**
     * 案件のポジションへ要員を配置してよいか。配置は登録者の例外を持たず、DataScope の範囲だけで決まる
     * （{@code AllocationApiController} の検査と同じ）。
     */
    public boolean isAllocatable(Long projectId) {
        return !dataScopeService.isScoped() || dataScopeService.allowedProjectIds().contains(projectId);
    }

    /** 現在の利用者が登録した案件か。 */
    public boolean isCreatedByCurrentUser(Project project) {
        Long userId = SecurityUtils.currentUserId();
        return userId != null && project != null && userId.equals(project.getCreatedBy());
    }

    private static boolean isMember() {
        return MEMBER_ROLE.equals(SecurityUtils.currentRole());
    }

    private static String currentTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    private static BusinessException notFound() {
        return BusinessException.of(404, "error.scope.notFound");
    }
}
