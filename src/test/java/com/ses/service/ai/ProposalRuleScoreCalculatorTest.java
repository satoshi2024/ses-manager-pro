package com.ses.service.ai;

import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.ProjectSkill;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #724 AI-02: 提案の保存スコア・下書きスコアの正本である規則計算。 */
class ProposalRuleScoreCalculatorTest {

    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private final EngineerSkillMapper engineerSkillMapper = mock(EngineerSkillMapper.class);
    private final ProjectMapper projectMapper = mock(ProjectMapper.class);
    private final ProjectSkillMapper projectSkillMapper = mock(ProjectSkillMapper.class);
    private final ProposalRuleScoreCalculator calculator = new ProposalRuleScoreCalculator(
            engineerMapper, engineerSkillMapper, projectMapper, projectSkillMapper);

    @Test
    void 要員と案件からMatchScoreCalculatorと同じ規則スコアを返す() {
        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setExpectedUnitPrice(new BigDecimal("800000"));
        Project project = new Project();
        project.setId(2L);
        project.setUnitPriceMin(new BigDecimal("700000"));
        project.setUnitPriceMax(new BigDecimal("900000"));
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillId(10L);
        ProjectSkill must = new ProjectSkill();
        must.setSkillId(10L);
        must.setIsMust(1);
        when(engineerMapper.selectById(1L)).thenReturn(engineer);
        when(projectMapper.selectById(2L)).thenReturn(project);
        when(engineerSkillMapper.selectDetailByEngineerId(1L)).thenReturn(List.of(skill));
        when(projectSkillMapper.selectList(any())).thenReturn(List.of(must));

        MatchScore score = calculator.calculate(1L, 2L).orElseThrow();

        // 必須50 + 尚可20（案件に尚可なし） + 単価20（範囲内） + 稼働日5（未登録）
        assertThat(score.getTotalScore()).isEqualTo(95);
        assertThat(score.getTotalScore()).isEqualTo(MatchScoreCalculator.calculate(
                java.util.Set.of(10L), java.util.Set.of(), java.util.Set.of(10L),
                project.getUnitPriceMin(), project.getUnitPriceMax(),
                engineer.getExpectedUnitPrice(), null, null).getTotalScore());
    }

    @Test
    void 要員や案件が無い場合は計算せず空を返す() {
        assertThat(calculator.calculate(null, 2L)).isEmpty();
        assertThat(calculator.calculate(1L, null)).isEmpty();
        when(engineerMapper.selectById(1L)).thenReturn(null);
        when(projectMapper.selectById(2L)).thenReturn(new Project());
        assertThat(calculator.calculate(1L, 2L)).isEmpty();
    }
}
