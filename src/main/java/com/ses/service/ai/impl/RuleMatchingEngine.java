package com.ses.service.ai.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.StatusConstants;
import com.ses.dto.ai.MatchResultDto;
import com.ses.dto.ai.MatchScore;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSkill;
import com.ses.entity.Project;
import com.ses.entity.Customer;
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
import com.ses.service.ai.MatchScoreCalculator;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * マッチングの規則部分（候補検索・採点・理由・アピールポイント）の唯一の実装（#724 AI-05）。
 *
 * <p>provider によらず常にこの部品で候補と規則スコアを決める。外部 AI は、用途許可
 * （{@code ai.ordinary-external-send.matching}）がある場合に {@link GeminiMatchingServiceImpl} が
 * 理由・アピールポイントの文章だけを上書きする。スコアと並び順はここで確定し、AI では変えない
 * （#724 AI-04）。</p>
 *
 * <p>候補 DTO には規則の理由・アピールポイントと {@code aiExplanationAvailable=false} を入れて返す。
 * AI 説明を付けない場合（未許可・失敗）はそのまま表示できる。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RuleMatchingEngine {

    /** 返す候補の上限（規則スコア上位）。AI 説明の呼び出し回数上限も兼ねる。 */
    static final int MAX_CANDIDATES = 10;

    /**
     * BP 要員の提案可能状態。状態値の定数は {@link StatusConstants} に無いためここに置く。
     * 正本は BpAvailability の状態遷移（未確認→提案可能→失効／要員化済）で、
     * PortalBpServiceImpl.AVAILABILITY_ACTIVE と同じ値であること。
     */
    static final String BP_STATUS_PROPOSABLE = "提案可能";

    /**
     * 規則採点済み候補。fields は AI 説明を付ける場合だけ使う allow-list 送信項目。
     * priceVerdict は AI 説明が単価判定と矛盾していないかの後処理検査に使う（#834）。
     */
    record ScoredCandidate(MatchResultDto dto, Map<String, Object> fields, int ruleScore,
                           MatchScore.PriceVerdict priceVerdict) {
    }

    private final EngineerMapper engineerMapper;
    private final ProjectMapper projectMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProjectSkillMapper projectSkillMapper;
    private final SkillTagMapper skillTagMapper;
    private final BpAvailabilityMapper bpAvailabilityMapper;
    private final ObjectMapper objectMapper;
    private final AiMatchingScopeGuard matchingScopeGuard;
    private final CustomerMapper customerMapper;

    /** 要員→案件。規則スコア降順で上位 {@link #MAX_CANDIDATES} 件。 */
    List<ScoredCandidate> findMatchingProjects(Long engineerId, CopilotExecutionContext context) {
        if (!matchingScopeGuard.allowsEngineer(engineerId, context)) return List.of();
        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer == null || engineer.isResigned()
                || !matchingScopeGuard.sameLegalEntity(engineer.getLegalEntityId(), context)) {
            return List.of();
        }

        List<EngineerSkillDetailDto> engSkills = engineerSkillMapper.selectDetailByEngineerId(engineerId);
        Set<Long> engSkillIds = engSkills.stream()
                .map(EngineerSkillDetailDto::getSkillId)
                .collect(Collectors.toSet());

        LambdaQueryWrapper<Project> pWrapper = new LambdaQueryWrapper<Project>()
                .eq(Project::getStatus, StatusConstants.PROJECT_RECRUITING)
                .eq(Project::getLegalEntityId, engineer.getLegalEntityId());
        Set<Long> allowedProjectIds = matchingScopeGuard.allowedProjectIds(context);
        if (allowedProjectIds != null) {
            if (allowedProjectIds.isEmpty()) return List.of();
            pWrapper.in(Project::getId, allowedProjectIds);
        }
        List<Project> activeProjects = projectMapper.selectList(pWrapper);
        if (activeProjects.isEmpty()) {
            return List.of();
        }

        List<Long> projectIds = activeProjects.stream().map(Project::getId).collect(Collectors.toList());
        List<ProjectSkill> allProjectSkills = projectSkillMapper.selectList(
                new LambdaQueryWrapper<ProjectSkill>().in(ProjectSkill::getProjectId, projectIds)
        );
        Map<Long, List<ProjectSkill>> psMap = allProjectSkills.stream()
                .collect(Collectors.groupingBy(ProjectSkill::getProjectId));

        Map<Long, String> tagNameMap = tagNameMap();
        // #879 案件名に含まれる顧客名を伏せるため、候補案件の顧客名をまとめて解決する。
        Map<Long, List<String>> customerNames = customerNamesByCustomerId(activeProjects);

        List<ScoredCandidate> candidates = new ArrayList<>();
        for (Project p : activeProjects) {
            List<ProjectSkill> skills = psMap.getOrDefault(p.getId(), Collections.emptyList());
            Set<Long> mustIds = mustSkillIds(skills);
            Set<Long> niceIds = niceSkillIds(skills);

            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, engSkillIds, p.getUnitPriceMin(), p.getUnitPriceMax(),
                    engineer.getExpectedUnitPrice(), p.getStartDate(), engineer.getAvailableDate()
            );
            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setProjectId(p.getId());
            dto.setProjectName(p.getProjectName());
            dto.setProposedPrice(engineer.getExpectedUnitPrice() != null
                    ? engineer.getExpectedUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setScoreBreakdown(breakdown(score));
            dto.setReason(buildReason(score, mustIds, tagNameMap));
            dto.setSellingPoints(buildSellingPoints(engSkills));
            dto.setAiExplanationAvailable(false);
            candidates.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.engineer(engineer, null),
                    AiAllowlistFields.project(p, (p.getCustomerId() == null ? List.<String>of()
                            : customerNames.getOrDefault(p.getCustomerId(), List.of()))
                            .toArray(String[]::new)),
                    Map.of("engineerSkill.skillName", engSkills.stream()
                            .map(EngineerSkillDetailDto::getSkillName)
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    // #1212 案件スキル（必須・歓迎）を渡し、必須が無い案件では充足率を渡さない。
                    AiAllowlistFields.projectSkills(skillNames(mustIds, tagNameMap),
                            skillNames(niceIds, tagNameMap)),
                    AiAllowlistFields.ruleScore(score, engineer.getExpectedUnitPrice(),
                            p.getUnitPriceMin(), p.getUnitPriceMax(), !skillNames(mustIds, tagNameMap).isEmpty())),
                    score.getTotalScore(), score.getPriceVerdict()));
        }
        return topCandidates(candidates);
    }

    /** 案件→要員（内部要員＋BP 要員）。規則スコア降順で上位 {@link #MAX_CANDIDATES} 件。 */
    List<ScoredCandidate> findMatchingEngineers(Long projectId, CopilotExecutionContext context) {
        if (!matchingScopeGuard.allowsProject(projectId, context)) return List.of();
        Project project = projectMapper.selectById(projectId);
        if (project == null || !matchingScopeGuard.sameLegalEntity(project.getLegalEntityId(), context)) {
            return List.of();
        }

        List<ProjectSkill> pSkills = projectSkillMapper.selectList(
                new LambdaQueryWrapper<ProjectSkill>().eq(ProjectSkill::getProjectId, projectId)
        );
        Set<Long> mustIds = mustSkillIds(pSkills);
        Set<Long> niceIds = niceSkillIds(pSkills);

        // 要員状態の正本は StatusConstants（Engineer.status: 稼動中／退場予定／Bench／提案中）。
        // 提案できる待機・提案中の要員だけを候補にする。
        LambdaQueryWrapper<Engineer> eWrapper = new LambdaQueryWrapper<Engineer>()
                .in(Engineer::getStatus,
                        List.of(StatusConstants.ENGINEER_BENCH, StatusConstants.ENGINEER_PROPOSING))
                .isNull(Engineer::getResignedAt)
                .eq(Engineer::getLegalEntityId, project.getLegalEntityId());
        Set<Long> allowedEngineerIds = matchingScopeGuard.allowedEngineerIds(context);
        if (allowedEngineerIds != null) {
            if (allowedEngineerIds.isEmpty()) return List.of();
            eWrapper.in(Engineer::getId, allowedEngineerIds);
        }
        List<Engineer> candidates = engineerMapper.selectList(eWrapper);
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<Long> engineerIds = candidates.stream().map(Engineer::getId).collect(Collectors.toList());
        List<EngineerSkill> allEngSkills = engineerSkillMapper.selectList(
                new LambdaQueryWrapper<EngineerSkill>().in(EngineerSkill::getEngineerId, engineerIds)
        );
        Map<Long, Set<Long>> esMap = allEngSkills.stream()
                .collect(Collectors.groupingBy(EngineerSkill::getEngineerId,
                        Collectors.mapping(EngineerSkill::getSkillId, Collectors.toSet())));
        Map<Long, List<EngineerSkill>> skillsByEngineer = allEngSkills.stream()
                .collect(Collectors.groupingBy(EngineerSkill::getEngineerId));

        Map<Long, String> tagNameMap = tagNameMap();
        // #879 案件名に含まれる顧客名を伏せる。
        String[] customerNames = customerNamesOf(project);

        List<ScoredCandidate> scored = new ArrayList<>();
        for (Engineer e : candidates) {
            Set<Long> eSkills = esMap.getOrDefault(e.getId(), Collections.emptySet());
            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, eSkills, project.getUnitPriceMin(), project.getUnitPriceMax(),
                    e.getExpectedUnitPrice(), project.getStartDate(), e.getAvailableDate()
            );
            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setEngineerId(e.getId());
            dto.setEngineerName(e.getFullName());
            dto.setProposedPrice(e.getExpectedUnitPrice() != null
                    ? e.getExpectedUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setScoreBreakdown(breakdown(score));
            dto.setReason(buildReason(score, mustIds, tagNameMap));
            dto.setSellingPoints(buildSellingPointsDirect(
                    skillsByEngineer.getOrDefault(e.getId(), List.of()), tagNameMap));
            dto.setAiExplanationAvailable(false);
            scored.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.engineer(e, null),
                    AiAllowlistFields.project(project, customerNames),
                    Map.of("engineerSkill.skillName", eSkills.stream()
                            .map(id -> tagNameMap.getOrDefault(id, ""))
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    AiAllowlistFields.projectSkills(skillNames(mustIds, tagNameMap),
                            skillNames(niceIds, tagNameMap)),
                    AiAllowlistFields.ruleScore(score, e.getExpectedUnitPrice(),
                            project.getUnitPriceMin(), project.getUnitPriceMax(), !skillNames(mustIds, tagNameMap).isEmpty())),
                    score.getTotalScore(), score.getPriceVerdict()));
        }

        // --- BpAvailability の検索 (提案可能のみ) ---
        LambdaQueryWrapper<BpAvailability> bpWrapper = new LambdaQueryWrapper<BpAvailability>()
                .eq(BpAvailability::getStatus, BP_STATUS_PROPOSABLE)
                .eq(BpAvailability::getLegalEntityId, project.getLegalEntityId());
        List<BpAvailability> externalBps = bpAvailabilityMapper.selectList(bpWrapper);

        Map<String, Long> tagNameReverseMap = new HashMap<>();
        for (Map.Entry<Long, String> entry : tagNameMap.entrySet()) {
            tagNameReverseMap.put(entry.getValue().toLowerCase(), entry.getKey());
        }

        for (BpAvailability bp : externalBps) {
            if (!matchingScopeGuard.allowsBp(bp, project, context)) continue;
            Set<Long> bpSkills = parseBpSkillIds(bp, tagNameReverseMap);

            BigDecimal bpPrice = bp.getUnitPrice() != null ? new BigDecimal(bp.getUnitPrice()) : null;
            MatchScore score = MatchScoreCalculator.calculate(
                    mustIds, niceIds, bpSkills, project.getUnitPriceMin(), project.getUnitPriceMax(),
                    bpPrice, project.getStartDate(), bp.getAvailableFrom()
            );
            if (score.isExcluded()) continue;

            MatchResultDto dto = new MatchResultDto();
            dto.setBpAvailabilityId(bp.getId());
            dto.setIsExternalBp(true);
            dto.setEngineerName("[BP] " + (bp.getInitialName() != null ? bp.getInitialName() : "不明"));
            dto.setProposedPrice(bp.getUnitPrice() != null ? bp.getUnitPrice().intValue() : null);
            dto.setScore(score.getTotalScore());
            dto.setScoreBreakdown(breakdown(score));
            dto.setReason(buildReason(score, mustIds, tagNameMap));
            // #724 AI-10: BP の備考（自由文）をそのまま表示しない。保有スキルの規則要約にする。
            dto.setSellingPoints(buildBpSellingPoints(bpSkills, tagNameMap));
            dto.setAiExplanationAvailable(false);
            scored.add(new ScoredCandidate(dto, AiAllowlistFields.merge(
                    AiAllowlistFields.bp(bp, bpSkills.stream()
                            .map(id -> tagNameMap.getOrDefault(id, ""))
                            .filter(n -> n != null && !n.isBlank())
                            .collect(Collectors.joining(","))),
                    AiAllowlistFields.project(project, customerNames),
                    AiAllowlistFields.projectSkills(skillNames(mustIds, tagNameMap),
                            skillNames(niceIds, tagNameMap)),
                    AiAllowlistFields.ruleScore(score, bpPrice,
                            project.getUnitPriceMin(), project.getUnitPriceMax(), !skillNames(mustIds, tagNameMap).isEmpty())),
                    score.getTotalScore(), score.getPriceVerdict()));
        }
        return topCandidates(scored);
    }

    /** 案件の顧客名（会社名・フリガナ）。解決できなければ空（案件名はそのまま）。 */
    private String[] customerNamesOf(Project project) {
        if (project == null || project.getCustomerId() == null) {
            return new String[0];
        }
        Customer customer = customerMapper.selectById(project.getCustomerId());
        return customer == null ? new String[0]
                : new String[]{customer.getCompanyName(), customer.getCompanyNameKana()};
    }

    /** 候補案件群の顧客名をcustomerIdごとにまとめて解決する（N+1回避）。 */
    private Map<Long, List<String>> customerNamesByCustomerId(List<Project> projects) {
        Set<Long> customerIds = projects.stream().map(Project::getCustomerId)
                .filter(id -> id != null).collect(Collectors.toSet());
        if (customerIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> names = new HashMap<>();
        List<Customer> customers = customerMapper.selectBatchIds(customerIds);
        for (Customer customer : customers == null ? List.<Customer>of() : customers) {
            names.put(customer.getId(),
                    List.of(customer.getCompanyName() == null ? "" : customer.getCompanyName(),
                            customer.getCompanyNameKana() == null ? "" : customer.getCompanyNameKana()));
        }
        return names;
    }

    /** 規則スコア降順（同点は検索順を保つ安定ソート）で上位だけを返す。 */
    /** 総合点の内訳（#1849）。配点は {@link MatchScoreCalculator} と同じ（必須50・尚可20・単価20・稼働日10）。 */
    private static List<MatchResultDto.ScoreItem> breakdown(MatchScore score) {
        return List.of(
                new MatchResultDto.ScoreItem("must", score.getMustScore(), 50),
                new MatchResultDto.ScoreItem("nice", score.getNiceScore(), 20),
                new MatchResultDto.ScoreItem("price", score.getPriceScore(), 20),
                new MatchResultDto.ScoreItem("date", score.getDateScore(), 10));
    }

    private List<ScoredCandidate> topCandidates(List<ScoredCandidate> candidates) {
        candidates.sort((a, b) -> Integer.compare(b.ruleScore(), a.ruleScore()));
        if (candidates.size() > MAX_CANDIDATES) {
            return new ArrayList<>(candidates.subList(0, MAX_CANDIDATES));
        }
        return candidates;
    }

    private Set<Long> parseBpSkillIds(BpAvailability bp, Map<String, Long> tagNameReverseMap) {
        Set<Long> bpSkills = new HashSet<>();
        try {
            if (bp.getSkillsJson() != null) {
                List<String> skillNames = objectMapper.readValue(bp.getSkillsJson(),
                        new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
                        });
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
        return bpSkills;
    }

    private Map<Long, String> tagNameMap() {
        List<SkillTag> tags = skillTagMapper.selectList(null);
        return tags.stream().collect(Collectors.toMap(SkillTag::getId, SkillTag::getSkillName));
    }

    /** スキルID集合を表示名の一覧へ（名前が解決できないIDは落とす）。 */
    private static List<String> skillNames(Set<Long> skillIds, Map<Long, String> tagNameMap) {
        return skillIds.stream()
                .map(tagNameMap::get)
                .filter(n -> n != null && !n.isBlank())
                .toList();
    }

    private static Set<Long> mustSkillIds(List<ProjectSkill> skills) {
        return skills.stream().filter(s -> Integer.valueOf(1).equals(s.getIsMust()))
                .map(ProjectSkill::getSkillId).collect(Collectors.toSet());
    }

    private static Set<Long> niceSkillIds(List<ProjectSkill> skills) {
        return skills.stream().filter(s -> Integer.valueOf(0).equals(s.getIsMust()))
                .map(ProjectSkill::getSkillId).collect(Collectors.toSet());
    }

    /**
     * 規則の理由文。単価は範囲内／範囲外／単価未登録の3通りに分ける（#724 AI-10）。
     * 未登録（希望単価または案件レンジが空）を「レンジ外」と表示しない。
     */
    static String buildReason(MatchScore score, Set<Long> mustIds, Map<Long, String> tagNameMap) {
        StringBuilder sb = new StringBuilder();
        int matched = score.getMatchedMustIds().size();
        int totalMust = mustIds.size();
        if (totalMust > 0) {
            sb.append(String.format("必須スキル %d/%d 充足", matched, totalMust));
            if (!score.getMissingMustIds().isEmpty()) {
                String missingNames = score.getMissingMustIds().stream()
                        .map(id -> tagNameMap.getOrDefault(id, "不明")).collect(Collectors.joining(", "));
                sb.append(String.format(" (不足: %s)", missingNames));
            }
            sb.append("。");
        } else {
            sb.append("必須スキル指定なし。");
        }

        if (!score.isPriceRegistered()) {
            sb.append("単価未登録。");
        } else if (score.isPriceInRange()) {
            sb.append("単価レンジ内。");
        } else {
            sb.append("単価レンジ外。");
        }

        if (score.getDateScore() == 10) {
            sb.append("稼動可能日OK。");
        }
        return sb.toString();
    }

    private String buildSellingPoints(List<EngineerSkillDetailDto> engSkills) {
        return engSkills.stream()
                .filter(s -> s.getExperienceYears() != null && s.getExperienceYears() >= 3)
                .map(s -> s.getSkillName() + "(" + s.getExperienceYears() + "年)")
                .collect(Collectors.joining(", "));
    }

    private String buildSellingPointsDirect(List<EngineerSkill> engSkills, Map<Long, String> tagNameMap) {
        return engSkills.stream()
                .filter(s -> s.getExperienceYears() != null && s.getExperienceYears() >= 3)
                .map(s -> tagNameMap.getOrDefault(s.getSkillId(), "不明") + "(" + s.getExperienceYears() + "年)")
                .collect(Collectors.joining(", "));
    }

    /** BP 要員のアピールポイントは備考原文ではなく保有スキルの要約にする（#724 AI-10）。 */
    private String buildBpSellingPoints(Set<Long> bpSkills, Map<Long, String> tagNameMap) {
        String skills = bpSkills.stream()
                .map(id -> tagNameMap.getOrDefault(id, ""))
                .filter(n -> n != null && !n.isBlank())
                .sorted()
                .collect(Collectors.joining(", "));
        return skills.isEmpty() ? "外部要員（BP）" : "保有スキル: " + skills;
    }
}
