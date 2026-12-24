package com.ses.service.survey.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.SurveyCampaign;
import com.ses.entity.SurveyResponse;
import com.ses.entity.SurveyTemplate;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.SurveyCampaignMapper;
import com.ses.mapper.SurveyResponseMapper;
import com.ses.mapper.SurveyTemplateMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.survey.SurveyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * サーベイサービス実装（T092 / design §5/§6.1）。
 * 未回答（answer_value IS NULL）は平均値の母数から除外する。最低回答数未満のsegmentは非表示。
 * comment_visibility=CONFIDENTIALのコメントは集計へ含めず、個別表示もHR/管理者のみ。
 */
@Service
@RequiredArgsConstructor
public class SurveyServiceImpl implements SurveyService {

    private static final int MAX_QUESTIONS = 20;
    private static final Set<String> QUESTION_TYPES = Set.of("SCALE1_5", "COMMENT", "SCALE1_5_COMMENT");
    private static final String MIN_ANSWERS_KEY = "survey.min-answers";

    private final SurveyTemplateMapper templateMapper;
    private final SurveyCampaignMapper campaignMapper;
    private final SurveyResponseMapper responseMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerAccountLinkService accountLinkService;
    private final EngineerAccountLinkMapper accountLinkMapper;
    private final OrganizationUnitMapper organizationUnitMapper;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final NotificationService notificationService;
    private final SystemConfigService systemConfigService;
    private final ObjectMapper objectMapper;
    private final java.time.Clock clock;

    // ----------------------------------------------------------------
    // template
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<TemplateDto> pageTemplates(long current, long size) {
        Page<SurveyTemplate> page = templateMapper.selectPage(PageUtils.safePage(current, size),
                new LambdaQueryWrapper<SurveyTemplate>().orderByDesc(SurveyTemplate::getId));
        Page<TemplateDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream().map(this::toTemplateDto).toList());
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TemplateDto createTemplate(String templateKey, String title, String description,
                                      List<QuestionDef> questions) {
        requireManagementRole();
        validateTemplate(templateKey, title, questions);
        assertDescriptionLength(description);
        // 重複キーは一意制約違反の500ではなく業務エラーで返す（#289）。
        // 論理削除済み行との衝突は事前確認をすり抜けるため、下の catch でも同じエラーにする。
        Long existing = templateMapper.selectCount(new LambdaQueryWrapper<SurveyTemplate>()
                .eq(SurveyTemplate::getTemplateKey, templateKey.trim()));
        if (existing != null && existing > 0) {
            throw BusinessException.of(409, "error.survey.duplicateTemplateKey");
        }
        SurveyTemplate template = SurveyTemplate.builder()
                .templateKey(templateKey.trim())
                .title(title.trim())
                .description(description == null ? null : description.trim())
                .questionsJson(writeJson(questions))
                .status("DRAFT")
                .version(1)
                .createdBy(SecurityUtils.currentUserId())
                .build();
        try {
            templateMapper.insert(template);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 事前確認と insert の間に競合した場合も同じ業務エラーにする。
            throw BusinessException.of(409, "error.survey.duplicateTemplateKey");
        }
        return toTemplateDto(template);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public TemplateDto updateTemplate(Long id, String title, String description, List<QuestionDef> questions) {
        requireManagementRole();
        SurveyTemplate template = requireTemplate(id);
        if (!"DRAFT".equals(template.getStatus())) {
            throw BusinessException.of(400, "error.survey.templateNotDraft");
        }
        validateTemplate(template.getTemplateKey(), title, questions);
        assertDescriptionLength(description);
        int version = template.getVersion() == null ? 0 : template.getVersion();
        int updated = templateMapper.update(null, new UpdateWrapper<SurveyTemplate>()
                .eq("id", id).eq("version", version)
                .set("title", title.trim())
                .set("description", description == null ? null : description.trim())
                .set("questions_json", writeJson(questions))
                .set("version", version + 1)
                .set("updated_at", java.time.LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toTemplateDto(requireTemplate(id));
    }

    // ----------------------------------------------------------------
    // campaign
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<CampaignDto> pageCampaigns(long current, long size) {
        Page<SurveyCampaign> page = campaignMapper.selectPage(PageUtils.safePage(current, size),
                new LambdaQueryWrapper<SurveyCampaign>().orderByDesc(SurveyCampaign::getId));
        Page<CampaignDto> result = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        result.setRecords(page.getRecords().stream()
                .map(c -> new CampaignDto(c.getId(), c.getTemplateId(), c.getTitle(), c.getPeriodFrom(),
                        c.getPeriodTo(), c.getStatus(), templateVersionOf(c.getTemplateId()), false,
                        targetEngineerIds(c)))
                .toList());
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CampaignDto createCampaign(Long templateId, String title, LocalDate periodFrom, LocalDate periodTo,
                                      List<Long> targetEngineerIds) {
        requireManagementRole();
        SurveyTemplate template = requireTemplate(templateId);
        if (!"ACTIVE".equals(template.getStatus()) && !"DRAFT".equals(template.getStatus())) {
            throw BusinessException.of(400, "error.survey.templateNotDraft");
        }
        if (title == null || title.isBlank()) {
            throw BusinessException.of(400, "error.survey.titleRequired");
        }
        // t_survey_campaign.title は VARCHAR(200)。超過は500にせず項目別400（#1251）。
        if (title.trim().length() > 200) {
            throw BusinessException.of(400, "error.survey.validation.titleTooLong");
        }
        if (periodFrom != null && periodTo != null && periodFrom.isAfter(periodTo)) {
            throw BusinessException.of(400, "error.survey.invalidPeriod");
        }
        List<Long> targets = normalizeTargetEngineerIds(targetEngineerIds);
        SurveyCampaign campaign = SurveyCampaign.builder()
                .templateId(templateId)
                .title(title.trim())
                .periodFrom(periodFrom)
                .periodTo(periodTo)
                .templateSnapshotJson(template.getQuestionsJson())
                .templateSnapshotVersion(template.getVersion())
                .targetEngineerIdsJson(targets.isEmpty() ? null : writeJson(targets))
                .status("DRAFT")
                .createdBy(SecurityUtils.currentUserId())
                .build();
        campaignMapper.insert(campaign);
        return toCampaignDto(campaign);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CampaignDto activateCampaign(Long id) {
        requireManagementRole();
        SurveyCampaign campaign = requireCampaign(id);
        if (!"DRAFT".equals(campaign.getStatus())) {
            throw BusinessException.of(400, "error.survey.invalidTransition",
                    campaign.getStatus(), "ACTIVE");
        }
        SurveyTemplate template = requireTemplate(campaign.getTemplateId());
        int updated = campaignMapper.update(null, new UpdateWrapper<SurveyCampaign>()
                .eq("id", id).eq("status", "DRAFT")
                .set("status", "ACTIVE")
                .set("template_snapshot_json", template.getQuestionsJson())
                .set("template_snapshot_version", template.getVersion())
                .set("updated_at", java.time.LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        notifyCampaign(campaign);
        return toCampaignDto(requireCampaign(id));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CampaignDto closeCampaign(Long id) {
        requireManagementRole();
        SurveyCampaign campaign = requireCampaign(id);
        if (!"ACTIVE".equals(campaign.getStatus())) {
            throw BusinessException.of(400, "error.survey.invalidTransition",
                    campaign.getStatus(), "CLOSED");
        }
        int updated = campaignMapper.update(null, new UpdateWrapper<SurveyCampaign>()
                .eq("id", id).eq("status", "ACTIVE")
                .set("status", "CLOSED")
                .set("updated_at", java.time.LocalDateTime.now(clock)));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        return toCampaignDto(requireCampaign(id));
    }

    // ----------------------------------------------------------------
    // 本人
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public List<CampaignDto> myActiveCampaigns(Long engineerId) {
        LocalDate today = LocalDate.now(clock);
        List<SurveyCampaign> campaigns = campaignMapper.selectList(new LambdaQueryWrapper<SurveyCampaign>()
                        .eq(SurveyCampaign::getStatus, "ACTIVE")
                        .and(w -> w.isNull(SurveyCampaign::getPeriodFrom).or().le(SurveyCampaign::getPeriodFrom, today))
                        .and(w -> w.isNull(SurveyCampaign::getPeriodTo).or().ge(SurveyCampaign::getPeriodTo, today))
                        .orderByDesc(SurveyCampaign::getId));
        // #498: 一覧で回答済/未回答が分かるよう、本人の回答があるキャンペーンを一括で引く。
        Set<Long> answeredCampaignIds = campaigns.isEmpty() ? Set.of()
                : responseMapper.selectList(new LambdaQueryWrapper<SurveyResponse>()
                                .eq(SurveyResponse::getEngineerId, engineerId)
                                .in(SurveyResponse::getCampaignId,
                                        campaigns.stream().map(SurveyCampaign::getId).toList()))
                        .stream().map(SurveyResponse::getCampaignId).collect(Collectors.toSet());
        return campaigns.stream()
                // 対象指定キャンペーンは対象外の要員の一覧に出さない（#1155）。
                .filter(c -> isTarget(c, engineerId))
                .map(c -> {
                    CampaignDto dto = toCampaignDto(c);
                    return new CampaignDto(dto.id(), dto.templateId(), dto.title(), dto.periodFrom(),
                            dto.periodTo(), dto.status(), dto.templateVersion(),
                            answeredCampaignIds.contains(c.getId()), dto.targetEngineerIds());
                })
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public MyCampaignDetail myCampaignDetail(Long engineerId, Long campaignId) {
        SurveyCampaign campaign = requireCampaign(campaignId);
        if (!isTarget(campaign, engineerId)) {
            throw BusinessException.of(403, "error.survey.notTarget");
        }
        if (!"ACTIVE".equals(campaign.getStatus())) {
            throw BusinessException.of(400, "error.survey.notActive");
        }
        LocalDate today = LocalDate.now(clock);
        if ((campaign.getPeriodFrom() != null && today.isBefore(campaign.getPeriodFrom()))
                || (campaign.getPeriodTo() != null && today.isAfter(campaign.getPeriodTo()))) {
            throw BusinessException.of(400, "error.survey.outOfPeriod");
        }
        String questionsJson = (campaign.getTemplateSnapshotJson() != null && !campaign.getTemplateSnapshotJson().isBlank())
                ? campaign.getTemplateSnapshotJson()
                : requireTemplate(campaign.getTemplateId()).getQuestionsJson();
        List<QuestionDef> questions = readQuestions(questionsJson);
        List<SurveyResponse> myResponses = responseMapper.selectList(new LambdaQueryWrapper<SurveyResponse>()
                        .eq(SurveyResponse::getCampaignId, campaignId)
                        .eq(SurveyResponse::getEngineerId, engineerId));
        Map<String, Integer> answers = myResponses.stream().collect(Collectors.toMap(SurveyResponse::getQuestionKey,
                r -> r.getAnswerValue() == null ? -1 : r.getAnswerValue()));
        // #496: 既存コメント本文も返し、再表示時にテキストエリアへ復元できるようにする。
        Map<String, String> comments = myResponses.stream()
                .filter(r -> r.getComment() != null)
                .collect(Collectors.toMap(SurveyResponse::getQuestionKey, SurveyResponse::getComment));
        boolean consent = responseMapper.selectCount(new LambdaQueryWrapper<SurveyResponse>()
                .eq(SurveyResponse::getCampaignId, campaignId)
                .eq(SurveyResponse::getEngineerId, engineerId)
                .eq(SurveyResponse::getConsentFlag, 1)) > 0;
        Integer version = campaign.getTemplateSnapshotVersion() != null
                ? campaign.getTemplateSnapshotVersion()
                : templateVersionOf(campaign.getTemplateId());
        return new MyCampaignDetail(campaignId, campaign.getTitle(), campaign.getPeriodFrom(), campaign.getPeriodTo(),
                questions, answers, comments, version, consent);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void submitAnswers(Long engineerId, Long campaignId, boolean consent, List<AnswerInput> answers) {
        SurveyCampaign campaign = requireCampaign(campaignId);
        if (!isTarget(campaign, engineerId)) {
            throw BusinessException.of(403, "error.survey.notTarget");
        }
        if (!"ACTIVE".equals(campaign.getStatus())) {
            throw BusinessException.of(400, "error.survey.notActive");
        }
        LocalDate today = LocalDate.now(clock);
        if ((campaign.getPeriodFrom() != null && today.isBefore(campaign.getPeriodFrom()))
                || (campaign.getPeriodTo() != null && today.isAfter(campaign.getPeriodTo()))) {
            throw BusinessException.of(400, "error.survey.outOfPeriod");
        }
        if (!consent) {
            throw BusinessException.of(400, "error.survey.consentRequired");
        }
        if (answers == null || answers.isEmpty()) {
            throw BusinessException.of(400, "error.survey.answersRequired");
        }
        String questionsJson = (campaign.getTemplateSnapshotJson() != null && !campaign.getTemplateSnapshotJson().isBlank())
                ? campaign.getTemplateSnapshotJson()
                : requireTemplate(campaign.getTemplateId()).getQuestionsJson();
        Map<String, QuestionDef> defs = readQuestions(questionsJson).stream()
                .collect(Collectors.toMap(QuestionDef::key, Function.identity()));
        Integer version = campaign.getTemplateSnapshotVersion() != null
                ? campaign.getTemplateSnapshotVersion()
                : templateVersionOf(campaign.getTemplateId());
        int v = version == null ? 0 : version;
        // #498: 同一設問の重複送信は設問が分かるエラーにする。なお一部設問だけの回答は
        // 未回答を集計母数から除外する既存設計（design §6.1）のため、送信から欠けた設問は許容し、
        // 画面側で必須設問の未選択を特定して知らせる。
        Set<String> submittedKeys = new java.util.HashSet<>();
        for (AnswerInput input : answers) {
            if (input == null || !submittedKeys.add(input.questionKey())) {
                throw BusinessException.of(400, "error.survey.duplicateQuestionKey",
                        input == null ? "" : input.questionKey());
            }
        }
        for (AnswerInput input : answers) {
            QuestionDef def = defs.get(input.questionKey());
            if (def == null) {
                throw BusinessException.of(400, "error.survey.unknownQuestion", input.questionKey());
            }
            validateAnswer(def, input);
            SurveyResponse existing = responseMapper.selectOne(new LambdaQueryWrapper<SurveyResponse>()
                    .eq(SurveyResponse::getCampaignId, campaignId)
                    .eq(SurveyResponse::getEngineerId, engineerId)
                    .eq(SurveyResponse::getQuestionKey, input.questionKey()));
            String visibility = switch (def.type()) {
                case "COMMENT", "SCALE1_5_COMMENT" -> normalizeVisibility(input.commentVisibility(), def.confidential());
                default -> "PUBLIC";
            };
            if (existing == null) {
                responseMapper.insert(SurveyResponse.builder()
                        .campaignId(campaignId)
                        .engineerId(engineerId)
                        .questionKey(input.questionKey())
                        .answerValue(input.answerValue())
                        .comment(trimToNull(input.comment()))
                        .commentVisibility(visibility)
                        .consentFlag(1)
                        .templateVersion(v)
                        .build());
            } else {
                UpdateWrapper<SurveyResponse> update = new UpdateWrapper<SurveyResponse>()
                        .eq("id", existing.getId())
                        .set("answer_value", input.answerValue())
                        .set("consent_flag", 1)
                        .set("template_version", v)
                        .set("updated_at", java.time.LocalDateTime.now(clock));
                // #496: comment 未送信（null）は既存コメントと公開範囲を保持し、
                // 明示送信（空文字含む）のときだけ上書き・クリアする。
                if (input.comment() != null) {
                    update.set("comment", trimToNull(input.comment()))
                            .set("comment_visibility", visibility);
                }
                responseMapper.update(null, update);
            }
        }
    }

    // ----------------------------------------------------------------
    // 集計
    // ----------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public AggregateResult aggregate(Long campaignId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        SurveyCampaign campaign = requireCampaign(campaignId);
        String questionsJson = (campaign.getTemplateSnapshotJson() != null && !campaign.getTemplateSnapshotJson().isBlank())
                ? campaign.getTemplateSnapshotJson()
                : requireTemplate(campaign.getTemplateId()).getQuestionsJson();
        List<QuestionDef> questions = readQuestions(questionsJson);
        int minAnswers = Math.max(1, systemConfigService.getInt(MIN_ANSWERS_KEY, 3));
        boolean confidentialVisible = isHrOrAdmin();

        Set<Long> visibleEngineerIds = visibleEngineers(tenantId);
        if (visibleEngineerIds != null && visibleEngineerIds.isEmpty()) {
            return new AggregateResult(campaignId, campaign.getTitle(), List.of(), List.of(), minAnswers,
                    new RetentionRiskSummary(0, 0, null, List.of(), true), 0, 0L, null);
        }

        LambdaQueryWrapper<SurveyResponse> responseQuery = new LambdaQueryWrapper<SurveyResponse>()
                .eq(SurveyResponse::getCampaignId, campaignId);
        if (visibleEngineerIds != null) {
            responseQuery.in(SurveyResponse::getEngineerId, visibleEngineerIds);
        }
        List<SurveyResponse> responses = responseMapper.selectList(responseQuery);

        Map<Long, Long> orgOfEngineer = new java.util.HashMap<>();
        responses.stream().map(SurveyResponse::getEngineerId).distinct().forEach(id -> {
            Engineer e = engineerMapper.selectByIdForTenant(id, tenantId);
            orgOfEngineer.put(id, e == null || e.getOrganizationId() == null ? 0L : e.getOrganizationId());
        });

        // 自由記述本文は全体集計でのみHR/管理者へ（#1154。組織segmentには付けない）。
        List<QuestionAggregate> overall = new ArrayList<>(
                aggregateQuestions(questions, responses, confidentialVisible, minAnswers, confidentialVisible));

        // 組織segmentごとの集計（マネージャーは配下のみ表示。design §5の匿名閾値適用）
        Map<Long, List<SurveyResponse>> byOrg = responses.stream()
                .collect(Collectors.groupingBy(r -> orgOfEngineer.getOrDefault(r.getEngineerId(), 0L)));
        List<SegmentWork> work = byOrg.entrySet().stream()
                .map(e -> {
                    long answeredEngineers = e.getValue().stream()
                            .map(SurveyResponse::getEngineerId).distinct().count();
                    SegmentWork seg = new SegmentWork();
                    seg.organizationId = e.getKey();
                    seg.organizationName = organizationName(e.getKey());
                    seg.answeredEngineers = answeredEngineers;
                    seg.hidden = answeredEngineers < minAnswers;
                    seg.responses = e.getValue();
                    seg.questions = new ArrayList<>(aggregateQuestions(
                            questions, e.getValue(), confidentialVisible, minAnswers, false));
                    return seg;
                })
                .sorted(Comparator.comparingLong(seg -> seg.organizationId))
                .collect(Collectors.toCollection(ArrayList::new));

        applyComplementarySuppression(questions, overall, work, responses, confidentialVisible, minAnswers);

        List<OrganizationSegment> segments = work.stream()
                .map(seg -> new OrganizationSegment(seg.organizationId, seg.organizationName, seg.hidden,
                        seg.hidden ? 0 : seg.answeredEngineers,
                        seg.hidden ? List.of() : List.copyOf(seg.questions)))
                .toList();

        // リテンションリスク集計（R1-P1-10）。ただし隠したsegment／設問があるときは、
        // 全設問を混ぜた平均・人数から引き算で隠した分の合計が復元できるため出さない（#1153）。
        boolean anySuppressed = work.stream().anyMatch(seg -> seg.hidden
                || seg.questions.stream().anyMatch(q -> q.hidden()
                        && overall.stream().anyMatch(o -> o.questionKey().equals(q.questionKey()) && !o.hidden())));
        RetentionRiskSummary retentionRisk = anySuppressed
                ? new RetentionRiskSummary(0, 0, null, List.of(), true)
                : computeRetentionRisk(questions, responses, minAnswers, confidentialVisible);

        // 回答率（#1155）: 回答要員数 / 対象人数。マネージャーは組織scope内だけで数える。
        // 隠した組織の人数が「全体 − 見えている組織」で閾値未満まで絞れる場合は
        // 回答要員数と回答率を伏せる（#1153。相補的非表示後も残りが閾値未満なのは
        // 見えている組織が無い場合だけ）。
        long answered = responses.stream().map(SurveyResponse::getEngineerId).distinct().count();
        long visibleSegmentEngineers = work.stream()
                .filter(seg -> !seg.hidden).mapToLong(seg -> seg.answeredEngineers).sum();
        long residualEngineers = answered - visibleSegmentEngineers;
        boolean answeredSuppressed = work.stream().anyMatch(seg -> seg.hidden)
                && residualEngineers > 0 && residualEngineers < minAnswers;
        Long answeredCount = answeredSuppressed ? null : answered;
        long targetCount = targetCount(campaign, visibleEngineerIds, tenantId);
        BigDecimal responseRate = targetCount == 0 || answeredCount == null ? null
                : BigDecimal.valueOf(answered * 100L)
                        .divide(BigDecimal.valueOf(targetCount), 1, RoundingMode.HALF_UP);

        return new AggregateResult(campaignId, campaign.getTitle(), List.copyOf(overall), segments, minAnswers,
                retentionRisk, targetCount, answeredCount, responseRate);
    }

    /** 集計途中の組織segment（相補的非表示で後から隠すため可変）。 */
    private static final class SegmentWork {
        private long organizationId;
        private String organizationName;
        private boolean hidden;
        private long answeredEngineers;
        private List<SurveyResponse> responses = List.of();
        private List<QuestionAggregate> questions = List.of();
    }

    /**
     * 相補的非表示（#1153）: 閾値未満で隠した組織があっても、全体と見えている組織の
     * 平均・件数から引き算すれば隠した組織（残りが1人ならその人）の回答が分かる。
     * 残り（全体 − 見えている分）が閾値未満の間は、見えている最小の組織／設問も
     * 追加で隠し、残りが閾値以上か、隠すものが無ければ全体側を隠す。
     * 組織の回答要員数についても同じ引き算が成り立つため、segment単位でも行う。
     */
    private void applyComplementarySuppression(List<QuestionDef> questions, List<QuestionAggregate> overall,
                                               List<SegmentWork> work, List<SurveyResponse> responses,
                                               boolean confidentialVisible, int minAnswers) {
        // segment単位: 全体の回答要員数 − 見えているsegmentの合計 = 隠した組織の人数。
        long totalEngineers = responses.stream().map(SurveyResponse::getEngineerId).distinct().count();
        while (work.stream().anyMatch(seg -> seg.hidden)) {
            long residual = totalEngineers - work.stream()
                    .filter(seg -> !seg.hidden).mapToLong(seg -> seg.answeredEngineers).sum();
            if (residual == 0 || residual >= minAnswers) {
                break;
            }
            SegmentWork smallest = work.stream().filter(seg -> !seg.hidden)
                    .min(Comparator.comparingLong((SegmentWork seg) -> seg.answeredEngineers)
                            .thenComparingLong(seg -> seg.organizationId))
                    .orElse(null);
            if (smallest == null) {
                break; // 全体自体が閾値未満で、設問・リテンション側は既に非表示。
            }
            smallest.hidden = true;
        }

        // 設問単位: 回答件数・コメント件数の引き算（segmentは見えていても、その設問だけ
        // 閾値未満で隠れている場合も残りに含まれる）。
        for (int qi = 0; qi < questions.size(); qi++) {
            QuestionDef def = questions.get(qi);
            if (overall.get(qi).hidden()) {
                continue;
            }
            long overallAnswered = rawAnsweredCount(responses, def.key());
            long overallComments = rawCommentCount(responses, def.key(), confidentialVisible);
            while (true) {
                long visibleAnswered = 0;
                long visibleComments = 0;
                for (SegmentWork seg : work) {
                    if (seg.hidden || seg.questions.get(qi).hidden()) {
                        continue;
                    }
                    visibleAnswered += rawAnsweredCount(seg.responses, def.key());
                    visibleComments += rawCommentCount(seg.responses, def.key(), confidentialVisible);
                }
                long residualAnswered = overallAnswered - visibleAnswered;
                long residualComments = overallComments - visibleComments;
                boolean answeredDeficient = residualAnswered > 0 && residualAnswered < minAnswers;
                boolean commentsDeficient = residualComments > 0 && residualComments < minAnswers;
                if (!answeredDeficient && !commentsDeficient) {
                    break;
                }
                // 不足している側に寄与している、見えている最小のsegment設問を追加で隠す。
                final int index = qi;
                SegmentWork candidate = work.stream()
                        .filter(seg -> !seg.hidden && !seg.questions.get(index).hidden())
                        .filter(seg -> answeredDeficient
                                ? rawAnsweredCount(seg.responses, def.key()) > 0
                                : rawCommentCount(seg.responses, def.key(), confidentialVisible) > 0)
                        .min(Comparator.comparingLong((SegmentWork seg) -> answeredDeficient
                                        ? rawAnsweredCount(seg.responses, def.key())
                                        : rawCommentCount(seg.responses, def.key(), confidentialVisible))
                                .thenComparingLong(seg -> seg.organizationId))
                        .orElse(null);
                if (candidate == null) {
                    // 隠せるsegmentが無ければ全体のその設問を隠す（本文・件数・平均を出さない）。
                    overall.set(qi, hiddenQuestion(overall.get(qi)));
                    break;
                }
                candidate.questions.set(qi, hiddenQuestion(candidate.questions.get(qi)));
            }
        }
    }

    private QuestionAggregate hiddenQuestion(QuestionAggregate q) {
        return new QuestionAggregate(q.questionKey(), q.text(), q.confidential(), true, 0, null, 0,
                q.type(), HIDDEN_INSUFFICIENT_ANSWERS, List.of());
    }

    private long rawAnsweredCount(List<SurveyResponse> responses, String questionKey) {
        return responses.stream()
                .filter(r -> r.getQuestionKey().equals(questionKey) && r.getAnswerValue() != null)
                .count();
    }

    private long rawCommentCount(List<SurveyResponse> responses, String questionKey, boolean confidentialVisible) {
        return responses.stream()
                .filter(r -> r.getQuestionKey().equals(questionKey)
                        && r.getComment() != null && !r.getComment().isBlank()
                        && (confidentialVisible || !"CONFIDENTIAL".equals(r.getCommentVisibility())))
                .count();
    }

    /** 対象人数（#1155）。対象指定が無ければアカウント連携済み要員数。scope内だけ数える。 */
    private long targetCount(SurveyCampaign campaign, Set<Long> visibleEngineerIds, String tenantId) {
        List<Long> targets = targetEngineerIds(campaign);
        Set<Long> targetIds;
        if (!targets.isEmpty()) {
            targetIds = new java.util.HashSet<>(targets);
        } else {
            targetIds = accountLinkMapper.selectAllForTenant(tenantId).stream()
                    .map(EngineerAccountLink::getEngineerId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
        }
        if (visibleEngineerIds != null) {
            targetIds.retainAll(visibleEngineerIds);
        }
        return targetIds.size();
    }

    private RetentionRiskSummary computeRetentionRisk(List<QuestionDef> questions, List<SurveyResponse> responses,
                                                      int minAnswers, boolean confidentialVisible) {
        long answeredEngineers = responses.stream().map(SurveyResponse::getEngineerId).distinct().count();
        if (answeredEngineers < minAnswers) {
            return new RetentionRiskSummary(0, 0, null, List.of(), true);
        }
        List<RiskFactor> riskFactors = new ArrayList<>();
        List<Integer> allScores = new ArrayList<>();
        Map<Long, List<Integer>> engineerScores = new java.util.HashMap<>();

        for (QuestionDef q : questions) {
            if (q.confidential() && !confidentialVisible) {
                continue;
            }
            if ("SCALE1_5".equals(q.type()) || "SCALE1_5_COMMENT".equals(q.type())) {
                List<SurveyResponse> qResponses = responses.stream()
                        .filter(r -> r.getQuestionKey().equals(q.key()) && r.getAnswerValue() != null)
                        .toList();
                if (qResponses.size() >= minAnswers) {
                    double avg = qResponses.stream().mapToInt(SurveyResponse::getAnswerValue).average().orElse(0.0);
                    BigDecimal qAvg = BigDecimal.valueOf(avg).setScale(2, RoundingMode.HALF_UP);
                    if (avg < 3.0) {
                        riskFactors.add(new RiskFactor(q.key(), q.text(), qAvg, "スコア平均が基準値(3.0)未満です"));
                    }
                    for (SurveyResponse r : qResponses) {
                        allScores.add(r.getAnswerValue());
                        engineerScores.computeIfAbsent(r.getEngineerId(), k -> new ArrayList<>()).add(r.getAnswerValue());
                    }
                }
            }
        }
        long atRiskCount = engineerScores.values().stream()
                .filter(scores -> scores.stream().mapToInt(Integer::intValue).average().orElse(5.0) < 2.5)
                .count();
        BigDecimal overallAvg = allScores.isEmpty() ? null
                : BigDecimal.valueOf(allScores.stream().mapToInt(Integer::intValue).average().orElse(0.0))
                .setScale(2, RoundingMode.HALF_UP);

        return new RetentionRiskSummary(answeredEngineers, atRiskCount, overallAvg, riskFactors, false);
    }

    private List<QuestionAggregate> aggregateQuestions(List<QuestionDef> questions, List<SurveyResponse> responses,
                                                       boolean confidentialVisible, int minAnswers,
                                                       boolean includeCommentBodies) {
        List<QuestionAggregate> result = new ArrayList<>();
        for (QuestionDef def : questions) {
            boolean confidential = def.confidential();
            if (confidential && !confidentialVisible) {
                result.add(new QuestionAggregate(def.key(), def.text(), true, true, 0, null, 0,
                        def.type(), HIDDEN_CONFIDENTIAL, List.of()));
                continue;
            }
            List<SurveyResponse> answered = responses.stream()
                    .filter(r -> r.getQuestionKey().equals(def.key()) && r.getAnswerValue() != null)
                    .toList();
            long commentCount = responses.stream()
                    .filter(r -> r.getQuestionKey().equals(def.key())
                            && r.getComment() != null && !r.getComment().isBlank()
                            && (confidentialVisible || !"CONFIDENTIAL".equals(r.getCommentVisibility())))
                    .count();
            // コメント形式は点数を持たないため、点数回答ではなくコメント件数で匿名閾値を判定する（#525）。
            boolean hidden = "COMMENT".equals(def.type())
                    ? commentCount < minAnswers
                    : answered.size() < minAnswers;
            BigDecimal average = null;
            if (!hidden && !answered.isEmpty()) {
                average = BigDecimal.valueOf(answered.stream().mapToInt(SurveyResponse::getAnswerValue).sum())
                        .divide(BigDecimal.valueOf(answered.size()), 2, RoundingMode.HALF_UP);
            }
            // 自由記述本文（#1154）: 全体集計でHR/管理者のときだけ、閾値を満たした場合に
            // 名前なしで返す。送信順から書いた人を推測されないよう順序は混ぜる。
            List<String> comments = List.of();
            if (includeCommentBodies && !hidden) {
                List<String> bodies = responses.stream()
                        .filter(r -> r.getQuestionKey().equals(def.key())
                                && r.getComment() != null && !r.getComment().isBlank())
                        .map(r -> r.getComment().trim())
                        .collect(Collectors.toCollection(ArrayList::new));
                java.util.Collections.shuffle(bodies);
                comments = List.copyOf(bodies);
            }
            // 匿名閾値未満では実件数も伏せる（機密分岐と同様。画面は hidden 時に件数を表示しない）。
            result.add(new QuestionAggregate(def.key(), def.text(), confidential, hidden,
                    hidden ? 0 : answered.size(), average, hidden ? 0 : commentCount, def.type(),
                    hidden ? HIDDEN_INSUFFICIENT_ANSWERS : null, comments));
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ResponseView> responses(Long campaignId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (!isHrOrAdmin()) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        requireCampaign(campaignId);
        Set<Long> visibleEngineerIds = visibleEngineers(tenantId);
        if (visibleEngineerIds.isEmpty()) {
            return List.of();
        }
        List<SurveyResponse> responses = responseMapper.selectList(new LambdaQueryWrapper<SurveyResponse>()
                .eq(SurveyResponse::getCampaignId, campaignId)
                .in(SurveyResponse::getEngineerId, visibleEngineerIds)
                .orderByAsc(SurveyResponse::getEngineerId));
        Map<Long, String> names = responses.stream().map(SurveyResponse::getEngineerId).distinct()
                .collect(Collectors.toMap(Function.identity(),
                        id -> {
                            Engineer e = engineerMapper.selectByIdForTenant(id, tenantId);
                            return e == null ? "" : (e.getFullName() == null ? "" : e.getFullName());
                        }));
        return responses.stream().map(r -> new ResponseView(r.getId(), r.getEngineerId(),
                        names.getOrDefault(r.getEngineerId(), ""), r.getQuestionKey(), r.getAnswerValue(),
                        r.getComment(), r.getCommentVisibility(), r.getConsentFlag() != null && r.getConsentFlag() == 1))
                .toList();
    }

    // ----------------------------------------------------------------
    // 内部
    // ----------------------------------------------------------------

    /** m_survey_template.description は VARCHAR(1000)（#1251）。 */
    private void assertDescriptionLength(String description) {
        if (description != null && description.trim().length() > 1000) {
            throw BusinessException.of(400, "error.survey.validation.descriptionTooLong");
        }
    }

    private void validateTemplate(String templateKey, String title, List<QuestionDef> questions) {
        if (templateKey == null || templateKey.isBlank() || templateKey.length() > 50) {
            throw BusinessException.of(400, "error.survey.templateKeyRequired");
        }
        if (title == null || title.isBlank()) {
            throw BusinessException.of(400, "error.survey.titleRequired");
        }
        // m_survey_template.title は VARCHAR(200)（#1251）。
        if (title.trim().length() > 200) {
            throw BusinessException.of(400, "error.survey.validation.titleTooLong");
        }
        if (questions == null || questions.isEmpty() || questions.size() > MAX_QUESTIONS) {
            throw BusinessException.of(400, "error.survey.questionsRequired");
        }
        Set<String> keys = new java.util.HashSet<>();
        for (QuestionDef q : questions) {
            if (q == null || q.key() == null || q.key().isBlank() || q.key().length() > 50
                    || q.text() == null || q.text().isBlank()
                    || !QUESTION_TYPES.contains(q.type())) {
                throw BusinessException.of(400, "error.survey.invalidQuestion");
            }
            if (!keys.add(q.key())) {
                throw BusinessException.of(400, "error.survey.duplicateQuestionKey", q.key());
            }
        }
    }

    private void validateAnswer(QuestionDef def, AnswerInput input) {
        boolean scale = "SCALE1_5".equals(def.type()) || "SCALE1_5_COMMENT".equals(def.type());
        boolean comment = "COMMENT".equals(def.type()) || "SCALE1_5_COMMENT".equals(def.type());
        if (scale && input.answerValue() == null) {
            throw BusinessException.of(400, "error.survey.answerRequiredForQuestion", def.text());
        }
        if (scale && (input.answerValue() < 1 || input.answerValue() > 5)) {
            throw BusinessException.of(400, "error.survey.invalidAnswerForQuestion", def.text());
        }
        if (!scale && input.answerValue() != null) {
            throw BusinessException.of(400, "error.survey.invalidAnswerForQuestion", def.text());
        }
        if (comment && input.comment() != null && input.comment().length() > 1000) {
            throw BusinessException.of(400, "error.survey.commentTooLong");
        }
        if (!comment && input.comment() != null) {
            throw BusinessException.of(400, "error.survey.invalidComment");
        }
    }

    private String normalizeVisibility(String visibility, boolean confidentialQuestion) {
        if (confidentialQuestion || "CONFIDENTIAL".equals(visibility)) {
            return "CONFIDENTIAL";
        }
        return "PUBLIC";
    }

    private boolean isHrOrAdmin() {
        String role = SecurityUtils.currentRole();
        return "HR".equals(role) || "管理者".equals(role);
    }

    /** template/campaignの作成・配信・締切はHR/管理者のみ（design §6.2。controllerに加えてserviceでもfail-closed）。 */
    private void requireManagementRole() {
        if (!isHrOrAdmin()) {
            throw BusinessException.of(403, "error.accessDenied");
        }
    }

    /** マネージャーは配下要員の回答だけを集計対象にする（HR/管理者は全件）。 */
    private Set<Long> visibleEngineers(String tenantId) {
        String role = SecurityUtils.currentRole();
        Set<Long> all = engineerMapper.selectOwnedEngineerIds(tenantId);
        if (all == null) {
            all = Set.of();
        }
        if ("HR".equals(role) || "管理者".equals(role)) {
            return all;
        }
        if ("マネージャー".equals(role)) {
            if (organizationScopeService.hasFullAccess()) {
                return all;
            }
            Set<Long> scoped = organizationScopeService.allowedEngineerIds(LocalDate.now(clock));
            return scoped == null ? Set.of() : scoped;
        }
        return Set.of();
    }

    private String organizationName(Long organizationId) {
        if (organizationId == null || organizationId == 0L) {
            return "未所属";
        }
        com.ses.entity.OrganizationUnit org = organizationUnitMapper.selectById(organizationId);
        return org == null ? "組織#" + organizationId : org.getName();
    }

    private void notifyCampaign(SurveyCampaign campaign) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<EngineerAccountLink> links = accountLinkMapper.selectAllForTenant(tenantId);
        for (EngineerAccountLink link : links) {
            // 対象指定時は対象要員だけへ配信する（#1155）。
            if (!isTarget(campaign, link.getEngineerId())) {
                continue;
            }
            String message = "[\"notification.msg.SURVEY_CAMPAIGN\", \"" + campaign.getTitle() + "\"]";
            notificationService.publishToUser(link.getSysUserId(), "SURVEY_CAMPAIGN", "サーベイの回答をお願いします",
                    message, com.ses.common.constant.NotificationLinks.mySurvey(campaign.getId()), "survey-campaign:" + campaign.getId(), "mySurveys");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int remindNonRespondents(Long campaignId) {
        requireManagementRole();
        SurveyCampaign campaign = requireCampaign(campaignId);
        if (!"ACTIVE".equals(campaign.getStatus())) {
            throw BusinessException.of(400, "error.survey.notActive");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Set<Long> answered = responseMapper.selectList(new LambdaQueryWrapper<SurveyResponse>()
                        .eq(SurveyResponse::getCampaignId, campaignId))
                .stream().map(SurveyResponse::getEngineerId).collect(Collectors.toSet());
        // 催促のたびに届くよう dedupe キーには送信時刻を含める（配信開始の通知とは別）。
        String dedupeSuffix = ":" + java.time.LocalDateTime.now(clock);
        int sent = 0;
        for (EngineerAccountLink link : accountLinkMapper.selectAllForTenant(tenantId)) {
            if (!isTarget(campaign, link.getEngineerId()) || answered.contains(link.getEngineerId())) {
                continue;
            }
            String message = "[\"notification.msg.SURVEY_REMINDER\", \"" + campaign.getTitle() + "\"]";
            notificationService.publishToUser(link.getSysUserId(), "SURVEY_REMINDER",
                    "サーベイの回答をお願いします", message,
                    com.ses.common.constant.NotificationLinks.mySurvey(campaign.getId()),
                    "survey-reminder:" + campaign.getId() + dedupeSuffix, "mySurveys");
            sent++;
        }
        return sent;
    }

    /** 対象要員ID（#1155）。未指定（NULL/空/壊れたJSON）は空リスト = 全員対象として扱う。 */
    private List<Long> targetEngineerIds(SurveyCampaign campaign) {
        String json = campaign.getTargetEngineerIdsJson();
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Long> ids = objectMapper.readValue(json, new TypeReference<>() {
            });
            return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private boolean isTarget(SurveyCampaign campaign, Long engineerId) {
        List<Long> targets = targetEngineerIds(campaign);
        return targets.isEmpty() || (engineerId != null && targets.contains(engineerId));
    }

    private List<Long> normalizeTargetEngineerIds(List<Long> targetEngineerIds) {
        if (targetEngineerIds == null || targetEngineerIds.isEmpty()) {
            return List.of();
        }
        List<Long> targets = targetEngineerIds.stream()
                .filter(Objects::nonNull).distinct().sorted().toList();
        if (targets.isEmpty() || targets.size() > 5000) {
            throw BusinessException.of(400, "error.survey.invalidTarget");
        }
        // 他tenant・存在しない要員を対象に混ぜない（fail-closed）。
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Set<Long> owned = engineerMapper.selectOwnedEngineerIds(tenantId);
        if (owned == null || !owned.containsAll(targets)) {
            throw BusinessException.of(400, "error.survey.invalidTarget");
        }
        return targets;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private Integer templateVersionOf(Long templateId) {
        SurveyTemplate template = templateMapper.selectById(templateId);
        return template == null ? null : template.getVersion();
    }

    private SurveyTemplate requireTemplate(Long id) {
        SurveyTemplate template = id == null ? null : templateMapper.selectById(id);
        if (template == null) {
            throw BusinessException.of(404, "error.survey.templateNotFound");
        }
        return template;
    }

    private SurveyCampaign requireCampaign(Long id) {
        SurveyCampaign campaign = id == null ? null : campaignMapper.selectById(id);
        if (campaign == null) {
            throw BusinessException.of(404, "error.survey.campaignNotFound");
        }
        return campaign;
    }

    private TemplateDto toTemplateDto(SurveyTemplate template) {
        return new TemplateDto(template.getId(), template.getTemplateKey(), template.getTitle(),
                template.getDescription(), template.getStatus(), readQuestions(template.getQuestionsJson()),
                template.getVersion());
    }

    private CampaignDto toCampaignDto(SurveyCampaign campaign) {
        Integer version = campaign.getTemplateSnapshotVersion() != null
                ? campaign.getTemplateSnapshotVersion()
                : templateVersionOf(campaign.getTemplateId());
        return new CampaignDto(campaign.getId(), campaign.getTemplateId(), campaign.getTitle(),
                campaign.getPeriodFrom(), campaign.getPeriodTo(), campaign.getStatus(),
                version, false, targetEngineerIds(campaign));
    }

    private List<QuestionDef> readQuestions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("サーベイJSONのシリアライズに失敗しました", e);
        }
    }
}
