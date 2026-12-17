package com.ses.service.ai.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.ai.MatchResultDto;
import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.ProjectSkill;
import com.ses.entity.EngineerSkill;
import com.ses.entity.SkillTag;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.entity.BpAvailability;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.MatchScoreCalculator;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@ConditionalOnProperty(name = "ai.provider", havingValue = "rule")
@RequiredArgsConstructor
public class RuleMatchingServiceImpl implements AiMatchingService {

    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProjectSkillMapper projectSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final BpAvailabilityMapper bpAvailabilityMapper;
    private final ObjectMapper objectMapper;
    private final AiMatchingScopeGuard matchingScopeGuard;

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId) {
        return findMatchingProjects(engineerId, matchingScopeGuard.createContext());
    }

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId, CopilotExecutionContext context) {
        if (!matchingScopeGuard.allowsEngineer(engineerId, context)) return Collections.emptyList();
        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer == null || engineer.isResigned()
                || !matchingScopeGuard.sameLegalEntity(engineer.getLegalEntityId(), context)) {
            return Collections.emptyList();
        }

        List<EngineerSkillDetailDto> engSkills = engineerSkillMapper.selectDetailByEngineerId(engineerId);
        Set<Long> engSkillIds = engSkills.stream()
                .map(EngineerSkillDetailDto::getSkillId)
                .collect(Collectors.toSet());

        LambdaQueryWrapper<Project> pWrapper = new LambdaQueryWrapper<Project>()
                .eq(Project::getStatus, "募集中")
                .eq(Project::getLegalEntityId, engineer.getLegalEntityId());
        Set<Long> allowedProjectIds = matchingScopeGuard.allowedProjectIds(context);
        if (allowedProjectIds != null) {
            if (allowedProjectIds.isEmpty()) return Collections.emptyList();
            pWrapper.in(Project::getId, allowedProjectIds);
        }
        List<Project> activeProjects = projectMapper.selectList(pWrapper);
        if (activeProjects.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> projectIds = activeProjects.stream().map(Project::getId).collect(Collectors.toList());
        List<ProjectSkill> allProjectSkills = projectSkillMapper.selectList(
                new LambdaQueryWrapper<ProjectSkill>().in(ProjectSkill::getProjectId, projectIds)
        );
        Map<Long, List<ProjectSkill>> psMap = allProjectSkills.stream()
                .collect(Collectors.groupingBy(ProjectSkill::getProjectId));

        List<SkillTag> tags = skillTagMapper.selectList(null);
        Map<Long, String> tagNameMap = tags.stream()
                .collect(Collectors.toMap(SkillTag::getId, SkillTag::getSkillName));

        List<MatchResultDto> results = new ArrayList<>();
        for (Project p : activeProjects) {
            List<ProjectSkill> skills = psMap.getOrDefault(p.getId(), Collections.emptyList());
            Set<Long> mustIds = skills.stream().filter(s -> Integer.valueOf(1).equals(s.getIsMust())).map(ProjectSkill::getSkillId).collect(Collectors.toSet());
            Set<Long> niceIds = skills.stream().filter(s -> Integer.valueOf(0).equals(s.getIsMust())).map(ProjectSkill::getSkillId).collect(Collectors.toSet());

            BigDecimal pMin = p.getUnitPriceMin() != null ? p.getUnitPriceMin() : null;
            BigDecimal pMax = p.getUnitPriceMax() != null ? p.getUnitPriceMax() : null;

            BigDecimal ePrice = engineer.getExpectedUnitPrice() != null ? engineer.getExpectedUnitPrice() : null;
            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, engSkillIds, pMin, pMax,
                    ePrice, p.getStartDate(), engineer.getAvailableDate()
            );

            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setProjectId(p.getId());
            dto.setProjectName(p.getProjectName());
            dto.setProposedPrice(engineer.getExpectedUnitPrice() != null ? engineer.getExpectedUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setReason(buildProjectReason(score, mustIds, tagNameMap));
            dto.setSellingPoints(buildEngineerSellingPoints(engSkills));
            results.add(dto);
        }

        results.sort((a, b) -> Integer.compare(b.getScore(), a.getScore()));
        if (results.size() > 10) results = results.subList(0, 10);

        // S17-P2-04: t_ai_log.request_params へのエンティティID書き込みを停止
        return results;
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId) {
        return findMatchingEngineers(projectId, matchingScopeGuard.createContext());
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId, CopilotExecutionContext context) {
        if (!matchingScopeGuard.allowsProject(projectId, context)) return Collections.emptyList();
        Project project = projectMapper.selectById(projectId);
        if (project == null || !matchingScopeGuard.sameLegalEntity(project.getLegalEntityId(), context)) {
            return Collections.emptyList();
        }

        List<ProjectSkill> pSkills = projectSkillMapper.selectList(
                new LambdaQueryWrapper<ProjectSkill>().eq(ProjectSkill::getProjectId, projectId)
        );
        Set<Long> mustIds = pSkills.stream().filter(s -> Integer.valueOf(1).equals(s.getIsMust())).map(ProjectSkill::getSkillId).collect(Collectors.toSet());
        Set<Long> niceIds = pSkills.stream().filter(s -> Integer.valueOf(0).equals(s.getIsMust())).map(ProjectSkill::getSkillId).collect(Collectors.toSet());

        LambdaQueryWrapper<Engineer> eWrapper = new LambdaQueryWrapper<Engineer>()
                .in(Engineer::getStatus, Arrays.asList("Bench", "提案中"))
                .isNull(Engineer::getResignedAt)
                .eq(Engineer::getLegalEntityId, project.getLegalEntityId());
        Set<Long> allowedEngineerIds = matchingScopeGuard.allowedEngineerIds(context);
        if (allowedEngineerIds != null) {
            if (allowedEngineerIds.isEmpty()) return Collections.emptyList();
            eWrapper.in(Engineer::getId, allowedEngineerIds);
        }
        List<Engineer> candidates = engineerMapper.selectList(eWrapper);
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> engineerIds = candidates.stream().map(Engineer::getId).collect(Collectors.toList());
        List<EngineerSkill> allEngSkills = engineerSkillMapper.selectList(
                new LambdaQueryWrapper<EngineerSkill>().in(EngineerSkill::getEngineerId, engineerIds)
        );
        Map<Long, Set<Long>> esMap = allEngSkills.stream()
                .collect(Collectors.groupingBy(EngineerSkill::getEngineerId, Collectors.mapping(EngineerSkill::getSkillId, Collectors.toSet())));

        List<SkillTag> tags = skillTagMapper.selectList(null);
        Map<Long, String> tagNameMap = tags.stream()
                .collect(Collectors.toMap(SkillTag::getId, SkillTag::getSkillName));

        List<MatchResultDto> results = new ArrayList<>();
        for (Engineer e : candidates) {
            Set<Long> eSkills = esMap.getOrDefault(e.getId(), Collections.emptySet());

            BigDecimal pMin = project.getUnitPriceMin() != null ? project.getUnitPriceMin() : null;
            BigDecimal pMax = project.getUnitPriceMax() != null ? project.getUnitPriceMax() : null;

            BigDecimal ePrice = e.getExpectedUnitPrice() != null ? e.getExpectedUnitPrice() : null;
            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, eSkills, pMin, pMax,
                    ePrice, project.getStartDate(), e.getAvailableDate()
            );

            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setEngineerId(e.getId());
            dto.setEngineerName(e.getFullName());
            dto.setProposedPrice(e.getExpectedUnitPrice() != null ? e.getExpectedUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setReason(buildEngineerReason(score, mustIds, tagNameMap));
            dto.setSellingPoints(buildEngineerSellingPointsDirect(allEngSkills.stream().filter(s -> s.getEngineerId().equals(e.getId())).collect(Collectors.toList()), tagNameMap));
            results.add(dto);
        }

        // --- BpAvailability の検索 (提案可能のみ) ---
        LambdaQueryWrapper<BpAvailability> bpWrapper = new LambdaQueryWrapper<BpAvailability>()
                .eq(BpAvailability::getStatus, "提案可能")
                .eq(BpAvailability::getLegalEntityId, project.getLegalEntityId());
        List<BpAvailability> externalBps = bpAvailabilityMapper.selectList(bpWrapper);
        
        Map<String, Long> tagNameReverseMap = new HashMap<>();
        for (Map.Entry<Long, String> entry : tagNameMap.entrySet()) {
            tagNameReverseMap.put(entry.getValue().toLowerCase(), entry.getKey());
        }

        for (BpAvailability bp : externalBps) {
            if (!matchingScopeGuard.allowsBp(bp, project, context)) continue;
            Set<Long> bpSkills = new HashSet<>();
            try {
                if (bp.getSkillsJson() != null) {
                    List<String> skillNames = objectMapper.readValue(bp.getSkillsJson(), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
                    for (String name : skillNames) {
                        Long tagId = tagNameReverseMap.get(name.toLowerCase());
                        if (tagId != null) {
                            bpSkills.add(tagId);
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("Failed to parse skills for BpAvailability: " + bp.getId(), ex);
            }

            BigDecimal pMin = project.getUnitPriceMin() != null ? project.getUnitPriceMin() : null;
            BigDecimal pMax = project.getUnitPriceMax() != null ? project.getUnitPriceMax() : null;

            BigDecimal bpPrice = bp.getUnitPrice() != null ? new BigDecimal(bp.getUnitPrice()) : null;
            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, bpSkills, pMin, pMax,
                    bpPrice, project.getStartDate(), bp.getAvailableFrom()
            );

            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setBpAvailabilityId(bp.getId());
            dto.setIsExternalBp(true);
            dto.setEngineerName("[BP] " + (bp.getInitialName() != null ? bp.getInitialName() : "不明"));
            dto.setProposedPrice(bp.getUnitPrice() != null ? bp.getUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setReason(buildEngineerReason(score, mustIds, tagNameMap));
            dto.setSellingPoints(bp.getRemarks() != null ? bp.getRemarks() : "外部要員（BP）");
            results.add(dto);
        }

        results.sort((a, b) -> Integer.compare(b.getScore(), a.getScore()));
        if (results.size() > 10) results = results.subList(0, 10);

        // S17-P2-04: t_ai_log.request_params へのエンティティID書き込みを停止
        return results;
    }

    private String buildProjectReason(MatchScore score, Set<Long> mustIds, Map<Long, String> tagNameMap) {
        StringBuilder sb = new StringBuilder();
        int matched = score.getMatchedMustIds().size();
        int totalMust = mustIds.size();
        if (totalMust > 0) {
            sb.append(String.format("必須スキル %d/%d 充足", matched, totalMust));
            if (!score.getMissingMustIds().isEmpty()) {
                String missingNames = score.getMissingMustIds().stream().map(id -> tagNameMap.getOrDefault(id, "不明")).collect(Collectors.joining(", "));
                sb.append(String.format(" (不足: %s)", missingNames));
            }
            sb.append("。");
        } else {
            sb.append("必須スキル指定なし。");
        }

        if (score.getPriceScore() == 20) {
            sb.append("単価レンジ内。");
        } else {
            sb.append("単価レンジ外。");
        }

        if (score.getDateScore() == 10) {
            sb.append("稼動可能日OK。");
        }

        return sb.toString();
    }

    private String buildEngineerReason(MatchScore score, Set<Long> mustIds, Map<Long, String> tagNameMap) {
        return buildProjectReason(score, mustIds, tagNameMap);
    }

    private String buildEngineerSellingPoints(List<EngineerSkillDetailDto> engSkills) {
        return engSkills.stream()
                .filter(s -> s.getExperienceYears() != null && s.getExperienceYears() >= 3)
                .map(s -> s.getSkillName() + "(" + s.getExperienceYears() + "年)")
                .collect(Collectors.joining(", "));
    }

    private String buildEngineerSellingPointsDirect(List<EngineerSkill> engSkills, Map<Long, String> tagNameMap) {
        return engSkills.stream()
                .filter(s -> s.getExperienceYears() != null && s.getExperienceYears() >= 3)
                .map(s -> tagNameMap.getOrDefault(s.getSkillId(), "不明") + "(" + s.getExperienceYears() + "年)")
                .collect(Collectors.joining(", "));
    }

}
