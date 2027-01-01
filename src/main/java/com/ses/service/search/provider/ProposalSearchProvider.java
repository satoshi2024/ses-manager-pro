package com.ses.service.search.provider;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.search.GlobalSearchResultDTO;
import com.ses.entity.Proposal;
import com.ses.mapper.ProposalMapper;
import com.ses.service.search.GlobalSearchProvider;
import com.ses.service.security.DataScopeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class ProposalSearchProvider implements GlobalSearchProvider {

    @Autowired
    private ProposalMapper proposalMapper;

    @Autowired
    private DataScopeService dataScopeService;

    @Override
    public String getType() {
        return "PROPOSAL";
    }

    @Override
    public String getRequiredActionKey() {
        return "proposal.view";
    }

    @Override
    public List<GlobalSearchResultDTO> search(String query, int maxResults) {
        if (dataScopeService.isScoped()) {
            Set<Long> allowedIds = dataScopeService.allowedProposalIds();
            if (allowedIds == null || allowedIds.isEmpty()) {
                return List.of();
            }
        }

        LambdaQueryWrapper<Proposal> wrapper = new LambdaQueryWrapper<>();
        String keyword = LikeEscape.escape(query);
        String pattern = "%" + keyword + "%";
        // 提案は備考が空のことが多いため、要員名・案件名・顧客名でも探せるようにする（#1766）。
        wrapper.and(w -> w.like(Proposal::getRemarks, keyword)
                .or().apply("EXISTS (SELECT 1 FROM t_engineer e WHERE e.id = t_proposal.engineer_id"
                        + " AND e.deleted_flag = 0 AND e.full_name LIKE {0})", pattern)
                .or().apply("EXISTS (SELECT 1 FROM t_project pj LEFT JOIN m_customer c ON c.id = pj.customer_id"
                        + " WHERE pj.id = t_proposal.project_id AND pj.deleted_flag = 0"
                        + " AND (pj.project_name LIKE {0} OR c.company_name LIKE {0}))", pattern));

        if (dataScopeService.isScoped()) {
            wrapper.in(Proposal::getId, dataScopeService.allowedProposalIds());
        }

        wrapper.orderByDesc(Proposal::getUpdatedAt);

        Page<Proposal> page = proposalMapper.selectPage(new Page<>(1, maxResults), wrapper);
        return page.getRecords().stream().map(p -> GlobalSearchResultDTO.builder()
                .type(getType())
                .id(p.getId())
                .title("提案 ID:" + p.getId())
                .subtitle(p.getRemarks() != null ? p.getRemarks() : "提案")
                .status(p.getStatus())
                .url("/proposal/kanban?proposalId=" + p.getId())
                .updatedAt(p.getUpdatedAt())
                .build()).collect(Collectors.toList());
    }
}
