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
import com.ses.service.ai.AiAllowlistFields;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayRequest;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.MatchScoreCalculator;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
// #657 AiExecutionGateway経由でprovider非依存。外部provider（gemini / openai-compatible）で共用する。
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'gemini'.equalsIgnoreCase('${ai.provider:mock}') || 'openai-compatible'.equalsIgnoreCase('${ai.provider:mock}')")
@RequiredArgsConstructor
public class GeminiMatchingServiceImpl implements AiMatchingService {

    /** #658 AI説明を付ける上位件数の上限。候補全件へAIを呼ばないための呼び出し回数上限でもある。 */
    static final int MAX_AI_EXPLANATIONS = 10;

    /** ルール採点済み候補。AI呼び出しは上位へ絞った後でのみ行う。 */
    private record ScoredCandidate(MatchResultDto dto, Map<String, Object> fields, int ruleScore) {
    }

    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProjectSkillMapper projectSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final BpAvailabilityMapper bpAvailabilityMapper;
    private final ObjectMapper objectMapper;
    private final AiMatchingScopeGuard matchingScopeGuard;
    private final AiExecutionGateway aiExecutionGateway;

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

        List<ScoredCandidate> candidates = new ArrayList<>();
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
            candidates.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.engineer(engineer, null),
                    AiAllowlistFields.project(p),
                    Map.of("engineerSkill.skillName", engSkills.stream()
                            .map(EngineerSkillDetailDto::getSkillName)
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    AiAllowlistFields.ruleScore(score)), score.getTotalScore()));
        }

        // S17-P2-04: t_ai_log.request_params へのエンティティID書き込みを停止
        return explainTopCandidates(candidates, context);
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

        List<ScoredCandidate> scored = new ArrayList<>();

        // 内部要員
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
            scored.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.engineer(e, null),
                    AiAllowlistFields.project(project),
                    Map.of("engineerSkill.skillName", eSkills.stream()
                            .map(id -> tagNameMap.getOrDefault(id, ""))
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    AiAllowlistFields.ruleScore(score)), score.getTotalScore()));
        }

        // BpAvailability (BP要員)
        LambdaQueryWrapper<BpAvailability> bpWrapper = new LambdaQueryWrapper<BpAvailability>()
                .eq(BpAvailability::getStatus, "提案可能")
                .eq(BpAvailability::getLegalEntityId, project.getLegalEntityId());
        List<BpAvailability> externalBps = bpAvailabilityMapper.selectList(bpWrapper);
        
        for (BpAvailability bp : externalBps) {
            if (!matchingScopeGuard.allowsBp(bp, project, context)) continue;
            Set<Long> bpSkills = new HashSet<>();
            try {
                if (bp.getSkillsJson() != null) {
                    List<String> skillNames = objectMapper.readValue(bp.getSkillsJson(), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
                    for (String name : skillNames) {
                        for (Map.Entry<Long, String> entry : tagNameMap.entrySet()) {
                            if (entry.getValue().equalsIgnoreCase(name)) {
                                bpSkills.add(entry.getKey());
                                break;
                            }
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
            scored.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.bp(bp, bpSkills.stream()
                            .map(id -> tagNameMap.getOrDefault(id, ""))
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    AiAllowlistFields.project(project),
                    AiAllowlistFields.ruleScore(score)), score.getTotalScore()));
        }

        // S17-P2-04: t_ai_log.request_params へのエンティティID書き込みを停止
        return explainTopCandidates(scored, context);
    }

    /**
     * #658 ルールスコア上位 {@link #MAX_AI_EXPLANATIONS} 件へ絞ってからAI説明を付ける。
     * 候補全件（案件132件・要員308人）への逐次呼び出しが120秒で504になり、画面が諦めた後も
     * 課金が続いたため、呼び出し回数をここで有界にする。並行化はしない: tenant/scope contextは
     * thread束縛であり、別threadへ移すと認可境界を壊す。1件の失敗は fillMatchExplanation 内で
     * その候補だけの失敗表示に閉じ、他の候補を落とさない。
     */
    private List<MatchResultDto> explainTopCandidates(List<ScoredCandidate> scored,
                                                        CopilotExecutionContext context) {
        List<ScoredCandidate> top = scored.stream()
                .sorted((a, b) -> Integer.compare(b.ruleScore(), a.ruleScore()))
                .limit(MAX_AI_EXPLANATIONS)
                .toList();
        List<MatchResultDto> results = new ArrayList<>();
        for (ScoredCandidate candidate : top) {
            MatchResultDto dto = candidate.dto();
            fillMatchExplanation(dto, candidate.fields(), candidate.ruleScore(), context);
            results.add(dto);
        }
        results.sort((a, b) -> Integer.compare(b.getScore(), a.getScore()));
        return results;
    }

    private void fillMatchExplanation(MatchResultDto dto, Map<String, Object> fields, int defaultScore,
                                      CopilotExecutionContext context) {
        try {
            AiGatewayResult result = aiExecutionGateway.execute(AiGatewayRequest.legacyMatching(context)
                    .trustedInstruction("""
                            あなたはSES営業アシスタントです。提示された要員・案件情報のみを根拠に
                            （内部用語や項目名を出力に含めないでください）
                            マッチ理由とアピールポイントをJSONで返してください。HTMLは禁止です。
                            {"reason":"...","sellingPoints":"...","score":0}
                            """)
                    .allowlistedFields(fields)
                    .persistRun(false)
                    .requireJson(true)
                    .build());
            parseAiResponseIntoDto(result.getText(), dto, defaultScore);
        } catch (Exception e) {
            log.warn("AI match explanation failed: category=PIPELINE_ERROR safety=REDACTED");
            dto.setReason("AI解析に失敗しました");
            dto.setSellingPoints("アピールポイントの生成に失敗しました");
        }
    }

    private void parseAiResponseIntoDto(String aiResponse, MatchResultDto dto, int defaultScore) {
        try {
            // Remove markdown code blocks if present
            if (aiResponse.startsWith("```json")) {
                aiResponse = aiResponse.substring(7);
            } else if (aiResponse.startsWith("```")) {
                aiResponse = aiResponse.substring(3);
            }
            if (aiResponse.endsWith("```")) {
                aiResponse = aiResponse.substring(0, aiResponse.length() - 3);
            }
            aiResponse = aiResponse.trim();
            
            com.fasterxml.jackson.databind.JsonNode root = objectMapper.readTree(aiResponse);
            if (root.has("reason")) {
                dto.setReason(root.get("reason").asText());
            }
            if (root.has("sellingPoints")) {
                dto.setSellingPoints(root.get("sellingPoints").asText());
            }
            if (root.has("score")) {
                dto.setScore(root.get("score").asInt());
            }
        } catch (Exception e) {
            log.warn("AI response parse failed: category=PARSE_ERROR responseBytes={} safety=REDACTED",
                    responseByteLength(aiResponse));
            dto.setReason("AIによる理由生成結果の解析に失敗しました");
            dto.setSellingPoints("解析失敗");
        }
    }

    private static int responseByteLength(String response) {
        return response == null ? 0
                : response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

}
