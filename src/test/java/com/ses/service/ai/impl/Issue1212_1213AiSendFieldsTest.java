package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.StatusConstants;
import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSkill;
import com.ses.entity.Project;
import com.ses.entity.ProjectSkill;
import com.ses.entity.SkillTag;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.ai.AiAllowlistFields;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.AiPiiMasker;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1212 AIマッチング説明へ案件スキルを渡す／必須無しでは充足率を渡さない。
 * #1213 客先向け提案文へ規則判定・希望単価・社内状態を渡さず、提案単価だけを渡す。
 */
class Issue1212_1213AiSendFieldsTest {

    // ---------- #1212 送信項目の組み立て ----------

    @Test
    void 案件スキルは必須と歓迎に分けて渡す() {
        Map<String, Object> fields = AiAllowlistFields.projectSkills(
                List.of("Spring Boot", "Java"), List.of("AWS"));
        assertThat(fields.get("projectSkill.mustSkillNames")).isEqualTo("Java,Spring Boot");
        assertThat(fields.get("projectSkill.niceSkillNames")).isEqualTo("AWS");
        // allowlist（mask）を通っても落ちない。
        assertThat(AiPiiMasker.mask(fields)).containsAllEntriesOf(fields);
    }

    @Test
    void 必須スキルが無い案件では指定なしと明示する() {
        Map<String, Object> fields = AiAllowlistFields.projectSkills(List.of(), List.of("JavaScript"));
        assertThat(fields.get("projectSkill.mustSkillNames")).isEqualTo("必須スキル指定なし");
        assertThat(fields.get("projectSkill.niceSkillNames")).isEqualTo("JavaScript");
    }

    @Test
    void 必須スキルが無い案件では充足率を渡さない() {
        MatchScore score = new MatchScore();
        score.setTotalScore(80);
        score.setMustCoverage(1.0);
        Map<String, Object> withoutMust = AiAllowlistFields.ruleScore(score,
                BigDecimal.valueOf(600_000), BigDecimal.valueOf(500_000),
                BigDecimal.valueOf(650_000), false);
        assertThat(withoutMust).doesNotContainKey("ruleScore.mustCoverage");
        // 規則スコア自体は従来どおり渡す（計算・並び順は変えない）。
        assertThat(withoutMust.get("ruleScore.total")).isEqualTo(80);

        Map<String, Object> withMust = AiAllowlistFields.ruleScore(score,
                BigDecimal.valueOf(600_000), BigDecimal.valueOf(500_000),
                BigDecimal.valueOf(650_000), true);
        assertThat(withMust.get("ruleScore.mustCoverage")).isEqualTo(1.0);
    }

    @Test
    void 必須無し案件の候補送信項目に充足率が無く案件スキルがある() {
        // #1212 再現条件: 案件スキルは JavaScript（必須チェック無し）、要員は Java・Spring Boot。
        Map<String, Object> fields = matchingFields(List.of(projectSkill(3L, 0)));
        assertThat(fields.get("projectSkill.mustSkillNames")).isEqualTo("必須スキル指定なし");
        assertThat(fields.get("projectSkill.niceSkillNames")).isEqualTo("JavaScript");
        assertThat(fields).doesNotContainKey("ruleScore.mustCoverage");
        assertThat(String.valueOf(fields.get("engineerSkill.skillName")))
                .contains("Java").contains("Spring Boot");
    }

    @Test
    void 必須あり案件の候補送信項目に必須スキルと充足率がある() {
        Map<String, Object> fields = matchingFields(List.of(
                projectSkill(1L, 1), projectSkill(3L, 0)));
        assertThat(fields.get("projectSkill.mustSkillNames")).isEqualTo("Java");
        assertThat(fields.get("projectSkill.niceSkillNames")).isEqualTo("JavaScript");
        assertThat(fields).containsKey("ruleScore.mustCoverage");
    }

    // ---------- #1213 客先向け提案文の送信項目 ----------

    @Test
    void 客先向け要員項目に希望単価と社内状態が無い() {
        Engineer engineer = new Engineer();
        engineer.setInitialName("Y.T");
        engineer.setStatus(StatusConstants.ENGINEER_BENCH);
        engineer.setExpectedUnitPrice(BigDecimal.valueOf(900_000));
        EngineerSkillDetailDto skill = new EngineerSkillDetailDto();
        skill.setSkillName("Java");

        Map<String, Object> fields = AiAllowlistFields.engineerForClientProposal(
                engineer, List.of(skill));
        assertThat(fields).doesNotContainKeys("engineer.status", "engineer.expectedUnitPrice");
        assertThat(String.valueOf(fields)).doesNotContain("Bench").doesNotContain("900000");
        assertThat(fields.get("engineer.initialName")).isEqualTo("Y.T");
        assertThat(fields.get("engineerSkill.skillName")).isEqualTo("Java");
        // 内部向け（マッチング・チャット）は従来どおり。
        assertThat(AiAllowlistFields.engineer(engineer, List.of(skill)))
                .containsKeys("engineer.status", "engineer.expectedUnitPrice");
    }

    @Test
    void 客先向け案件項目に単価レンジが無い() {
        Project project = new Project();
        project.setProjectName("画面改修");
        project.setUnitPriceMin(BigDecimal.valueOf(500_000));
        project.setUnitPriceMax(BigDecimal.valueOf(750_000));

        Map<String, Object> fields = AiAllowlistFields.projectForClientProposal(project);
        assertThat(fields).doesNotContainKeys("project.unitPriceMin", "project.unitPriceMax");
        assertThat(String.valueOf(fields)).doesNotContain("750000").doesNotContain("500000");
        assertThat(AiAllowlistFields.project(project))
                .containsKeys("project.unitPriceMin", "project.unitPriceMax");
    }

    @Test
    void 提案単価は入力時だけ渡し未入力では渡さない() {
        Map<String, Object> entered = AiAllowlistFields.proposalPrice(BigDecimal.valueOf(780_000));
        assertThat(entered.get("proposal.proposedUnitPrice"))
                .isEqualTo(BigDecimal.valueOf(780_000));
        assertThat(AiPiiMasker.mask(entered)).containsAllEntriesOf(entered);
        assertThat(AiAllowlistFields.proposalPrice(null)).isEmpty();
        assertThat(AiAllowlistFields.proposalPrice(BigDecimal.ZERO)).isEmpty();
    }

    @Test
    void 提案文の指示は規則判定でなく提案単価だけを書かせる() {
        Engineer engineer = new Engineer();
        engineer.setInitialName("Y.T");
        String entered = ProposalDraftServiceImpl.proposalInstruction(
                engineer, BigDecimal.valueOf(780_000));
        assertThat(entered).contains("提案単価")
                .doesNotContain("規則判定のとおり");
        String unentered = ProposalDraftServiceImpl.proposalInstruction(engineer, null);
        assertThat(unentered).contains("単価・金額には一切触れない")
                .doesNotContain("規則判定のとおり");
    }

    // ---------- fixture ----------

    private ProjectSkill projectSkill(Long skillId, int isMust) {
        ProjectSkill ps = new ProjectSkill();
        ps.setProjectId(10L);
        ps.setSkillId(skillId);
        ps.setIsMust(isMust);
        return ps;
    }

    /** 案件10（JavaScript歓迎のみ等）×要員1（Java・Spring Boot）の候補送信項目。 */
    private Map<String, Object> matchingFields(List<ProjectSkill> projectSkills) {
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        ProjectMapper projectMapper = mock(ProjectMapper.class);
        EngineerSkillMapper engineerSkillMapper = mock(EngineerSkillMapper.class);
        ProjectSkillMapper projectSkillMapper = mock(ProjectSkillMapper.class);
        SkillTagMapper skillTagMapper = mock(SkillTagMapper.class);
        BpAvailabilityMapper bpMapper = mock(BpAvailabilityMapper.class);
        AiMatchingScopeGuard guard = mock(AiMatchingScopeGuard.class);
        CopilotExecutionContext context = mock(CopilotExecutionContext.class);

        Project project = new Project();
        project.setId(10L);
        project.setProjectName("架空保険 画面改修");
        project.setLegalEntityId(7L);
        project.setUnitPriceMin(BigDecimal.valueOf(500_000));
        project.setUnitPriceMax(BigDecimal.valueOf(650_000));
        project.setStartDate(LocalDate.of(2026, 2, 1));
        when(projectMapper.selectById(10L)).thenReturn(project);
        when(projectSkillMapper.selectList(any())).thenReturn(projectSkills);

        Engineer engineer = new Engineer();
        engineer.setId(1L);
        engineer.setFullName("要員1");
        engineer.setStatus(StatusConstants.ENGINEER_BENCH);
        engineer.setLegalEntityId(7L);
        engineer.setExpectedUnitPrice(BigDecimal.valueOf(600_000));
        engineer.setAvailableDate(LocalDate.of(2026, 1, 1));
        when(engineerMapper.selectList(any())).thenReturn(List.of(engineer));
        EngineerSkill java = new EngineerSkill();
        java.setEngineerId(1L);
        java.setSkillId(1L);
        java.setExperienceYears(5);
        EngineerSkill spring = new EngineerSkill();
        spring.setEngineerId(1L);
        spring.setSkillId(2L);
        spring.setExperienceYears(3);
        when(engineerSkillMapper.selectList(any())).thenReturn(List.of(java, spring));

        when(skillTagMapper.selectList(any())).thenReturn(List.of(
                tag(1L, "Java"), tag(2L, "Spring Boot"), tag(3L, "JavaScript")));
        when(bpMapper.selectList(any())).thenReturn(List.of());
        when(guard.allowsProject(10L, context)).thenReturn(true);
        when(guard.sameLegalEntity(7L, context)).thenReturn(true);
        when(guard.allowedEngineerIds(context)).thenReturn(null);

        RuleMatchingEngine engine = new RuleMatchingEngine(engineerMapper, projectMapper,
                engineerSkillMapper, projectSkillMapper, skillTagMapper, bpMapper,
                new ObjectMapper(), guard, mock(CustomerMapper.class));
        List<RuleMatchingEngine.ScoredCandidate> candidates =
                engine.findMatchingEngineers(10L, context);
        assertThat(candidates).hasSize(1);
        return candidates.get(0).fields();
    }

    private SkillTag tag(Long id, String name) {
        SkillTag tag = new SkillTag();
        tag.setId(id);
        tag.setSkillName(name);
        return tag;
    }
}
