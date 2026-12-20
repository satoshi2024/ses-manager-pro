package com.ses.service.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.ProjectSkill;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 要員×案件の規則マッチスコア（#724 AI-02）。
 *
 * <p>提案の下書き応答（{@code ProposalDraftDto.matchScore}）と提案の保存値
 * （{@code t_proposal.ai_match_score}）は、AI応答や画面から送られた値ではなく
 * 必ずこの規則計算（{@link MatchScoreCalculator}）の値を使う。採点入力の集め方を
 * 1か所に置き、経路ごとに同じ要員×案件で別のスコアが出ないようにする。</p>
 */
@Component
@RequiredArgsConstructor
public class ProposalRuleScoreCalculator {

    private final EngineerMapper engineerMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProjectMapper projectMapper;
    private final ProjectSkillMapper projectSkillMapper;

    /** 要員・案件のどちらかが無い（未指定・不存在）場合は計算できないため空を返す。 */
    public Optional<MatchScore> calculate(Long engineerId, Long projectId) {
        if (engineerId == null || projectId == null) {
            return Optional.empty();
        }
        Engineer engineer = engineerMapper.selectById(engineerId);
        Project project = projectMapper.selectById(projectId);
        if (engineer == null || project == null) {
            return Optional.empty();
        }
        return Optional.of(calculate(engineer, project));
    }

    public MatchScore calculate(Engineer engineer, Project project) {
        List<EngineerSkillDetailDto> engSkills =
                engineerSkillMapper.selectDetailByEngineerId(engineer.getId());
        Set<Long> engSkillIds = engSkills.stream()
                .map(EngineerSkillDetailDto::getSkillId)
                .collect(Collectors.toSet());
        List<ProjectSkill> pSkills = projectSkillMapper.selectList(
                new LambdaQueryWrapper<ProjectSkill>().eq(ProjectSkill::getProjectId, project.getId()));
        Set<Long> mustIds = pSkills.stream()
                .filter(s -> Integer.valueOf(1).equals(s.getIsMust()))
                .map(ProjectSkill::getSkillId)
                .collect(Collectors.toSet());
        Set<Long> niceIds = pSkills.stream()
                .filter(s -> Integer.valueOf(0).equals(s.getIsMust()))
                .map(ProjectSkill::getSkillId)
                .collect(Collectors.toSet());
        // 単価は円のまま渡す（MatchScoreCalculator は円で採点する）。万円へ丸めて渡すと
        // 他のマッチング経路と採点が食い違い、同じ要員×案件で別のスコアが出てしまう。
        return MatchScoreCalculator.calculate(
                mustIds, niceIds, engSkillIds,
                project.getUnitPriceMin(), project.getUnitPriceMax(),
                engineer.getExpectedUnitPrice(), project.getStartDate(), engineer.getAvailableDate());
    }
}
