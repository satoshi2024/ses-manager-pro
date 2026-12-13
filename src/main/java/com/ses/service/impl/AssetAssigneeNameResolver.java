package com.ses.service.impl;

import com.ses.common.util.SecurityUtils;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 資産貸与・外部アカウント紐付け先の表示名解決（#297）。
 *
 * <p>画面に {@code ENGINEER #303} のような内部IDを出さず氏名で表示するため、
 * 要員は氏名、社内ユーザーは実名（無ければユーザー名）を返す。
 * tenant文脈がある経路では他tenantの氏名を出さない（解決できなければ null を返し、
 * 画面側は「要員（名称不明）」等の表示に倒す）。
 */
@Component
@RequiredArgsConstructor
public class AssetAssigneeNameResolver {

    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;

    /** 貸与先1件の表示名。解決できない場合は null。 */
    public String resolve(String assigneeType, Long assigneeId) {
        if (assigneeType == null || assigneeId == null) {
            return null;
        }
        return resolveAll(Set.of(new AssigneeKey(normalize(assigneeType), assigneeId)))
                .get(new AssigneeKey(normalize(assigneeType), assigneeId));
    }

    /** 貸与先の集合を表示名へ一括解決する（要員・ユーザー各1クエリ）。 */
    public Map<AssigneeKey, String> resolveAll(Collection<AssigneeKey> keys) {
        Map<AssigneeKey, String> names = new HashMap<>();
        if (keys == null || keys.isEmpty()) {
            return names;
        }
        Set<Long> engineerIds = new HashSet<>();
        Set<Long> userIds = new HashSet<>();
        for (AssigneeKey key : keys) {
            if (key == null || key.assigneeId() == null) {
                continue;
            }
            if ("ENGINEER".equals(key.assigneeType())) {
                engineerIds.add(key.assigneeId());
            } else if ("USER".equals(key.assigneeType())) {
                userIds.add(key.assigneeId());
            }
        }
        String tenantId = currentTenantIdOrNull();
        if (!engineerIds.isEmpty()) {
            for (Engineer engineer : engineerMapper.selectBatchIds(engineerIds)) {
                if (tenantId != null && !tenantId.equals(engineer.getTenantId())) {
                    continue;
                }
                if (StringUtils.hasText(engineer.getFullName())) {
                    names.put(new AssigneeKey("ENGINEER", engineer.getId()), engineer.getFullName());
                }
            }
        }
        if (!userIds.isEmpty()) {
            for (SysUser user : sysUserMapper.selectBatchIds(userIds)) {
                if (tenantId != null && !tenantId.equals(user.getTenantId())) {
                    continue;
                }
                String displayName = StringUtils.hasText(user.getRealName())
                        ? user.getRealName() : user.getUsername();
                if (StringUtils.hasText(displayName)) {
                    names.put(new AssigneeKey("USER", user.getId()), displayName);
                }
            }
        }
        return names;
    }

    /** 表示名が無いときの区分ラベル（内部コードをそのまま出さない）。 */
    public static String typeLabel(String assigneeType) {
        if (assigneeType == null) {
            return "貸与先";
        }
        return switch (normalize(assigneeType)) {
            case "ENGINEER" -> "要員";
            case "USER" -> "社内ユーザー";
            default -> "貸与先";
        };
    }

    private static String normalize(String assigneeType) {
        return assigneeType == null ? "" : assigneeType.trim().toUpperCase(Locale.ROOT);
    }

    private String currentTenantIdOrNull() {
        String tenantId = AccountingTenantContextHolder.getExplicitTenantId();
        if (!StringUtils.hasText(tenantId)) {
            tenantId = SecurityUtils.currentTenantId();
        }
        return StringUtils.hasText(tenantId) ? tenantId.trim() : null;
    }

    /** 貸与先のキー（区分は正規化済み前提。生成時に正規化する）。 */
    public record AssigneeKey(String assigneeType, Long assigneeId) {
        public AssigneeKey {
            assigneeType = normalize(assigneeType);
        }
    }
}
