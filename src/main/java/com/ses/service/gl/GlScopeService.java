package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.OrganizationUnit;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.service.security.LegalEntityContextService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 会計帳簿の tenant と法人スコープを一元検証するサービス。
 *
 * <p>管理者は tenant 内の全法人を選択でき、マネージャー・閲覧専用（gl-viewer）は
 * 自身が所属する組織の法人だけへアクセスできる。他法人のデータ指定は 403 で拒否する。</p>
 */
@Service
@RequiredArgsConstructor
public class GlScopeService {

    private final LegalEntityContextService legalEntityContextService;
    private final AttendanceScopeMapper attendanceScopeMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final Clock clock;

    public record LegalEntityOption(Long legalEntityId, String name) {
    }

    /** 現在の security-bound tenant ID。 */
    public String requireTenantId() {
        return legalEntityContextService.requireTenantId();
    }

    /** 現在ユーザーID。 */
    public Long currentUserId() {
        return SecurityUtils.currentUserId();
    }

    /** 現在ユーザーの表示名（履歴スナップショット用）。 */
    public String currentUserName() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof com.ses.config.LoginUser loginUser
                && loginUser.getSysUser() != null && loginUser.getSysUser().getRealName() != null
                && !loginUser.getSysUser().getRealName().isBlank()) {
            return loginUser.getSysUser().getRealName();
        }
        if (auth != null && auth.getPrincipal() instanceof com.ses.config.OidcLoginUser oidcUser
                && oidcUser.getSysUser() != null && oidcUser.getSysUser().getRealName() != null
                && !oidcUser.getSysUser().getRealName().isBlank()) {
            return oidcUser.getSysUser().getRealName();
        }
        String username = SecurityUtils.currentUsername();
        return username != null ? username : "system";
    }

    /** 管理者ロールか。 */
    public boolean isAdmin() {
        return "管理者".equals(SecurityUtils.currentRole());
    }

    /** 現在ユーザーが閲覧・操作できる法人ID一覧。 */
    public List<Long> allowedLegalEntityIds() {
        requireTenantId();
        String role = SecurityUtils.currentRole();
        if (role == null || role.isBlank()) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        LocalDate asOf = LocalDate.now(clock);
        List<Long> ids;
        if ("管理者".equals(role)) {
            ids = attendanceScopeMapper.selectAllLegalEntityIds();
        } else {
            Long userId = SecurityUtils.currentUserId();
            if (userId == null) {
                throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
            }
            ids = attendanceScopeMapper.selectLegalEntityIdsByUser(userId, asOf);
        }
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
    }

    /** 画面の法人セレクタ用一覧。 */
    public List<LegalEntityOption> allowedLegalEntities() {
        List<Long> ids = allowedLegalEntityIds();
        if (ids.isEmpty()) {
            return List.of();
        }
        List<OrganizationUnit> units = organizationUnitMapper.selectList(
                new LambdaQueryWrapper<OrganizationUnit>()
                        .in(OrganizationUnit::getLegalEntityId, ids)
                        .orderByAsc(OrganizationUnit::getId));
        Map<Long, String> names = new LinkedHashMap<>();
        for (Long id : ids) {
            names.put(id, "法人 #" + id);
        }
        if (units != null) {
            for (OrganizationUnit unit : units) {
                if (unit.getLegalEntityId() != null && unit.getName() != null && !unit.getName().isBlank()) {
                    // 親の無い組織（最上位）または先頭組織を表示名に採用する
                    names.putIfAbsent(unit.getLegalEntityId(), unit.getName());
                    if (unit.getParentId() == null) {
                        names.put(unit.getLegalEntityId(), unit.getName());
                    }
                }
            }
        }
        return ids.stream()
                .map(id -> new LegalEntityOption(id, names.getOrDefault(id, "法人 #" + id)))
                .sorted(Comparator.comparing(LegalEntityOption::legalEntityId))
                .toList();
    }

    /**
     * 指定された法人IDへのアクセス可否を検証して返す。
     * 未指定時は許可法人が 1 件ならその法人を返し、複数ある場合は先頭（選択必須のAPIでは呼び出し側で明示）。
     */
    public Long requireLegalEntityAccess(Long requestedLegalEntityId) {
        List<Long> allowed = allowedLegalEntityIds();
        if (allowed.isEmpty()) {
            throw BusinessException.of(403, LegalEntityContextService.NOT_ASSIGNED_KEY);
        }
        if (requestedLegalEntityId == null) {
            return allowed.get(0);
        }
        if (!allowed.contains(requestedLegalEntityId)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        return requestedLegalEntityId;
    }

    /** 既存レコードの tenant / legal_entity が一致し、現在ユーザーの許可範囲にあることを検証する。 */
    public void assertEntityAccess(String recordTenantId, Long recordLegalEntityId) {
        String tenantId = requireTenantId();
        if (!Objects.equals(tenantId, recordTenantId)) {
            throw BusinessException.of(403, "TENANT_CONTEXT_MISMATCH");
        }
        requireLegalEntityAccess(recordLegalEntityId);
    }
}
