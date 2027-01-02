package com.ses.service.search.provider;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Engineer;
import com.ses.mapper.EngineerMapper;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.security.DataScopeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class EngineerSearchProvider implements GlobalSearchProvider {

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private DataScopeService dataScopeService;

    /** 休職中表示（#1160）。未配線のテストでは判定を省く。 */
    @Autowired(required = false)
    private com.ses.service.lifecycle.EngineerOnLeaveResolver onLeaveResolver;

    @Override
    public String getType() {
        return "ENGINEER";
    }

    @Override
    public String getRequiredActionKey() {
        return "engineer.view";
    }

    @Override
    public List<GlobalSearchResultDTO> search(String query, int maxResults) {
        if (dataScopeService.isScoped()) {
            Set<Long> allowedIds = dataScopeService.allowedEngineerIds();
            if (allowedIds == null || allowedIds.isEmpty()) {
                return List.of();
            }
        }

        LambdaQueryWrapper<Engineer> wrapper = new LambdaQueryWrapper<>();
        wrapper.isNull(Engineer::getResignedAt).apply(com.ses.common.constant.StatusConstants.ENGINEER_NOT_INTERNAL_SQL);
        wrapper.and(w -> w.like(Engineer::getFullName, LikeEscape.escape(query))
                .or().like(Engineer::getFullNameKana, LikeEscape.escape(query)));

        if (dataScopeService.isScoped()) {
            wrapper.in(Engineer::getId, dataScopeService.allowedEngineerIds());
        }

        wrapper.orderByDesc(Engineer::getUpdatedAt);

        Page<Engineer> page = engineerMapper.selectPage(new Page<>(1, maxResults), wrapper);
        java.util.Set<Long> onLeaveIds = java.util.Set.of();
        if (onLeaveResolver != null && !page.getRecords().isEmpty()) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
            if (tenantId == null) {
                tenantId = com.ses.common.util.SecurityUtils.currentTenantId();
            }
            onLeaveIds = onLeaveResolver.onLeaveEngineerIds(tenantId,
                    page.getRecords().stream().map(Engineer::getId).collect(Collectors.toList()));
        }
        java.util.Set<Long> leaveIds = onLeaveIds;
        return page.getRecords().stream().map(e -> GlobalSearchResultDTO.builder()
                .type(getType())
                .id(e.getId())
                .title(e.getFullName())
                .subtitle(e.getEmploymentType() != null ? e.getEmploymentType() : "要員")
                .status(leaveIds.contains(e.getId()) ? "休職中" : e.getStatus())
                .url("/engineer/detail?id=" + e.getId())
                .updatedAt(e.getUpdatedAt())
                .build()).collect(Collectors.toList());
    }
}
