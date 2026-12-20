package com.ses.service.search.provider;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.BpAvailability;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.stream.Collectors;

@Component
public class BpAvailabilitySearchProvider implements GlobalSearchProvider {

    @Autowired
    private BpAvailabilityMapper bpAvailabilityMapper;

    @Autowired
    private DataScopeService dataScopeService;

    @Override
    public String getType() {
        return "BP_COMPANY";
    }

    @Override
    public String getRequiredActionKey() {
        return "bp-availability.view";
    }

    @Override
    public List<GlobalSearchResultDTO> search(String query, int maxResults) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (dataScopeService.isScoped() && dataScopeService.allowedCustomerIds() != null && dataScopeService.allowedCustomerIds().isEmpty()) {
            return List.of();
        }

        LambdaQueryWrapper<BpAvailability> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(BpAvailability::getTenantId, tenantId);
        wrapper.and(w -> w.like(BpAvailability::getBpCompany, LikeEscape.escape(query))
                .or().like(BpAvailability::getInitialName, LikeEscape.escape(query)));

        wrapper.orderByDesc(BpAvailability::getUpdatedAt);

        Page<BpAvailability> page = bpAvailabilityMapper.selectPage(new Page<>(1, maxResults), wrapper);
        return page.getRecords().stream().map(b -> GlobalSearchResultDTO.builder()
                .type(getType())
                .id(b.getId())
                .title(b.getBpCompany() + " (" + (b.getInitialName() != null ? b.getInitialName() : "") + ")")
                .subtitle(skillsLabel(b.getSkillsJson()))
                .status(b.getStatus())
                .url("/bp-availability/list?id=" + b.getId())
                .updatedAt(b.getUpdatedAt())
                .build()).collect(Collectors.toList());
    }

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * スキルJSONを表示用文字列にする（#321）。
     * {@code ["Java", "Spring Boot"]} は「Java、Spring Boot」とし、JSONとして
     * 読めない値・空は生のJSONを出さず既定文言へ落とす。表示側（common.js）で
     * エスケープされるため、ここでは平文のまま返す。
     */
    static String skillsLabel(String skillsJson) {
        if (skillsJson == null || skillsJson.isBlank()) {
            return "BP要員情報";
        }
        String trimmed = skillsJson.trim();
        if (!trimmed.startsWith("[")) {
            // JSON配列でない平文（旧データ）はそのまま読めるため表示する
            return trimmed;
        }
        try {
            List<String> skills = OBJECT_MAPPER.readValue(trimmed, new TypeReference<List<String>>() {});
            List<String> cleaned = skills.stream()
                    .filter(s -> s != null && !s.isBlank())
                    .map(String::trim)
                    .toList();
            return cleaned.isEmpty() ? "BP要員情報" : String.join("、", cleaned);
        } catch (Exception e) {
            return "BP要員情報";
        }
    }
}
