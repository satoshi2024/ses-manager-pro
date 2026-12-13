package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Locale;

/**
 * 資産貸与・ライセンス割当の貸与先（要員／社内ユーザー）の実在確認（#293）。
 *
 * <p>外部アカウント参照登録（{@code ExternalAccountServiceImpl}）と同じく、
 * 存在しないIDや他tenantのIDへの貸与・割当を拒否する。tenant文脈がある
 * API経路ではtenant一致まで確認し、他tenantの実在有無は漏らさず
 * 「貸与先が見つかりません」で統一する。tenant文脈の無い内部呼出では
 * 実在確認だけを行う（API経路はtenant文脈必須のfilterを通る）。
 */
@Component
@RequiredArgsConstructor
public class AssetAssigneeValidator {

    private final EngineerMapper engineerMapper;
    private final SysUserMapper sysUserMapper;

    /**
     * 貸与先区分を正規化し、貸与先の実在（tenant文脈があればtenant一致も）を確認する。
     *
     * @return 正規化した貸与先区分（ENGINEER / USER）
     */
    public String validateAndNormalize(String assigneeType, Long assigneeId) {
        if (!StringUtils.hasText(assigneeType) || assigneeId == null) {
            throw BusinessException.of(400, "error.asset.assigneeRequired");
        }
        String normalizedType = assigneeType.trim().toUpperCase(Locale.ROOT);
        String tenantId = currentTenantIdOrNull();
        boolean exists = switch (normalizedType) {
            case "ENGINEER" -> tenantId != null
                    ? engineerMapper.selectByIdForTenant(assigneeId, tenantId) != null
                    : engineerMapper.selectById(assigneeId) != null;
            case "USER" -> tenantId != null
                    ? sysUserMapper.selectByIdAndTenant(assigneeId, tenantId) != null
                    : sysUserMapper.selectById(assigneeId) != null;
            default -> throw BusinessException.of(400, "error.asset.assigneeTypeInvalid");
        };
        if (!exists) {
            throw BusinessException.of(400, "error.asset.assigneeNotFound");
        }
        return normalizedType;
    }

    private String currentTenantIdOrNull() {
        String tenantId = AccountingTenantContextHolder.getExplicitTenantId();
        if (!StringUtils.hasText(tenantId)) {
            tenantId = SecurityUtils.currentTenantId();
        }
        return StringUtils.hasText(tenantId) ? tenantId.trim() : null;
    }
}
