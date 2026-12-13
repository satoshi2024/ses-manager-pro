package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 資産貸与・ライセンス割当の貸与先（要員／社内ユーザー）の実在・法人範囲確認（#293）。
 *
 * <p>外部アカウント参照登録（{@code ExternalAccountServiceImpl.assertAssigneeInScope}）と
 * 同じく、存在しないID・他tenantのID・現在法人文脈の範囲外の貸与先への貸与・割当を
 * 拒否する。tenant文脈があるAPI経路ではtenant一致まで確認し、他tenantの実在有無は
 * 漏らさず「貸与先が見つかりません」で統一する。tenant文脈の無い内部呼出では
 * 実在確認だけを行う（API経路はtenant文脈必須のfilterを通る）。
 *
 * <p>法人範囲は資産スコープ（{@code AssetScopeServiceImpl}）の全件アクセス規則に合わせ、
 * 管理者/HRは全法人、それ以外のロールは現在法人（
 * {@code LegalEntityContextService.requireCurrentLegalEntityId} で一意に解決できない
 * 場合はfail-closed）だけを許可する。要員の法人は {@code legalEntityId}、社内ユーザーの
 * 法人は所属組織の法人（外部アカウントと同じ
 * {@code AttendanceScopeMapper.selectLegalEntityIdsByUser}）で判定する。
 * 法人未設定の旧要員・所属組織の無い旧ユーザーは、全件アクセスの管理者/HRだけが
 * 貸与でき、それ以外のロールでは範囲外として拒否する。
 */
@Component
@RequiredArgsConstructor
public class AssetAssigneeValidator {

    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.AttendanceScopeMapper attendanceScopeMapper;

    /**
     * 貸与先区分を正規化し、貸与先の実在（tenant文脈があればtenant一致も）と
     * 現在法人文脈の範囲内であることを確認する。
     *
     * @return 正規化した貸与先区分（ENGINEER / USER）
     */
    public String validateAndNormalize(String assigneeType, Long assigneeId) {
        if (!StringUtils.hasText(assigneeType) || assigneeId == null) {
            throw BusinessException.of(400, "error.asset.assigneeRequired");
        }
        String normalizedType = assigneeType.trim().toUpperCase(Locale.ROOT);
        String tenantId = currentTenantIdOrNull();
        Engineer engineer = null;
        SysUser user = null;
        switch (normalizedType) {
            case "ENGINEER" -> engineer = tenantId != null
                    ? engineerMapper.selectByIdForTenant(assigneeId, tenantId)
                    : engineerMapper.selectById(assigneeId);
            case "USER" -> user = tenantId != null
                    ? sysUserMapper.selectByIdAndTenant(assigneeId, tenantId)
                    : sysUserMapper.selectById(assigneeId);
            default -> throw BusinessException.of(400, "error.asset.assigneeTypeInvalid");
        }
        if (engineer == null && user == null) {
            throw BusinessException.of(400, "error.asset.assigneeNotFound");
        }
        assertAssigneeInLegalEntityScope(normalizedType, assigneeId, engineer);
        return normalizedType;
    }

    /** 外部アカウントの assertAssigneeInScope と同じ法人範囲判定。 */
    private void assertAssigneeInLegalEntityScope(String assigneeType, Long assigneeId, Engineer engineer) {
        if (legalEntityContextService == null || attendanceScopeMapper == null) {
            return;
        }
        String role = SecurityUtils.currentRole();
        if (!StringUtils.hasText(role)) {
            // 認証文脈の無い内部呼出は従来どおり実在確認だけ（API経路は認証必須）。
            return;
        }
        boolean fullAccess = "管理者".equals(role) || "HR".equals(role);
        Set<Long> allowedLegalEntityIds;
        if (fullAccess) {
            List<Long> all = attendanceScopeMapper.selectAllLegalEntityIds();
            allowedLegalEntityIds = all == null ? Set.of()
                    : all.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        } else {
            // 現在法人が一意に解決できない場合は fail-closed。
            allowedLegalEntityIds = Set.of(legalEntityContextService.requireCurrentLegalEntityId());
        }
        if ("ENGINEER".equals(assigneeType)) {
            Long legalEntityId = engineer.getLegalEntityId();
            if (legalEntityId == null) {
                if (!fullAccess) {
                    throw BusinessException.of(403, "ASSIGNEE_SCOPE_MISMATCH");
                }
                return;
            }
            if (!allowedLegalEntityIds.contains(legalEntityId)) {
                throw BusinessException.of(403, "ASSIGNEE_SCOPE_MISMATCH");
            }
            return;
        }
        // USER: 所属組織の法人のいずれかが許可範囲に入ること。
        List<Long> legalEntityIds = attendanceScopeMapper.selectLegalEntityIdsByUser(
                assigneeId, legalEntityContextService.requireCurrentDate());
        boolean inScope = legalEntityIds != null && legalEntityIds.stream()
                .filter(Objects::nonNull)
                .anyMatch(allowedLegalEntityIds::contains);
        boolean unknownScope = legalEntityIds == null
                || legalEntityIds.stream().allMatch(Objects::isNull);
        if (!inScope && !(fullAccess && unknownScope)) {
            throw BusinessException.of(403, "ASSIGNEE_SCOPE_MISMATCH");
        }
    }

    private String currentTenantIdOrNull() {
        String tenantId = AccountingTenantContextHolder.getExplicitTenantId();
        if (!StringUtils.hasText(tenantId)) {
            tenantId = SecurityUtils.currentTenantId();
        }
        return StringUtils.hasText(tenantId) ? tenantId.trim() : null;
    }
}
